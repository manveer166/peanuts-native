package dev.peanuts.touch;

import java.util.List;

/** Where the companion's page goes on a phone that is the controller (PadPage), with the default controls at a phone's and a foldable's sizes */
public final class PadPageJvmTest {
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private static void screen(String name, int w, int h, float aspect, double worth) {
        float u = 400 / 135f;
        List<ControlsDoc.Control> cs = Defaults.controls(PadPage.wide(w, h, u), Defaults.band(h, u));
        float[][] at = ControlsDoc.place(cs, w, h, u, true);
        int n = 0;
        float[] x = new float[cs.size()], y = new float[cs.size()], r = new float[cs.size()];
        for (int i = 0; i < cs.size(); i++) if (at[2][i] > 0) { x[n] = at[0][i]; y[n] = at[1][i]; r[n++] = at[2][i]; }
        float[] p = PadPage.rect(w, h, aspect, 80, 10, n, x, y, r), all = PadPage.rect(w, h, aspect, 80, 10, 0, x, y, r);
        check(p[0] >= 0 && p[1] >= 80 && p[0] + p[2] <= w + 1 && p[1] + p[3] <= h + 1, name + ": the page leaves the screen");
        check(Math.abs(p[2] / p[3] - aspect) < 0.01, name + ": the page is out of shape");
        check(p[2] * p[3] >= worth * all[2] * all[3], name + ": the page is small, " + p[2] + "x" + p[3] + " of " + all[2] + "x" + all[3]);
        for (int i = 0; i < n; i++) {
            float dx = Math.max(0, Math.max(p[0] - x[i], x[i] - p[0] - p[2])), dy = Math.max(0, Math.max(p[1] - y[i], y[i] - p[1] - p[3]));
            check(Math.hypot(dx, dy) >= r[i], name + ": control " + i + " covers the page");
        }
    }

    public static void main(String[] a) {
        for (float aspect : new float[] {1240f / 1080, 16f / 9}) {
            screen("cover portrait", 1080, 2520, aspect, 0.5);
            screen("cover landscape", 2520, 1080, aspect, 0.15);
            screen("inner portrait", 1968, 2184, aspect, 0.15);
            screen("inner landscape", 2184, 1968, aspect, 0.15);
        }
        check(PadPage.rect(1080, 2520, 0, 0, 0, 0, null, null, null)[2] == 0, "no page without a companion");
        float[] over = PadPage.rect(1000, 1000, 1, 0, 0, 2, new float[] {490, 510}, new float[] {10, 990}, new float[] {60, 60});
        check(over[2] == 1000, "controls everywhere: the page goes under them");
        check(!PadPage.wide(1080, 2520, 3) && PadPage.wide(1968, 2184, 3) && PadPage.wide(2520, 1080, 3), "which screens take the wide layout");
        System.out.println("ok");
    }
}
