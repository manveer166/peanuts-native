package dev.peanuts;

import android.app.Activity;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * The companion on a Pixel Watch, when this APK has it: dev.peanuts.watch.WatchLink is built only with -PnxWatch=true (android/watch/README.md), which adds the
 * Wear OS Data Layer, so the launcher's own code reaches it by name and does nothing without it. Companion calls these with the game's companion: start once it
 * has loaded, away and back with the game's activity, stop when the game ends. UI thread.
 */
public final class WatchHook {
    private static final String TAG = "peanuts-watch";
    private WatchHook() {}

    private static boolean looked, here;
    private static Method start, away, back, stop;
    private static volatile boolean viewing;

    private static boolean find() {
        if (looked) return here;
        looked = true;
        try {
            Class<?> c = Class.forName("dev.peanuts.watch.WatchLink");
            start = c.getMethod("start", Activity.class, String.class);
            away = c.getMethod("away");
            back = c.getMethod("back", Activity.class);
            stop = c.getMethod("stop");
            here = true;
            Log.i(TAG, "this build can show the companion on a watch");
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
            here = false;   // an APK built without -PnxWatch
        }
        return here;
    }

    private static void call(String what, Object... args) {
        if (!find()) return;
        Method m = "start".equals(what) ? start : "away".equals(what) ? away : "back".equals(what) ? back : stop;
        try { m.invoke(null, args); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError e) { Log.w(TAG, "watch link " + what + ": " + e); }
    }

    static void start(Activity game, String gameName) { call("start", game, gameName); }
    static void away() { call("away"); }
    static void back(Activity game) { call("back", game); }
    static void stop() { call("stop"); viewing(false); }

    /** WatchLink: a watch shows the page now, or no longer. The page beside the game gives the game its whole screen while one does (Companion.besideFree) */
    public static void viewing(boolean on) {
        if (viewing == on) return;
        viewing = on;
        Log.i(TAG, on ? "a watch shows the companion" : "no watch shows the companion");
        CompanionBeside.update();
    }

    /** Whether a watch shows the page now */
    static boolean viewing() { return viewing; }
}
