package dev.peanuts;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceControlViewHost;
import android.view.View;
import android.widget.FrameLayout;

import dev.peanuts.pad.PadProto;

/**
 * The game's side of Peanuts Pad (android/pad), a separate app the player opens on the phone while the game is on a monitor or Samsung DeX. The game's process
 * draws the controls and the companion itself, into the pad's window (SurfaceControlViewHost), so touches arrive here as in a window of its own, and no activity
 * of this app has to open on the phone's screen from the desktop. Everything here runs on the UI thread.
 */
final class PadLink {
    /** The game, as the link needs it */
    interface Game {
        /** It is on another display than the phone's own */
        boolean elsewhere();
        String name();
        /** The view for the phone's screen (c: that display's), or null when the game takes none now; top: the cutout's height */
        View open(Context c, int top);
        void close();
        void back();
        void key(KeyEvent e);
        void motion(MotionEvent e);
    }

    private static final String TAG = "peanuts";
    private static PadLink current;

    private final Context app;
    private final Game game;
    private final Handler ui = new Handler(Looper.getMainLooper(), this::heard);
    private final Messenger me = new Messenger(ui);
    private Messenger pad;                 // the pad that shows the picture
    private IBinder.DeathRecipient death;
    private SurfaceControlViewHost host;
    private IBinder token;                 // what the picture was made for
    private String place;

    private PadLink(Context c, Game g) { app = c.getApplicationContext(); game = g; }

    static void start(Context c, Game g) {
        stop();
        PadLink l = current = new PadLink(c, g);
        String p = l.app.getPackageName();
        IntentFilter f = new IntentFilter(p + PadProto.HELLO);
        if (android.os.Build.VERSION.SDK_INT >= 33) l.app.registerReceiver(l.hello, f, p + PadProto.PERMISSION, null, Context.RECEIVER_EXPORTED);
        else l.app.registerReceiver(l.hello, f, p + PadProto.PERMISSION, null);
    }

    static void stop() {
        PadLink l = current;
        if (l == null) return;
        current = null;
        try { l.app.unregisterReceiver(l.hello); } catch (RuntimeException ignored) { }
        l.drop(PadProto.GONE);
    }

    /** The game may have moved: a pad shows nothing for a game on the phone's own screen */
    static void check() { PadLink l = current; if (l != null && l.host != null && !l.game.elsewhere()) l.drop(PadProto.ON_PHONE); }

    private final BroadcastReceiver hello = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            Bundle b = i.getBundleExtra(PadProto.ASK);
            Messenger to = b == null ? null : b.getParcelable(PadProto.TO);
            IBinder token = b == null ? null : b.getBinder(PadProto.TOKEN);
            if (to == null || token == null) return;
            if (!game.elsewhere()) { say(to, PadProto.ON_PHONE, null); return; }
            show(to, token, b.getInt(PadProto.DISPLAY), b.getInt(PadProto.WIDTH), b.getInt(PadProto.HEIGHT), b.getInt(PadProto.TOP));
        }
    };

    private void show(Messenger to, IBinder token, int display, int w, int h, int top) {
        Display d = app.getSystemService(DisplayManager.class).getDisplay(display);
        if (d == null || w <= 0 || h <= 0) return;
        String at = display + " " + w + "x" + h + " " + top;
        if (host != null && to.equals(pad) && token.equals(this.token) && at.equals(place)) return;   // asked again before the answer was there
        drop(0);   // turned, folded or opened again: the picture is made for the new place
        View v = game.open(new ContextThemeWrapper(app.createDisplayContext(d), android.R.style.Theme_DeviceDefault_NoActionBar), top);
        if (v == null) return;
        this.token = token;
        place = at;
        try {
            host = new SurfaceControlViewHost(v.getContext(), d, token);
            FrameLayout root = new Root(v.getContext());
            root.addView(v, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            host.setView(root, w, h);
            pad = to;
            death = () -> ui.post(() -> { if (pad == to) drop(0); });
            to.getBinder().linkToDeath(death, 0);
            Bundle b = new Bundle();
            b.putParcelable(PadProto.PICTURE, host.getSurfacePackage());
            b.putString(PadProto.NAME, game.name());
            say(to, PadProto.SHOWN, b);
            Log.i(TAG, "Peanuts Pad shows the controls, " + w + "x" + h);
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, "Peanuts Pad: the controls could not be shown there: " + e);
            pad = to;
            drop(PadProto.GONE);
        }
    }

    /** A touch gives the picture the phone's focus, and with it Back and a controller's keys and sticks: the game's, all of them */
    private final class Root extends FrameLayout {
        Root(Context c) { super(c); }
        @Override public boolean dispatchKeyEvent(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && !e.isFromSource(InputDevice.SOURCE_GAMEPAD)) { if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) game.back(); return true; }
            if (e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK) || KeyEvent.isGamepadButton(e.getKeyCode())) { game.key(e); return true; }
            return super.dispatchKeyEvent(e);
        }
        @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
            if (e.isFromSource(InputDevice.SOURCE_JOYSTICK)) { game.motion(e); return true; }
            return super.dispatchGenericMotionEvent(e);
        }
    }

    /** The picture goes; why: what the pad is told, 0 nothing */
    private void drop(int why) {
        Messenger to = pad;
        pad = null;
        if (to != null) {
            if (death != null) try { to.getBinder().unlinkToDeath(death, 0); } catch (RuntimeException ignored) { }
            if (why != 0) say(to, why, null);
        }
        death = null;
        SurfaceControlViewHost h = host;
        host = null;
        if (h == null) { if (to != null) game.close(); return; }
        game.close();
        h.release();
    }

    private void say(Messenger to, int what, Bundle b) {
        Message m = Message.obtain(null, what);
        if (b != null) m.setData(b);
        m.replyTo = me;
        try { to.send(m); } catch (RemoteException e) { Log.i(TAG, "Peanuts Pad is gone"); }
    }

    private boolean heard(Message m) {
        if (current != this || pad == null || m.replyTo == null || !m.replyTo.equals(pad)) return true;
        Bundle b = m.getData();
        switch (m.what) {
            case PadProto.BYE: drop(0); break;
            case PadProto.BACK: game.back(); break;
            case PadProto.KEY: { KeyEvent e = b.getParcelable(PadProto.EVENT); if (e != null) game.key(e); break; }
            case PadProto.MOTION: { MotionEvent e = b.getParcelable(PadProto.EVENT); if (e != null) game.motion(e); break; }
            default:
        }
        return true;
    }
}
