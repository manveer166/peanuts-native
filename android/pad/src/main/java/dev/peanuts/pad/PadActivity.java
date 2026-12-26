package dev.peanuts.pad;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceControlViewHost;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Peanuts Pad: the phone as the controller of a game that Peanuts DeX plays on a monitor. It draws none of it: the game's process gives its controls and companion
 * as a surface (PadLink), and touches on it go straight there. Until then it says what it finds: the app, the monitor and the game.
 */
public final class PadActivity extends Activity {
    private static final int ASK_MS = 1000;
    private final Handler ui = new Handler(Looper.getMainLooper(), this::heard);
    private final Messenger me = new Messenger(ui);
    private FrameLayout root;
    private SurfaceView place;
    private LinearLayout wait;
    private TextView app, monitor, game;
    private Button open;
    private Messenger peer;
    private IBinder.DeathRecipient death;
    private boolean started, surface, shown;
    private int w, h, asked;
    private String note;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        getWindow().setDecorFitsSystemWindows(false);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        wait = new LinearLayout(this);
        wait.setOrientation(LinearLayout.VERTICAL);
        wait.setGravity(Gravity.CENTER);
        int p = dp(28);
        wait.setPadding(p, p, p, p);
        TextView t = line(26);
        t.setText("Peanuts Pad");
        app = line(17); monitor = line(17); game = line(17);
        open = new Button(this);
        open.setText("Open Peanuts on the monitor");
        open.setAllCaps(false);
        open.setOnClickListener(v -> openThere());
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        l.topMargin = dp(20);
        wait.addView(open, l);
        root.addView(wait, new FrameLayout.LayoutParams(-1, -1));
        this.root = root;
        makePlace();
        setContentView(root);
    }

    /** The place for the picture, a new one after each picture that ended: the last frame of a game that is gone would stay in the old one */
    private void makePlace() {
        if (place != null) root.removeView(place);
        surface = false; w = h = 0;
        place = new SurfaceView(this);
        place.setZOrderOnTop(true);   // its window has to be above this one for touches to reach the game's views
        place.getHolder().setFormat(PixelFormat.TRANSPARENT);
        place.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder s) { surface = true; }
            @Override public void surfaceChanged(SurfaceHolder s, int f, int nw, int nh) { if (nw != w || nh != h) { w = nw; h = nh; again(); } }
            @Override public void surfaceDestroyed(SurfaceHolder s) { if (place != null && s == place.getHolder()) surface = false; }
        });
        root.addView(place, new FrameLayout.LayoutParams(-1, -1));
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView line(int sp) {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(sp);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(7), 0, dp(7));
        wait.addView(t);
        return t;
    }

    @Override protected void onStart() { super.onStart(); started = true; note = null; asked = 0; ui.post(ask); }

    @Override protected void onStop() {
        started = false;
        ui.removeCallbacks(ask);
        send(PadProto.BYE, null);
        lost();
        super.onStop();
    }

    @Override public void onWindowFocusChanged(boolean on) {
        super.onWindowFocusChanged(on);
        WindowInsetsController c = getWindow().getInsetsController();
        if (!on || c == null) return;
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        c.hide(WindowInsets.Type.systemBars());
        getWindow().getDecorView().requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_JOYSTICK);
    }

    // ---- Asking for the picture ----

    private final Runnable ask = new Runnable() {
        @Override public void run() {
            if (!started) return;
            if (!shown) { hello(); look(); }
            ui.postDelayed(this, ASK_MS);
        }
    };

    /** The place changed (a turn, a fold): the picture is made again for it */
    private void again() { if (started) hello(); }

    private void hello() {
        if (!surface || w <= 0 || h <= 0 || place.getHostToken() == null || getDisplay() == null) return;
        Bundle b = new Bundle();
        b.putParcelable(PadProto.TO, me);
        b.putBinder(PadProto.TOKEN, place.getHostToken());
        b.putInt(PadProto.DISPLAY, getDisplay().getDisplayId());
        b.putInt(PadProto.WIDTH, w);
        b.putInt(PadProto.HEIGHT, h);
        WindowInsets in = getWindow().getDecorView().getRootWindowInsets();
        DisplayCutout c = in == null ? null : in.getDisplayCutout();
        b.putInt(PadProto.TOP, c == null ? 0 : c.getSafeInsetTop());
        sendBroadcast(new Intent(BuildConfig.GAME + PadProto.HELLO).setPackage(BuildConfig.GAME).addFlags(Intent.FLAG_RECEIVER_FOREGROUND).putExtra(PadProto.ASK, b));
        asked++;
    }

    private boolean heard(Message m) {
        if (!started) return true;
        switch (m.what) {
            case PadProto.SHOWN: {
                SurfaceControlViewHost.SurfacePackage p = m.getData().getParcelable(PadProto.PICTURE);
                if (p == null) return true;
                follow(m.replyTo);
                place.setChildSurfacePackage(p);
                shown = true;
                wait.setVisibility(View.INVISIBLE);
                break;
            }
            case PadProto.ON_PHONE:
                lost();
                note = "The game is on this phone's screen. Start it from Peanuts on the monitor.";
                asked = 0;
                look();
                break;
            case PadProto.GONE:
                lost();
                note = null;
                asked = 0;
                look();
                break;
            default:
        }
        return true;
    }

    private void follow(Messenger m) {
        unfollow();
        peer = m;
        death = () -> ui.post(() -> { if (peer == m) { lost(); note = null; asked = 0; look(); } });
        try { m.getBinder().linkToDeath(death, 0); } catch (RemoteException e) { lost(); }
    }

    private void unfollow() {
        if (peer != null && death != null) try { peer.getBinder().unlinkToDeath(death, 0); } catch (RuntimeException ignored) { }
        peer = null; death = null;
    }

    private void lost() { unfollow(); if (shown) makePlace(); shown = false; wait.setVisibility(View.VISIBLE); }

    // ---- What it finds, while there is no picture ----

    private Display monitor() {
        for (Display d : getSystemService(DisplayManager.class).getDisplays()) if (d.getDisplayId() != Display.DEFAULT_DISPLAY && d.getState() != Display.STATE_OFF) return d;
        return null;
    }

    private boolean installed() {
        try { getPackageManager().getPackageInfo(BuildConfig.GAME, 0); return true; } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    private void look() {
        boolean in = installed();
        boolean key = checkSelfPermission(BuildConfig.GAME + PadProto.PERMISSION) == PackageManager.PERMISSION_GRANTED;
        Display d = monitor();
        app.setText(!in ? "✗  Peanuts is not installed" : key ? "✓  Peanuts is installed" : "✗  Peanuts and this app do not match. Install both again.");
        monitor.setText(d == null ? "✗  No monitor. Connect it and start DeX." : "✓  Monitor: " + d.getName() + ", " + d.getMode().getPhysicalWidth() + " x " + d.getMode().getPhysicalHeight());
        game.setText("✗  " + (note != null && asked < 3 ? note : "No game is running. Start one in Peanuts on the monitor."));
        if (note != null && asked >= 3) note = null;
        open.setEnabled(in && d != null);
    }

    private void openThere() {
        Display d = monitor();
        Intent i = getPackageManager().getLaunchIntentForPackage(BuildConfig.GAME);
        if (d == null || i == null) return;
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeBasic().setLaunchDisplayId(d.getDisplayId()).toBundle()); }
        catch (RuntimeException e) { note = "Android did not open it there. Open Peanuts from the desktop on the monitor."; asked = -5; look(); }
    }

    // ---- What reaches this window but is the game's ----

    private void send(int what, android.os.Parcelable event) {
        if (peer == null) return;
        Message m = Message.obtain(null, what);
        if (event != null) { Bundle b = new Bundle(); b.putParcelable(PadProto.EVENT, event); m.setData(b); }
        m.replyTo = me;
        try { peer.send(m); } catch (RemoteException ignored) { }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (shown && (e.isFromSource(InputDevice.SOURCE_GAMEPAD) || KeyEvent.isGamepadButton(e.getKeyCode()) || e.isFromSource(InputDevice.SOURCE_JOYSTICK))) { send(PadProto.KEY, e); return true; }
        return super.dispatchKeyEvent(e);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (shown && e.isFromSource(InputDevice.SOURCE_JOYSTICK)) { send(PadProto.MOTION, e); return true; }
        return super.dispatchGenericMotionEvent(e);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { if (shown) send(PadProto.BACK, null); else super.onBackPressed(); }
}
