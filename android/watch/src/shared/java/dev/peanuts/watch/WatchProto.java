package dev.peanuts.watch;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * What the phone (dev.peanuts.watch.WatchLink, in the game's process of a -PnxWatch build) and the watch app (android/watch) say to each other over the Wear OS
 * Data Layer's messages. One source for both builds: android/app takes this folder with -PnxWatch=true, android/watch always. Every message is small and
 * big-endian; the Data Layer delivers them only between apps with the same application ID and signing key (android/watch/README.md).
 *
 * The watch asks (HELLO, with its screen), the phone sends a frame of the page drawn for that screen, and the next only once the watch has said it has it
 * (ACK): the link runs at whatever rate Bluetooth or Wi-Fi gives. The watch zooms and pans with VIEW; it touches the page in page pixels (TOUCH), and the
 * phone hands those to the runtime as the views on the phone do. PING keeps the phone's view of the watch alive while the page does not change.
 *
 * The Data Layer goes over Bluetooth while the watch is near the phone, a few frames a second for a page that moves. So when the phone is on Wi-Fi it also
 * offers a direct link (WIFI: its address on that network, a port and a one-time key); the watch brings its own Wi-Fi up, connects, and gives the key (AUTH).
 * From then on the same messages go over that TCP connection (writeTcp, readTcp), at the page's own rate, and back over the Data Layer if it drops. The key
 * comes only through the Data Layer, which joins only this app's two halves, so nothing else on the network can drive the companion.
 */
public final class WatchProto {
    private WatchProto() {}

    /** Bumped when a message changes shape: each side ignores the other's messages with another version (HELLO and STATE carry it) */
    public static final int VERSION = 1;

    /** The watch app's capability (android/watch res/values/wear.xml) and the phone's (android/app src/watch/res/values/wear.xml) */
    public static final String CAP_WATCH = "peanuts_companion_watch";
    public static final String CAP_PHONE = "peanuts_companion_phone";

    public static final String PREFIX = "/peanuts/";
    // watch -> phone
    public static final String HELLO = PREFIX + "hello";   // int version, int screen w, int screen h, byte round
    public static final String VIEW = PREFIX + "view";     // float zoom, float cx, float cy
    public static final String ACK = PREFIX + "ack";       // int frame seq
    public static final String TOUCH = PREFIX + "touch";   // byte down, float x, float y (page pixels)
    // phone -> watch
    public static final String STATE = PREFIX + "state";   // int version, byte state, byte answer, UTF-8 game name
    public static final String FRAME = PREFIX + "frame";   // int seq, int page w, int page h, float scale, float tx, float ty, then a JPEG
    public static final String HAPTIC = PREFIX + "haptic"; // byte kind, short ms, float amplitude 0..1
    public static final String WIFI = PREFIX + "wifi";     // 4 bytes IPv4 address, int port, 16 bytes key: the direct link, when the phone is on Wi-Fi
    // both ways
    public static final String BYE = PREFIX + "bye";       // (empty): the watch closed its view, or the phone's game ended
    public static final String PING = PREFIX + "ping";     // (empty): still there, while nothing else is said
    // the direct link only, watch -> phone, first
    public static final String AUTH = PREFIX + "auth";     // the 16-byte key of the WIFI offer

    public static final byte STATE_PLAYING = 1, STATE_PAUSED = 2, STATE_ENDED = 3;

    /** Haptic kinds, as Bridge.HAPTIC_* (dm/peanuts/peanuts.h): the watch plays a tap, a hold and a refusal differently */
    public static final int HAPTIC_TAP = 0, HAPTIC_HOLD = 7, HAPTIC_REFUSED = 6;

    public static final int FRAME_HEADER = 4 * 6;
    /** The Data Layer refuses a message much over 100 KB: a frame stays under this */
    public static final int MAX_MESSAGE = 90 * 1024;
    /** The watch says something at least this often while its view is open (PING), and the phone forgets a watch it has not heard for WATCH_GONE_MS.
     *  The phone pings the watch that has the view as often while its game plays, and the watch forgets a game it has not heard for PHONE_GONE_MS (a
     *  game's process that ended without its ENDED) */
    public static final long PING_MS = 2000, WATCH_GONE_MS = 7000, PHONE_GONE_MS = 10000;

    public static final float MAX_ZOOM = 5f;

    public static final int KEY_BYTES = 16;
    /** How long the watch waits for its Wi-Fi to come up, and for the phone to answer on it */
    public static final int WIFI_UP_MS = 10000, CONNECT_MS = 4000;
    /** The largest message on the direct link: a frame, with room to spare */
    public static final int MAX_TCP = 4 << 20;

    public static byte[] wifi(byte[] ipv4, int port, byte[] key) {
        return ByteBuffer.allocate(4 + 4 + KEY_BYTES).put(ipv4, 0, 4).putInt(port).put(key, 0, KEY_BYTES).array();
    }

    // The direct link's framing: int length (of what follows), byte type, the message's bytes. The types stand for the paths above
    private static final String[] TYPES = { null, HELLO, VIEW, ACK, TOUCH, PING, STATE, FRAME, HAPTIC, BYE, WIFI, AUTH };

    private static int typeOf(String path) {
        for (int i = 1; i < TYPES.length; i++) if (TYPES[i].equals(path)) return i;
        return -1;
    }

    /** One message on the direct link; the caller holds the stream's lock */
    public static void writeTcp(OutputStream out, String path, byte[] data) throws IOException {
        int t = typeOf(path);
        if (t < 0) throw new IOException("not a message: " + path);
        byte[] head = ByteBuffer.allocate(5).putInt(1 + data.length).put((byte) t).array();
        out.write(head);
        out.write(data);
        out.flush();
    }

    /** The next message on the direct link: [0] its path (a String), [1] its bytes. EOFException when the other side closed it */
    public static Object[] readTcp(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 1 || n > MAX_TCP) throw new IOException("a message of " + n + " bytes");
        int t = in.readUnsignedByte();
        if (t < 1 || t >= TYPES.length) throw new IOException("message type " + t);
        byte[] data = new byte[n - 1];
        in.readFully(data);
        return new Object[] { TYPES[t], data };
    }

    public static byte[] hello(int w, int h, boolean round) {
        return ByteBuffer.allocate(13).putInt(VERSION).putInt(w).putInt(h).put((byte) (round ? 1 : 0)).array();
    }

    public static byte[] view(float zoom, float cx, float cy) {
        return ByteBuffer.allocate(12).putFloat(zoom).putFloat(cx).putFloat(cy).array();
    }

    public static byte[] ack(int seq) { return ByteBuffer.allocate(4).putInt(seq).array(); }

    public static byte[] touch(boolean down, float x, float y) {
        return ByteBuffer.allocate(9).put((byte) (down ? 1 : 0)).putFloat(x).putFloat(y).array();
    }

    /** answer: the phone's link knows this watch already (it answers a HELLO, or the watch has the view); false, a new game tells every watch, and an open
     *  watch app says HELLO to it */
    public static byte[] state(byte state, boolean answer, String gameName) {
        byte[] name = (gameName == null ? "" : gameName).getBytes(StandardCharsets.UTF_8);
        if (name.length > 200) name = java.util.Arrays.copyOf(name, 200);
        return ByteBuffer.allocate(6 + name.length).putInt(VERSION).put(state).put((byte) (answer ? 1 : 0)).put(name).array();
    }

    public static byte[] haptic(int kind, int ms, float amplitude) {
        return ByteBuffer.allocate(7).put((byte) kind).putShort((short) Math.max(1, Math.min(1000, ms))).putFloat(amplitude).array();
    }

    /** The smallest zoom for a screen: the whole page, inside the circle on a round watch (its corners are cut off at zoom 1) */
    public static float minZoom(int pw, int ph, int outW, int outH, boolean round) {
        if (!round || pw <= 0 || ph <= 0 || outW <= 0 || outH <= 0) return 1f;
        float fit = Math.min(outW / (float) pw, outH / (float) ph);
        float inCircle = Math.min(outW, outH) / (float) Math.hypot(pw, ph);
        return Math.min(1f, inCircle / fit);
    }

    /**
     * Where the page goes on a screen outW x outH for a view: zoom over the fitted page (1: the page fits the screen's square), centred at cx, cy (fractions
     * of the page). The centre is kept so that the page fills the screen where it can. out: [0] scale, [1] tx, [2] ty (screen = page * scale + t), [3] and [4]
     * the centre as kept. Both sides run this one function, so the watch can move its last frame as the next will be drawn, before it comes.
     */
    public static void place(int pw, int ph, int outW, int outH, float zoom, float cx, float cy, float[] out) {
        float fit = Math.min(outW / (float) pw, outH / (float) ph);
        float s = fit * zoom;
        float hw = outW / (2f * s), hh = outH / (2f * s);
        float px = cx * pw, py = cy * ph;
        px = pw <= 2 * hw ? pw / 2f : Math.max(hw, Math.min(pw - hw, px));
        py = ph <= 2 * hh ? ph / 2f : Math.max(hh, Math.min(ph - hh, py));
        out[0] = s;
        out[1] = outW / 2f - px * s;
        out[2] = outH / 2f - py * s;
        out[3] = px / pw;
        out[4] = py / ph;
    }
}
