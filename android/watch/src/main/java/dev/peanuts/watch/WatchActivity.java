package dev.peanuts.watch;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import com.google.android.gms.wearable.CapabilityClient;
import com.google.android.gms.wearable.MessageClient;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * The watch app: finds Peanuts Native on the phone (its capability, WatchProto.CAP_PHONE), says HELLO with this screen, and shows the frames of the companion's
 * page the phone sends (PageView), answering each (ACK) so the next comes. The view lives while the app is in front: it says BYE when it stops (the screen
 * dims, the crown's press), and HELLO again when it is back.
 *
 * When the phone offers a direct link (WatchProto.WIFI), the app asks Android for Wi-Fi, connects to the phone there and gives the offer's key; the messages
 * then go both ways over that connection, at the page's rate, and back over the Data Layer if it drops. Wi-Fi is let go when the view closes.
 */
public final class WatchActivity extends Activity implements PageView.Link {
    private static final String TAG = "peanuts-watch";
    private static final long FIND_AGAIN_MS = 5000;

    /** Whether the app is in front: WatchListener posts no notification then */
    static volatile boolean visible;

    private PageView page;
    private MessageClient messages;
    private ConnectivityManager connectivity;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private HandlerThread decodeThread, ioThread;
    private Handler decode, io;
    private volatile String phone; // the phone's node, null: not found yet (the decode and io threads read it)
    private String gameName = "";
    private byte state;            // WatchProto.STATE_*, 0: no game heard of
    private boolean started;
    private long heardAt;          // the phone's last message (uptime)
    private Vibrator vibrator;

    // The direct link: io's thread connects and writes; a thread of its own reads
    private volatile Socket direct;
    private OutputStream directOut;   // io's
    private ConnectivityManager.NetworkCallback wifiCallback;
    private volatile Network wifi;
    private byte[] offer;          // the phone's last WIFI offer, until it is used (UI thread)

    private final MessageClient.OnMessageReceivedListener listener = this::onMessage;
    private final Runnable ping = new Runnable() {
        @Override public void run() {
            if (!started) return;
            if (phone != null) send(WatchProto.PING, new byte[0]);
            if (state == WatchProto.STATE_PLAYING && SystemClock.uptimeMillis() - heardAt > WatchProto.PHONE_GONE_MS) {
                Log.i(TAG, "nothing from the phone's game for " + WatchProto.PHONE_GONE_MS / 1000 + " s: it ended");
                ended();
            }
            ui.postDelayed(this, WatchProto.PING_MS);
        }
    };
    private final Runnable find = this::findPhone;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        page = new PageView(this, this, getResources().getConfiguration().isScreenRound());
        page.hint(getString(R.string.hint));
        page.status(getString(R.string.looking));
        setContentView(page);
        messages = Wearable.getMessageClient(this);
        connectivity = getSystemService(ConnectivityManager.class);
        decodeThread = new HandlerThread("peanuts-decode");
        decodeThread.start();
        decode = new Handler(decodeThread.getLooper());
        ioThread = new HandlerThread("peanuts-io");
        ioThread.start();
        io = new Handler(ioThread.getLooper());
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 1);
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        visible = true;
        getSystemService(NotificationManager.class).cancel(WatchListener.READY_ID);
        messages.addListener(listener);
        page.requestFocus();   // the crown's turns come to the focused view
        findPhone();
        ui.postDelayed(ping, WatchProto.PING_MS);
    }

    @Override protected void onStop() {
        started = false;
        visible = false;
        ui.removeCallbacks(ping);
        ui.removeCallbacks(find);
        if (phone != null) send(WatchProto.BYE, new byte[0]);
        io.post(() -> closeDirect(null));   // after the BYE
        releaseWifi();
        messages.removeListener(listener);
        phone = null;
        offer = null;
        keepOn(false);
        super.onStop();
    }

    @Override protected void onDestroy() {
        decodeThread.quitSafely();
        ioThread.quitSafely();
        super.onDestroy();
    }

    /** The phone with Peanuts Native's watch link: the nearby one first */
    private void findPhone() {
        if (!started || phone != null) return;
        Wearable.getCapabilityClient(this).getCapability(WatchProto.CAP_PHONE, CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener(info -> {
                    if (!started || phone != null) return;
                    Node pick = null;
                    for (Node n : info.getNodes()) if (pick == null || n.isNearby() && !pick.isNearby()) pick = n;
                    if (pick != null) { phone = pick.getId(); hello(); return; }
                    // None has the app: is a phone there at all?
                    Wearable.getNodeClient(this).getConnectedNodes().addOnSuccessListener(nodes -> {
                        if (!started || phone != null) return;
                        page.status(getString(nodes.isEmpty() ? R.string.not_connected : R.string.no_link));
                    });
                    ui.postDelayed(find, FIND_AGAIN_MS);
                })
                .addOnFailureListener(e -> {
                    Log.w(TAG, "cannot look for the phone: " + e);
                    page.status(getString(R.string.not_connected));
                    ui.postDelayed(find, FIND_AGAIN_MS);
                });
    }

    private void hello() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        send(WatchProto.HELLO, WatchProto.hello(m.widthPixels, m.heightPixels, getResources().getConfiguration().isScreenRound()));
        if (state == 0) page.status(getString(R.string.idle));
        page.resendView();
    }

    /** To the phone: over the direct link when there is one, else the Data Layer */
    private void send(String path, byte[] data) {
        String to = phone;
        if (to == null) return;
        if (direct != null) {
            io.post(() -> {
                if (directOut != null) {
                    try { WatchProto.writeTcp(directOut, path, data); return; }
                    catch (IOException e) { closeDirect("the direct link failed: " + e.getMessage()); }
                }
                sendDataLayer(to, path, data);
            });
            return;
        }
        sendDataLayer(to, path, data);
    }

    private void sendDataLayer(String to, String path, byte[] data) {
        messages.sendMessage(to, path, data).addOnFailureListener(e -> Log.w(TAG, "to the phone (" + path + "): " + e));
    }

    /** A live listener is called on the main thread: frames are decoded on a thread of their own */
    private void onMessage(MessageEvent e) {
        String path = e.getPath();
        byte[] data = e.getData() != null ? e.getData() : new byte[0];
        received(e.getSourceNodeId(), path, data);
    }

    /** A message from the Data Layer or the direct link (any thread) */
    private void received(String from, String path, byte[] data) {
        if (path == null || !path.startsWith(WatchProto.PREFIX)) return;
        ui.post(() -> { if (from.equals(phone)) heardAt = SystemClock.uptimeMillis(); });
        if (WatchProto.FRAME.equals(path)) { decode.post(() -> decodeFrame(from, data)); return; }
        if (WatchProto.PING.equals(path)) return;
        ui.post(() -> handle(from, path, data));
    }

    private void handle(String from, String path, byte[] data) {
        if (!started) return;
        ByteBuffer b = ByteBuffer.wrap(data);
        try {
            switch (path) {
                case WatchProto.STATE: {
                    if (b.getInt() != WatchProto.VERSION) { page.status(getString(R.string.no_link)); return; }
                    byte s = b.get();
                    boolean answer = b.get() != 0;
                    byte[] name = new byte[b.remaining()];
                    b.get(name);
                    gameName = new String(name, StandardCharsets.UTF_8);
                    if (phone == null || !answer) phone = from;   // a game that starts on the phone, while this one looked or waited
                    heardAt = SystemClock.uptimeMillis();
                    if (s == WatchProto.STATE_ENDED) { ended(); return; }
                    if (s != state && s == WatchProto.STATE_PLAYING && state != WatchProto.STATE_PAUSED) page.clear();   // a new game's page
                    state = s;
                    if (!answer) hello();   // the game's link does not know this watch yet
                    if (s == WatchProto.STATE_PAUSED) { page.status(getString(R.string.paused, gameName)); keepOn(false); }
                    else { page.status(page.hasFrame() ? null : getString(R.string.waiting, gameName)); keepOn(true); }
                    return;
                }
                case WatchProto.WIFI:
                    if (!from.equals(phone) || data.length != 4 + 4 + WatchProto.KEY_BYTES) return;
                    offer = data;
                    useWifi();
                    return;
                case WatchProto.HAPTIC:
                    if (from.equals(phone)) buzz(b.get(), b.getShort(), b.getFloat());
                    return;
                case WatchProto.BYE:
                    if (from.equals(phone)) ended();
                    return;
                default:
            }
        } catch (BufferUnderflowException e) { Log.w(TAG, "a short message on " + path); }
    }

    /** The phone's game ended: wait for the next */
    private void ended() {
        state = 0;
        page.clear();
        page.status(getString(R.string.idle));
        keepOn(false);
        io.post(() -> closeDirect(null));
        releaseWifi();
    }

    private void decodeFrame(String from, byte[] data) {
        if (data.length <= WatchProto.FRAME_HEADER) return;
        ByteBuffer b = ByteBuffer.wrap(data);
        int seq = b.getInt(), pw = b.getInt(), ph = b.getInt();
        float s = b.getFloat(), tx = b.getFloat(), ty = b.getFloat();
        Bitmap bmp = BitmapFactory.decodeByteArray(data, WatchProto.FRAME_HEADER, data.length - WatchProto.FRAME_HEADER);
        send(WatchProto.ACK, WatchProto.ack(seq));   // the next frame can come
        ui.post(() -> {
            if (!started || !from.equals(phone)) return;
            if (bmp == null || pw <= 0 || ph <= 0 || s <= 0) return;
            if (state == 0) state = WatchProto.STATE_PLAYING;
            page.frame(bmp, pw, ph, s, tx, ty);
            page.status(null);
            keepOn(true);
        });
    }

    // --- the direct link ---

    /** Asks Android for Wi-Fi (Wear OS keeps it off while Bluetooth reaches the phone), then connects to the phone's offer on it */
    private void useWifi() {
        if (offer == null || !started) return;
        Network n = wifi;
        if (n != null) { connect(n); return; }
        if (wifiCallback != null || connectivity == null) return;   // asked already: onAvailable connects
        wifiCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                wifi = network;
                ui.post(() -> connect(network));
            }
            @Override public void onLost(Network network) {
                if (network.equals(wifi)) wifi = null;
            }
            @Override public void onUnavailable() {
                Log.i(TAG, "no Wi-Fi on the watch: the companion comes over Bluetooth");
                ui.post(() -> wifiCallback = null);
            }
        };
        try {
            connectivity.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCallback, WatchProto.WIFI_UP_MS);
        } catch (RuntimeException e) { Log.w(TAG, "cannot ask for Wi-Fi: " + e); wifiCallback = null; }
    }

    private void releaseWifi() {
        ConnectivityManager.NetworkCallback cb = wifiCallback;
        wifiCallback = null;
        wifi = null;
        if (cb != null) { try { connectivity.unregisterNetworkCallback(cb); } catch (RuntimeException ignored) { } }
    }

    /** UI thread: connects to the phone's last offer over Wi-Fi network n */
    private void connect(Network n) {
        byte[] o = offer;
        String from = phone;
        offer = null;   // a key works once
        if (o == null || from == null || !started) return;
        io.post(() -> {
            ByteBuffer b = ByteBuffer.wrap(o);
            byte[] ip = new byte[4];
            b.get(ip);
            int port = b.getInt();
            byte[] key = new byte[WatchProto.KEY_BYTES];
            b.get(key);
            Socket s = null;
            try {
                s = n.getSocketFactory().createSocket();
                s.setTcpNoDelay(true);
                s.connect(new InetSocketAddress(InetAddress.getByAddress(ip), port), WatchProto.CONNECT_MS);
                s.setSoTimeout((int) WatchProto.PHONE_GONE_MS);
                OutputStream out = new BufferedOutputStream(s.getOutputStream(), 16 * 1024);
                WatchProto.writeTcp(out, WatchProto.AUTH, key);
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 64 * 1024));
                closeDirect(null);
                directOut = out;
                direct = s;
                Socket mine = s;
                Thread t = new Thread(() -> read(mine, in, from), "peanuts-read");
                t.setDaemon(true);
                t.start();
                Log.i(TAG, "on the phone's Wi-Fi: the direct link is up");
                ui.post(() -> page.link(getString(R.string.link_wifi)));
            } catch (IOException | RuntimeException e) {
                Log.i(TAG, "the phone's Wi-Fi cannot be reached (" + e + "): the companion comes over Bluetooth");
                if (s != null) { try { s.close(); } catch (IOException ignored) { } }
                ui.post(this::releaseWifi);   // no use keeping Wi-Fi on for it
            }
        });
    }

    private void read(Socket s, DataInputStream in, String from) {
        try {
            while (true) {
                Object[] m = WatchProto.readTcp(in);
                received(from, (String) m[0], (byte[]) m[1]);
            }
        } catch (IOException e) {
            io.post(() -> { if (direct == s) closeDirect("the direct link closed: " + e.getMessage()); });
        }
    }

    /** io's thread: back to the Data Layer (why: null when the view closes) */
    private void closeDirect(String why) {
        Socket s = direct;
        if (s == null) return;
        direct = null;
        directOut = null;
        try { s.close(); } catch (IOException ignored) { }
        if (why != null) {
            Log.i(TAG, why + ": the companion comes over Bluetooth");
            ui.post(() -> { if (started) page.link(getString(R.string.link_bluetooth)); });
        }
    }

    @Override public void touch(boolean down, float x, float y) { send(WatchProto.TOUCH, WatchProto.touch(down, x, y)); }

    @Override public void view(float zoom, float cx, float cy) { send(WatchProto.VIEW, WatchProto.view(zoom, cx, cy)); }

    /** The screen stays on while a game's page is here; otherwise the watch dims as usual (and the view closes with it) */
    private void keepOn(boolean on) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** A pulse from the page, as the phone plays it (dev.peanuts.CompanionPage): a tap, a hold, a refusal */
    private void buzz(int kind, int ms, float amplitude) {
        if (vibrator == null) {
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = getSystemService(VibratorManager.class);
                vibrator = vm != null ? vm.getDefaultVibrator() : null;
            } else {
                vibrator = getSystemService(Vibrator.class);
            }
        }
        if (vibrator == null || !vibrator.hasVibrator()) return;
        int effect = kind == WatchProto.HAPTIC_HOLD ? VibrationEffect.EFFECT_HEAVY_CLICK
                : kind == WatchProto.HAPTIC_REFUSED ? VibrationEffect.EFFECT_DOUBLE_CLICK
                : amplitude >= 0.4f ? VibrationEffect.EFFECT_CLICK : VibrationEffect.EFFECT_TICK;
        try { vibrator.vibrate(VibrationEffect.createPredefined(effect)); } catch (RuntimeException ignored) { }
    }
}
