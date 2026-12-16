package dev.peanuts.watch;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/** WatchProto on the JVM (peanuts/tests/test_watch_link.py): where the page goes on the watch, and the messages' shapes. Prints "ok" or throws */
public final class WatchProtoJvmTest {
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private static boolean near(float a, float b) { return Math.abs(a - b) < 1e-3f; }

    public static void main(String[] args) throws IOException {
        float[] p = new float[5];

        // Zoom 1: a 1240 x 1080 page fitted into a 456 x 456 screen, centred, letterboxed top and bottom
        WatchProto.place(1240, 1080, 456, 456, 1f, .5f, .5f, p);
        check(near(p[0], 456f / 1240f), "fit scale");
        check(near(p[1], 0f), "fit tx");
        check(near(p[2], (456 - 1080 * 456f / 1240f) / 2f), "fit ty");
        check(near(p[3], .5f) && near(p[4], .5f), "fit keeps the centre");

        // A centre past the edge is pulled in: the page fills the screen where it can
        WatchProto.place(1240, 1080, 456, 456, 3f, 0f, 1f, p);
        check(near(p[1], 0f), "left edge on the screen's left edge");
        check(near(p[2] + 1080 * p[0], 456f), "bottom edge on the screen's bottom edge");

        // The watch's touch at the screen's centre is the page point at the kept centre
        WatchProto.place(1240, 1080, 456, 456, 2.5f, .3f, .6f, p);
        float px = (228 - p[1]) / p[0], py = (228 - p[2]) / p[0];
        check(near(px / 1240f, p[3]) && near(py / 1080f, p[4]), "screen centre maps to the kept centre");

        // Round: the smallest zoom puts the page's corners inside the circle; a square screen stays at 1
        float min = WatchProto.minZoom(1240, 1080, 456, 456, true);
        check(min < 1f && min > .5f, "round min zoom below 1: " + min);
        WatchProto.place(1240, 1080, 456, 456, min, .5f, .5f, p);
        float hw = 1240 * p[0] / 2f, hh = 1080 * p[0] / 2f;
        check(Math.hypot(hw, hh) <= 228 + 1e-2, "corners inside the circle");
        check(WatchProto.minZoom(1240, 1080, 456, 456, false) == 1f, "square min zoom");
        check(WatchProto.minZoom(1240, 1080, 0, 0, true) == 1f, "no screen yet");

        // Messages
        ByteBuffer h = ByteBuffer.wrap(WatchProto.hello(456, 450, true));
        check(h.getInt() == WatchProto.VERSION && h.getInt() == 456 && h.getInt() == 450 && h.get() == 1 && !h.hasRemaining(), "hello");
        ByteBuffer s = ByteBuffer.wrap(WatchProto.state(WatchProto.STATE_PAUSED, true, "Zelda"));
        check(s.getInt() == WatchProto.VERSION && s.get() == WatchProto.STATE_PAUSED && s.get() == 1 && s.remaining() == 5, "state");
        check(WatchProto.state(WatchProto.STATE_PLAYING, false, "x".repeat(500)).length == 6 + 200, "a long name is cut");
        ByteBuffer t = ByteBuffer.wrap(WatchProto.touch(true, 12.5f, 7f));
        check(t.get() == 1 && t.getFloat() == 12.5f && t.getFloat() == 7f, "touch");
        ByteBuffer k = ByteBuffer.wrap(WatchProto.haptic(WatchProto.HAPTIC_HOLD, 5000, .5f));
        check(k.get() == WatchProto.HAPTIC_HOLD && k.getShort() == 1000 && k.getFloat() == .5f, "haptic, ms capped");
        check(WatchProto.FRAME_HEADER == 24, "frame header: six 4-byte fields");

        // The direct link: messages one after another, back as they went
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        byte[] key = new byte[WatchProto.KEY_BYTES];
        for (int i = 0; i < key.length; i++) key[i] = (byte) (i * 7);
        WatchProto.writeTcp(wire, WatchProto.AUTH, key);
        WatchProto.writeTcp(wire, WatchProto.PING, new byte[0]);
        WatchProto.writeTcp(wire, WatchProto.FRAME, new byte[70000]);
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(wire.toByteArray()));
        Object[] m = WatchProto.readTcp(in);
        check(WatchProto.AUTH.equals(m[0]) && java.util.Arrays.equals(key, (byte[]) m[1]), "auth back");
        m = WatchProto.readTcp(in);
        check(WatchProto.PING.equals(m[0]) && ((byte[]) m[1]).length == 0, "ping back");
        m = WatchProto.readTcp(in);
        check(WatchProto.FRAME.equals(m[0]) && ((byte[]) m[1]).length == 70000, "a large frame back");
        boolean refused = false;
        try { WatchProto.readTcp(new DataInputStream(new ByteArrayInputStream(ByteBuffer.allocate(5).putInt(WatchProto.MAX_TCP + 1).put((byte) 1).array()))); }
        catch (IOException e) { refused = true; }
        check(refused, "an oversized message is refused before it is read");
        refused = false;
        try { WatchProto.writeTcp(wire, "/peanuts/nothing", new byte[0]); } catch (IOException e) { refused = true; }
        check(refused, "a path the link does not know is refused");
        ByteBuffer w = ByteBuffer.wrap(WatchProto.wifi(new byte[] { (byte) 192, (byte) 168, 1, 20 }, 40123, key));
        check(w.remaining() == 24 && w.get() == (byte) 192 && w.get() == (byte) 168 && w.get() == 1 && w.get() == 20 && w.getInt() == 40123, "wifi offer");
        System.out.println("ok");
    }
}
