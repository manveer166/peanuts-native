package dev.peanuts;

import android.graphics.Bitmap;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The companion page's one tap on the host, shared by every place that shows it: the pages of this process (CompanionPage, on the second display, over the game,
 * beside it, on the built-in screen) and a Pixel Watch (dev.peanuts.watch.WatchLink, a -PnxWatch build). The host hands each page frame out once
 * (Bridge.frame) and each haptic pulse once (Bridge.haptic), and keeps one panel and one "shown" flag: with two readers, one took the frame and the other
 * missed it. Here the frame is read once into one buffer, numbered, and each reader copies it when its number is new; a pulse goes to the place touched
 * last; the panel and the shown flag are told for all of them. Any thread: the host's calls are made under this class's lock.
 */
public final class PageTap {
    private PageTap() {}

    private static final Object lock = new Object();
    private static ByteBuffer pixels;
    private static int bw, bh;
    /** The number of the newest frame in {@link #pixels}, 0 before the first */
    private static long frameNo;

    /**
     * Reads the host's newest frame of a page w x h when it has one, and returns the number of the frame in the buffer then (0: none yet). A reader whose
     * last number differs copies it ({@link #copy}). A new size makes a new buffer and asks the host for the frame there is (Bridge.frameAgain): a frame is
     * handed out once, and the new buffer has none.
     */
    public static long poll(int w, int h) {
        synchronized (lock) {
            if (w <= 0 || h <= 0) return 0;
            if (pixels == null || w != bw || h != bh) {
                pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
                bw = w; bh = h;
                frameNo = 0;
                try { Bridge.frameAgain(); } catch (UnsatisfiedLinkError ignored) { }
            }
            boolean fresh;
            try { fresh = Bridge.frame(pixels, w, h); } catch (UnsatisfiedLinkError e) { fresh = false; }
            if (fresh) frameNo++;
            return frameNo;
        }
    }

    /** Copies the newest frame into b (the page's size, ARGB_8888): its number, 0 when there is none or b is another size */
    public static long copy(Bitmap b) {
        synchronized (lock) {
            if (pixels == null || frameNo == 0 || b.getWidth() != bw || b.getHeight() != bh) return 0;
            pixels.rewind();
            b.copyPixelsFromBuffer(pixels);
            return frameNo;
        }
    }

    // --- the panel: the runtime maps touches from the last panel told to its page (fitted and centred, as FIT_CENTER) ---

    private static int panelW, panelH;

    /** Tells the runtime the panel's size, and keeps it for {@link #pagePointToPanel} */
    public static boolean panel(int w, int h) {
        if (w <= 0 || h <= 0) return false;
        synchronized (lock) {
            try { Bridge.panel(w, h); } catch (UnsatisfiedLinkError e) { return false; }
            panelW = w; panelH = h;
            return true;
        }
    }

    /** Whether a panel was told in this process */
    public static boolean hasPanel() { synchronized (lock) { return panelW > 0 && panelH > 0; } }

    /**
     * A point on a page pw x ph, in page pixels, as a point in the panel's pixels (out[0], out[1]): the inverse of the runtime's own mapping, so that a place
     * which shows the page some other way (a watch) can touch it as the view does. False when no panel was told
     */
    public static boolean pagePointToPanel(float x, float y, int pw, int ph, float[] out) {
        synchronized (lock) {
            if (panelW <= 0 || panelH <= 0 || pw <= 0 || ph <= 0) return false;
            float s = Math.min(panelW / (float) pw, panelH / (float) ph);
            out[0] = (panelW - pw * s) / 2f + x * s;
            out[1] = (panelH - ph * s) / 2f + y * s;
            return true;
        }
    }

    // --- touches and haptics: a pulse goes to the place touched last ---

    private static Object toucher;

    /** A finger on the page from {@code who} (a CompanionPage, the watch link): the runtime has it, and the pulses it raises go there */
    public static void touch(Object who, int id, float x, float y, boolean down) {
        synchronized (lock) {
            toucher = who;
            Bridge.touch(id, x, y, down);   // UnsatisfiedLinkError to the caller, as before
        }
    }

    /** The pending pulse for {@code who}: null when there is none, or when another place was touched last and takes it */
    public static Bridge.HapticPulse haptic(Object who) {
        synchronized (lock) {
            if (toucher != null && toucher != who) return null;
            return Bridge.hapticPulse();
        }
    }

    /** The pending pulse only when {@code who} was touched last: for a place that must not take the pulses of a page nobody touched there (a watch) */
    public static Bridge.HapticPulse hapticIfTouched(Object who) {
        synchronized (lock) { return toucher == who ? Bridge.hapticPulse() : null; }
    }

    /** {@code who} goes: the pulses go to whichever place asks first again */
    public static void forget(Object who) { synchronized (lock) { if (toucher == who) toucher = null; } }

    // --- shown: the runtime's one flag, on while any place shows the page ---

    private static boolean here, watch;
    private static int told = -1;

    /** Whether the page shows in this process (the pages' own windows, Companion's hide and show) */
    public static void present(boolean shown) { synchronized (lock) { here = shown; tell(); } }

    /** Whether a watch shows the page (dev.peanuts.watch.WatchLink) */
    public static void watch(boolean shown) { synchronized (lock) { watch = shown; tell(); } }

    private static void tell() {
        int now = here || watch ? 1 : 0;
        if (now == told) return;
        try { Bridge.present(now == 1); told = now; } catch (UnsatisfiedLinkError ignored) { }
    }

    /** A new game: nothing is known of its page yet (Companion.start) */
    static void reset() {
        synchronized (lock) {
            pixels = null; bw = bh = 0; frameNo = 0;
            panelW = panelH = 0;
            toucher = null;
            here = watch = false; told = -1;
        }
    }
}
