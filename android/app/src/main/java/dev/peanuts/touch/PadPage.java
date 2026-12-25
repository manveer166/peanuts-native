package dev.peanuts.touch;

/**
 * Where the companion's page goes on the device's own screen while the game is on a TV, a monitor or Samsung DeX and that screen is the controller
 * (dev.nxnative.android.PhonePad): the largest place the controls leave free, above all of them or between the left and the right hand's. A layout that leaves
 * neither (a player's own, spread over the screen) gets the page under the controls, as a game's picture is under them.
 * Pure Java: checked on the JVM (PadPageJvmTest).
 */
public final class PadPage {
    private PadPage() {}

    /** A free place is taken when the page in it has at least this share of the area it would have on the whole screen */
    static final float WORTH = 0.12f;
    /** The width, in layout units (1/135 inch), from which a screen taller than wide still takes the controls as a wide one does: a foldable's inner screen */
    static final float WIDE_UNITS = 600;

    /** Whether the controls' default is the wide one (left and right hand at the edges, a band at the bottom) */
    public static boolean wide(int w, int h, float unit) { return w >= h || unit > 0 && w / unit >= WIDE_UNITS; }

    /**
     * The page's rectangle {x, y, w, h} in pixels.
     *
     * @param aspect the page's width / height; 0 or less: no page, an empty rectangle
     * @param top    what the display's cutout takes at the top
     * @param gap    the space kept between the page and a control
     * @param n      the controls drawn now (0: hidden, the page has the screen), with their centres and radii
     */
    public static float[] rect(int w, int h, float aspect, float top, float gap, int n, float[] cx, float[] cy, float[] r) {
        if (!(aspect > 0) || w <= 0 || h <= top) return new float[4];
        float[] all = fit(0, top, w, h, aspect);
        if (n <= 0) return all;
        float over = h, left = 0, right = w;
        for (int i = 0; i < n; i++) {
            over = Math.min(over, cy[i] - r[i]);
            if (cx[i] < w / 2f) left = Math.max(left, cx[i] + r[i]); else right = Math.min(right, cx[i] - r[i]);
        }
        float[] above = fit(0, top, w, over - gap, aspect), between = fit(left + gap, top, right - gap, h, aspect);
        float[] best = area(above) >= area(between) ? above : between;
        return area(best) >= WORTH * area(all) ? best : all;
    }

    private static float area(float[] f) { return f[2] * f[3]; }

    /** A page of this aspect as large as it fits between the edges, in their middle */
    private static float[] fit(float x0, float y0, float x1, float y1, float aspect) {
        float fw = x1 - x0, fh = y1 - y0;
        if (fw <= 0 || fh <= 0) return new float[4];
        float pw = Math.min(fw, fh * aspect), ph = pw / aspect;
        return new float[] {x0 + (fw - pw) / 2, y0 + (fh - ph) / 2, pw, ph};
    }
}
