package dev.peanuts.watch;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.wearable.CapabilityClient;
import com.google.android.gms.wearable.MessageClient;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Collections;

import dev.peanuts.Bridge;
import dev.peanuts.PageTap;
import dev.peanuts.WatchHook;

/**
 * The companion on a Pixel Watch (a -PnxWatch build; android/watch/README.md). It runs in the game's process beside the companion's own views: once the companion
 * has loaded (dev.peanuts.Companion.decide, through WatchHook) it tells the watches that have the watch app that a companion is there (STATE), and when one
 * asks (HELLO) it draws the page for that watch's screen, at the watch's zoom and place (VIEW), and sends it as a JPEG, the next frame only once the watch has
 * the last (ACK), so the rate follows the link. The watch's finger comes back in page pixels and goes to the runtime as a finger of its own (PageTap.touch,
 * mapped to the panel the runtime has), and the pulses it raises go back to the watch. The game keeps the phone's whole screen meanwhile: the page beside the
 * game gives way (Companion.besideFree). Nothing here stops or slows the game: the drawing and encoding run on a thread of their own.
 *
 * The link: the Data Layer first (Bluetooth near the phone), and a direct TCP connection over Wi-Fi when the phone is on Wi-Fi and the watch can reach it
 * (WatchProto.WIFI, AUTH), which takes the page at up to 30 frames a second. A direct link that drops falls back to the Data Layer, and is offered again.
 */
public final class WatchLink {
    private static final String TAG = "peanuts-watch";
    /** The watch's finger, beside the phone's own pointer ids */
    private static final int FINGER = 30;
    private static final long TICK_MS = 33, NO_PAGE_MS = 100, RESEND_MS = 1500, OFFER_AGAIN_MS = 10000;
    /** Between two frames: the Data Layer's Bluetooth, and the direct link (30 a second) */
    private static final long GAP_DATA_LAYER_MS = 50, GAP_DIRECT_MS = 33;

    private static WatchLink link;   // UI thread

    /** The companion loaded (Companion.decide): tell the watches, and wait for one to ask */
    public static void start(Activity game, String gameName) {
        if (link != null) return;
        Context c = game.getApplicationContext();
        try {
            if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c) != ConnectionResult.SUCCESS) {
                Log.i(TAG, "no Google Play services on this device: no watch link");
                return;
            }
        } catch (RuntimeException e) { Log.w(TAG, "Google Play services: " + e); return; }
        link = new WatchLink(c, gameName);
        link.open();
    }

    /** The game left the foreground: the watch's view pauses */
    public static void away() { WatchLink l = link; if (l != null) l.work.post(() -> l.pause(true)); }

    /** The game is in front again */
    public static void back(Activity game) { WatchLink l = link; if (l != null) l.work.post(() -> l.pause(false)); }

    /** The game ends */
    public static void stop() { WatchLink l = link; link = null; if (l != null) l.close(); }

    private final Context ctx;
    private final String gameName;
    private final MessageClient messages;
    private final HandlerThread thread = new HandlerThread("peanuts-watch");
    private final Handler work;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final MessageClient.OnMessageReceivedListener listener = this::onMessage;
    private final Runnable tick = this::tick;
    private final Runnable offerAgain = this::offerWifi;
    private final SecureRandom random = new SecureRandom();

    // The rest is the work thread's, but for the accept thread's view of the offer (volatile)
    private String node;          // the watch that asked last, null: none
    private int outW, outH;       // its screen
    private float zoom = 1f, cx = .5f, cy = .5f;
    private boolean viewChanged, paused, closed, fingerDown, viewing;
    private int seq, acked, quality = 70;
    private long sentAt, lastSendAt, sentFrame, heard, failLogAt, pingAt;
    private Bitmap page, out;
    private Canvas canvas;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix matrix = new Matrix();
    private final float[] place = new float[5], point = new float[2];
    private final ByteArrayOutputStream jpeg = new ByteArrayOutputStream(64 * 1024);

    // The direct link
    private ServerSocket server;
    private InetAddress serverAddress;
    private volatile byte[] offerKey;
    private volatile String offerNode;
    private Socket direct;
    private OutputStream directOut;

    private WatchLink(Context ctx, String gameName) {
        this.ctx = ctx;
        this.gameName = gameName == null ? "" : gameName;
        messages = Wearable.getMessageClient(ctx);
        thread.start();
        work = new Handler(thread.getLooper());
    }

    private void open() {
        messages.addListener(listener).addOnFailureListener(e -> Log.w(TAG, "cannot listen to the watch: " + e));
        work.post(() -> announce(WatchProto.STATE_PLAYING));
        Log.i(TAG, "the companion is ready for a watch");
    }

    private void close() {
        messages.removeListener(listener);
        work.post(() -> {
            announce(WatchProto.STATE_ENDED);
            releaseFinger();
            setViewing(false);
            PageTap.forget(this);
            closeDirect("the game ended");
            closeServer();
            closed = true;
            work.removeCallbacksAndMessages(null);
            thread.quitSafely();
        });
    }

    /** The state to every watch with the app that can be reached (one that is not open shows a notification), and to the one that has the view */
    private void announce(byte state) {
        String viewer = node;
        if (viewer != null) send(viewer, WatchProto.STATE, WatchProto.state(state, true, gameName));
        byte[] msg = WatchProto.state(state, false, gameName);
        Wearable.getCapabilityClient(ctx).getCapability(WatchProto.CAP_WATCH, CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener(info -> { for (Node n : info.getNodes()) if (!n.getId().equals(viewer)) sendDataLayer(n.getId(), WatchProto.STATE, msg); })
                .addOnFailureListener(e -> Log.w(TAG, "cannot find the watches: " + e));
    }

    /** To the watch: over the direct link when it has one, else the Data Layer. Work thread */
    private void send(String to, String path, byte[] data) {
        if (direct != null && to.equals(node)) {
            try { WatchProto.writeTcp(directOut, path, data); return; }
            catch (IOException e) { directGone("the direct link failed: " + e.getMessage()); }
        }
        sendDataLayer(to, path, data);
    }

    private void sendDataLayer(String to, String path, byte[] data) {
        messages.sendMessage(to, path, data).addOnFailureListener(e -> {
            long now = SystemClock.uptimeMillis();
            if (now - failLogAt > 5000) { failLogAt = now; Log.w(TAG, "a message to the watch failed (" + path + "): " + e); }
        });
    }

    /** The Data Layer's thread: the work goes to the link's own */
    private void onMessage(MessageEvent e) {
        String path = e.getPath();
        if (path == null || !path.startsWith(WatchProto.PREFIX)) return;
        String from = e.getSourceNodeId();
        byte[] data = e.getData() != null ? e.getData() : new byte[0];
        work.post(() -> handle(from, path, data));
    }

    private void handle(String from, String path, byte[] data) {
        if (closed) return;
        long now = SystemClock.uptimeMillis();
        ByteBuffer b = ByteBuffer.wrap(data);
        try {
            switch (path) {
                case WatchProto.HELLO: {
                    int version = b.getInt();
                    if (version != WatchProto.VERSION) { Log.w(TAG, "the watch app speaks version " + version + ", this app " + WatchProto.VERSION + ": build both from the same tree"); return; }
                    int w = b.getInt(), h = b.getInt();
                    if (node != null && !node.equals(from)) { Log.i(TAG, "another watch takes the companion"); closeDirect("another watch took the companion"); }
                    releaseFinger();
                    node = from;
                    outW = Math.max(64, Math.min(1024, w));
                    outH = Math.max(64, Math.min(1024, h));
                    zoom = 1f; cx = cy = .5f;
                    seq = acked = 0; sentFrame = 0; heard = now;
                    send(from, WatchProto.STATE, WatchProto.state(paused ? WatchProto.STATE_PAUSED : WatchProto.STATE_PLAYING, true, gameName));
                    Log.i(TAG, "a watch shows the companion (" + outW + " x " + outH + ")");
                    if (!paused) setViewing(true);
                    if (direct == null) offerWifi();
                    kick();
                    return;
                }
                case WatchProto.VIEW:
                    if (!from.equals(node)) return;
                    heard = now;
                    zoom = Math.max(.05f, Math.min(WatchProto.MAX_ZOOM, b.getFloat()));
                    cx = Math.max(0f, Math.min(1f, b.getFloat()));
                    cy = Math.max(0f, Math.min(1f, b.getFloat()));
                    viewChanged = true;
                    kick();
                    return;
                case WatchProto.ACK: {
                    if (!from.equals(node)) return;
                    heard = now;
                    int s = b.getInt();
                    if (s <= acked || s > seq) return;   // an old answer
                    acked = s;
                    if (s == seq) {   // there and back, with the watch's decoding: the JPEG's quality follows it
                        long took = now - sentAt;
                        int top = direct != null ? 85 : 75;
                        if (took > 300) quality = Math.max(35, quality - 10); else if (took < 120) quality = Math.min(top, quality + 5);
                    }
                    kick();
                    return;
                }
                case WatchProto.TOUCH:
                    if (!from.equals(node)) return;
                    heard = now;
                    touch(b.get() != 0, b.getFloat(), b.getFloat());
                    return;
                case WatchProto.PING:
                    if (from.equals(node)) heard = now;
                    return;
                case WatchProto.BYE:
                    if (from.equals(node)) drop("the watch closed its view");
                    return;
                default:
            }
        } catch (BufferUnderflowException e) { Log.w(TAG, "a short message on " + path); }
    }

    private void kick() { work.removeCallbacks(tick); work.post(tick); }

    private void tick() {
        if (closed || node == null) return;
        long now = SystemClock.uptimeMillis();
        if (now - heard > WatchProto.WATCH_GONE_MS) { drop("no word from the watch for " + (now - heard) / 1000 + " s"); return; }
        if (now - pingAt >= WatchProto.PING_MS) { pingAt = now; send(node, WatchProto.PING, new byte[0]); }   // still there, on a page that does not change
        if (paused) { work.postDelayed(tick, WatchProto.PING_MS); return; }   // the game is in the background: only the pings, so the watch keeps its link
        Bridge.HapticPulse pulse = PageTap.hapticIfTouched(this);   // only the pulses of the watch's own touches
        if (pulse != null) send(node, WatchProto.HAPTIC, WatchProto.haptic(pulse.kind, pulse.ms, pulse.amplitude));
        int pw = Bridge.pageWidth(), ph = Bridge.pageHeight();
        if (pw <= 0 || ph <= 0) { work.postDelayed(tick, NO_PAGE_MS); return; }   // the companion has drawn nothing yet
        long n = PageTap.poll(pw, ph);
        int inFlightMax = direct != null ? 2 : 1;   // the direct link keeps one frame on its way while the watch decodes the last
        boolean lost = seq != acked && now - sentAt >= RESEND_MS;   // the frame or its answer was lost: send again
        boolean full = seq - acked >= inFlightMax && !lost;
        long gap = direct != null ? GAP_DIRECT_MS : GAP_DATA_LAYER_MS;
        if (lost) acked = seq;
        if (n != 0 && !full && now - lastSendAt >= gap && (n != sentFrame || viewChanged || lost)) sendFrame(pw, ph, now);
        work.postDelayed(tick, TICK_MS);
    }

    private void sendFrame(int pw, int ph, long now) {
        if (page == null || page.getWidth() != pw || page.getHeight() != ph) page = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
        long got = PageTap.copy(page);
        if (got == 0) return;
        if (out == null || out.getWidth() != outW || out.getHeight() != outH) {
            out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            canvas = new Canvas(out);
        }
        WatchProto.place(pw, ph, outW, outH, zoom, cx, cy, place);
        canvas.drawColor(Color.BLACK);
        matrix.setScale(place[0], place[0]);
        matrix.postTranslate(place[1], place[2]);
        canvas.drawBitmap(page, matrix, paint);
        int q = quality;
        byte[] body = encode(q);
        if (direct == null) {   // the Data Layer refuses a message much over 100 KB
            while (body.length + WatchProto.FRAME_HEADER > WatchProto.MAX_MESSAGE && q > 25) { q -= 15; body = encode(q); }
            if (body.length + WatchProto.FRAME_HEADER > WatchProto.MAX_MESSAGE) { Log.w(TAG, "a frame stays too large for the watch: " + body.length + " bytes"); return; }
            quality = Math.min(quality, q + 5);
        }
        seq++;
        ByteBuffer msg = ByteBuffer.allocate(WatchProto.FRAME_HEADER + body.length);
        msg.putInt(seq).putInt(pw).putInt(ph).putFloat(place[0]).putFloat(place[1]).putFloat(place[2]).put(body);
        sentAt = lastSendAt = now;
        sentFrame = got;
        viewChanged = false;
        send(node, WatchProto.FRAME, msg.array());
    }

    private byte[] encode(int q) {
        jpeg.reset();
        out.compress(Bitmap.CompressFormat.JPEG, q, jpeg);
        return jpeg.toByteArray();
    }

    /** The watch's finger at (x, y) in page pixels: in the runtime's panel pixels, as the views on the phone send theirs */
    private void touch(boolean down, float x, float y) {
        if (paused) return;
        int pw = Bridge.pageWidth(), ph = Bridge.pageHeight();
        if (pw <= 0 || ph <= 0) return;
        if (!PageTap.hasPanel()) PageTap.panel(pw, ph);   // no view of the page on the phone: the panel is the page itself
        x = Math.max(0f, Math.min(pw - 1f, x));
        y = Math.max(0f, Math.min(ph - 1f, y));
        if (!PageTap.pagePointToPanel(x, y, pw, ph, point)) return;
        try {
            PageTap.touch(this, FINGER, Math.max(0f, point[0]), Math.max(0f, point[1]), down);   // the host drops a touch at a negative place, a lift too
            fingerDown = down;
        } catch (UnsatisfiedLinkError ignored) { }
    }

    private void releaseFinger() {
        if (!fingerDown) return;
        fingerDown = false;
        try { PageTap.touch(this, FINGER, 0f, 0f, false); } catch (UnsatisfiedLinkError ignored) { }
    }

    private void pause(boolean on) {
        if (closed || paused == on) return;
        paused = on;
        if (on) {
            releaseFinger();
            setViewing(false);
            if (node != null) { send(node, WatchProto.STATE, WatchProto.state(WatchProto.STATE_PAUSED, true, gameName)); kick(); }
        } else if (node != null) {
            send(node, WatchProto.STATE, WatchProto.state(WatchProto.STATE_PLAYING, true, gameName));
            heard = SystemClock.uptimeMillis();
            sentFrame = 0;   // the watch gets the page as it is now
            setViewing(true);
            kick();
        }
    }

    private void drop(String why) {
        Log.i(TAG, why + ": the companion is no longer on the watch");
        releaseFinger();
        node = null;
        setViewing(false);
        PageTap.forget(this);
        closeDirect(why);
        closeServer();
        work.removeCallbacks(tick);
        work.removeCallbacks(offerAgain);
    }

    /** The runtime keeps drawing while the watch shows the page (PageTap.watch), and the page beside the game gives way (WatchHook.viewing) */
    private void setViewing(boolean on) {
        if (viewing == on) return;
        viewing = on;
        PageTap.watch(on);
        ui.post(() -> { if (!on || link == this) WatchHook.viewing(on); });
    }

    // --- the direct link over Wi-Fi ---

    /** This phone's IPv4 address on its Wi-Fi (or on the hotspot it runs, which the watch can join too); null: none */
    private static InetAddress wifiAddress() {
        InetAddress hotspot = null;
        try {
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!i.isUp() || i.isLoopback() || i.isVirtual()) continue;
                String name = i.getName();
                boolean wlan = name.startsWith("wlan"), ap = name.startsWith("ap") || name.startsWith("swlan");
                if (!wlan && !ap) continue;
                for (InetAddress a : Collections.list(i.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    if (wlan) return a;
                    if (hotspot == null) hotspot = a;
                }
            }
        } catch (IOException | RuntimeException e) { Log.w(TAG, "cannot read this phone's networks: " + e); }
        return hotspot;
    }

    /** Offers the watch that has the view a direct link: a listening socket on this phone's Wi-Fi address and a new key, over the Data Layer */
    private void offerWifi() {
        if (closed || node == null || direct != null) return;
        InetAddress a = wifiAddress();
        if (a == null) { Log.i(TAG, "this phone is not on Wi-Fi: the companion goes to the watch over Bluetooth"); return; }
        if (server == null || !a.equals(serverAddress)) {
            closeServer();
            try {
                ServerSocket s = new ServerSocket();
                s.bind(new InetSocketAddress(a, 0), 2);
                server = s; serverAddress = a;
                Thread t = new Thread(() -> accept(s), "peanuts-watch-accept");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) { Log.w(TAG, "no direct link: " + e); return; }
        }
        byte[] key = new byte[WatchProto.KEY_BYTES];
        random.nextBytes(key);
        offerKey = key;
        offerNode = node;
        sendDataLayer(node, WatchProto.WIFI, WatchProto.wifi(a.getAddress(), server.getLocalPort(), key));
        Log.i(TAG, "a direct link offered to the watch on this phone's Wi-Fi");
    }

    /** The accept thread: a connection is the watch's only with the key of the last offer (AUTH, first, within the connect time) */
    private void accept(ServerSocket s) {
        while (!s.isClosed()) {
            Socket c;
            try { c = s.accept(); } catch (IOException e) { return; }
            try {
                c.setTcpNoDelay(true);
                c.setSoTimeout(WatchProto.CONNECT_MS);
                DataInputStream in = new DataInputStream(new BufferedInputStream(c.getInputStream()));
                Object[] m = WatchProto.readTcp(in);
                byte[] key = offerKey;
                String forNode = offerNode;
                if (!WatchProto.AUTH.equals(m[0]) || key == null || forNode == null || !MessageDigest.isEqual(key, (byte[]) m[1])) {
                    Log.w(TAG, "a connection to the direct link without its key: closed");
                    c.close();
                    continue;
                }
                offerKey = null;   // once
                c.setSoTimeout((int) WatchProto.WATCH_GONE_MS);
                work.post(() -> adopt(c, in, forNode));
            } catch (IOException e) {
                try { c.close(); } catch (IOException ignored) { }
            }
        }
    }

    /** Work thread: the watch is on the direct link. Its messages are read on a thread of their own and handled here as the Data Layer's */
    private void adopt(Socket c, DataInputStream in, String forNode) {
        if (closed || !forNode.equals(node)) { try { c.close(); } catch (IOException ignored) { } return; }
        closeDirect("a new direct link");
        try { directOut = new BufferedOutputStream(c.getOutputStream(), 64 * 1024); } catch (IOException e) { try { c.close(); } catch (IOException ignored) { } return; }
        direct = c;
        acked = seq;          // frames on the Data Layer may be lost to the switch
        sentFrame = 0;        // the page as it is now, on the new link
        quality = 80;
        heard = SystemClock.uptimeMillis();
        Log.i(TAG, "the watch is on the direct link (Wi-Fi)");
        send(forNode, WatchProto.STATE, WatchProto.state(paused ? WatchProto.STATE_PAUSED : WatchProto.STATE_PLAYING, true, gameName));
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    Object[] m = WatchProto.readTcp(in);
                    String path = (String) m[0];
                    byte[] data = (byte[]) m[1];
                    work.post(() -> { if (direct == c) handle(forNode, path, data); });
                }
            } catch (IOException e) {
                work.post(() -> { if (direct == c) directGone("the direct link closed: " + e.getMessage()); });
            }
        }, "peanuts-watch-read");
        t.setDaemon(true);
        t.start();
        kick();
    }

    /** The direct link failed while the watch still has the view: back to the Data Layer, and a new offer in a while */
    private void directGone(String why) {
        closeDirect(why);
        work.removeCallbacks(offerAgain);
        if (node != null && !closed) work.postDelayed(offerAgain, OFFER_AGAIN_MS);
    }

    private void closeDirect(String why) {
        if (direct == null) return;
        Log.i(TAG, why + ": the companion goes over the Data Layer");
        try { direct.close(); } catch (IOException ignored) { }
        direct = null;
        directOut = null;
        acked = seq;       // what was on its way is lost
        sentFrame = 0;
        quality = Math.min(quality, 70);
    }

    private void closeServer() {
        offerKey = null;
        offerNode = null;
        if (server == null) return;
        try { server.close(); } catch (IOException ignored) { }
        server = null;
        serverAddress = null;
    }
}
