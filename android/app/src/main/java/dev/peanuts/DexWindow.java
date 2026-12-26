package dev.peanuts;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Build;
import android.os.OutcomeReceiver;
import android.util.Log;
import android.view.Display;

/**
 * A game on Samsung DeX or Android's desktop starts in a window there. It asks for the whole screen once on each display (Android 14); the manifest's DeX launch
 * size of 0 asks the same of older DeX. A player who makes it a window again keeps it.
 */
public final class DexWindow {
    private static int asked = Display.INVALID_DISPLAY;

    private DexWindow() {}

    /** The game's window has the focus, or its display changed */
    public static void fill(Activity a) {
        Display d = a.getDisplay();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || d == null || d.getDisplayId() == asked || !a.hasWindowFocus() || d.getDisplayId() == Display.DEFAULT_DISPLAY || !(PeanutsPrefs.DEX || Screens.onTv(a))) return;
        Rect w = a.getWindowManager().getCurrentWindowMetrics().getBounds(), all = a.getWindowManager().getMaximumWindowMetrics().getBounds();
        if (w.width() >= all.width() && w.height() >= all.height()) return;
        asked = d.getDisplayId();
        try {
            a.requestFullscreenMode(Activity.FULLSCREEN_MODE_REQUEST_ENTER, new OutcomeReceiver<Void, Throwable>() {
                @Override public void onResult(Void v) { Log.i(Companion.TAG, "the game's window takes the whole desktop screen"); }
                @Override public void onError(Throwable e) { Log.w(Companion.TAG, "the game's window stays as the desktop made it (" + w.width() + "x" + w.height() + " of " + all.width() + "x" + all.height() + "): " + e.getMessage()); }
            });
        } catch (RuntimeException e) { Log.w(Companion.TAG, "full screen on the desktop: " + e); }
    }
}
