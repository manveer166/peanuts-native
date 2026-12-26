package dev.nxnative.android;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import dev.peanuts.touch.PadPage;

/**
 * The device's own screen as the controller while the game is on a TV, a monitor or Samsung DeX: the companion's page, when the game has one, and the on-screen
 * controls around it. dev.peanuts.CompanionScreen, the activity on that screen in the game's process, makes one and shows it.
 * <p>
 * The controls are a TouchControls of this screen (its density, its shape, the player's layout for that shape), and the only one that talks to the host while it
 * is up. The one in the game's window is relayed then: it draws nothing, and a click or a touch on the game's picture there is still the game's touchscreen.
 * What the player would tap over the game is here too, since the TV takes no touch: the in-game menu (InGamePanel.openBottom), Paused, and the Players window.
 */
public final class PhonePad extends FrameLayout {
    /** The companion's page as this screen needs it (dev.peanuts.CompanionPage) */
    public interface Page {
        /** A finger on the page's view, in its pixels */
        void finger(int id, float x, float y, boolean down);
        /** The page's width / height, 0 while it is not known */
        float aspect();
    }

    /** The page's shape until the companion tells its own: the AYN Thor's second screen, which companions are made for */
    private static final float ASPECT = 1240f / 1080f;
    private static final int TICK_MS = 200;
    private static PhonePad current;   // UI thread

    private final GameActivity game;
    private final TouchControls touch;
    private Page page;
    private View pageView;
    private View menu;      // the in-game menu's host while it is open
    private TextView paused;
    private View join;
    private boolean closed;

    /** The controller for the running game on this screen, or null when no game runs here or its host takes no touches */
    public static PhonePad open(Context screen) {
        GameActivity g = GameActivity.running();
        if (g == null || !Native.hasInput()) return null;
        if (current != null) current.close();
        return current = new PhonePad(screen, g);
    }

    /** Whether the device's screen is the controller now */
    static boolean up() { return current != null; }

    /** The game went to a TV or monitor with this controller wanted, or is back on a screen of the device: whether its own window draws the on-screen controls */
    public static void onTv(Activity a, boolean on) { if (a instanceof GameActivity) ((GameActivity) a).padAway(on); }

    private PhonePad(Context c, GameActivity g) {
        super(c);
        game = g;
        setBackgroundColor(Color.BLACK);
        setMotionEventSplittingEnabled(false);   // every finger is the controls' (they hand the page its own)
        touch = g.padOpened(c, new TouchControls.Pad() {
            @Override public void finger(int id, float x, float y, boolean down) { if (page != null) page.finger(id, x, y, down); }
            @Override public void placed(float[] at) { post(() -> place(at)); }   // told in a layout pass
        });
        addView(touch, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        tick.run();
    }

    /** The companion's page under the controls */
    public void page(View v, Page p) {
        if (closed || pageView != null) return;
        page = p;
        pageView = v;
        addView(v, 0, new LayoutParams(0, 0));
        look();
    }

    /** The cutout's height at the top, for a window that hears of none (Peanuts Pad's) */
    public void top(int px) { touch.padTop(px); }

    private void place(float[] at) {
        if (pageView == null || closed) return;
        LayoutParams l = (LayoutParams) pageView.getLayoutParams();
        int x = Math.round(at[0]), y = Math.round(at[1]), w = Math.round(at[2]), h = Math.round(at[3]);
        if (l.leftMargin == x && l.topMargin == y && l.width == w && l.height == h) return;
        l.gravity = Gravity.TOP | Gravity.START;
        l.leftMargin = x; l.topMargin = y; l.width = w; l.height = h;
        pageView.setLayoutParams(l);
    }

    private void look() {
        float a = page == null ? 0 : page.aspect();
        touch.padPage(page == null ? 0 : a > 0 ? a : ASPECT);
    }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets in) {
        android.view.DisplayCutout c = in.getDisplayCutout();
        if (c != null) touch.padTop(c.getSafeInsetTop());
        return super.onApplyWindowInsets(in);
    }

    /** What changes with no event here: the page's shape, the game paused, the Players window */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (closed) return;
            look();
            paused(game.isPaused() && menu == null);
            join(CtrlScreen.isOpen());
            postDelayed(this, TICK_MS);
        }
    };

    private void paused(boolean on) {
        if (on == (paused != null)) return;
        if (!on) { removeView(paused); paused = null; return; }
        paused = new TextView(getContext());
        paused.setText("Paused\n\nTap to continue");
        paused.setTextColor(Color.WHITE);
        paused.setTextSize(22);
        paused.setGravity(Gravity.CENTER);
        paused.setBackgroundColor(0xB3000000);
        paused.setOnClickListener(v -> { game.unpause(); paused(false); });
        addView(paused, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    /** The Players window is on the TV with buttons for touch: they are here too (CtrlScreen: 2 the on-screen controls as player 1, 1 continue, 0 cancel) */
    private void join(boolean on) {
        if (on == (join != null)) return;
        if (!on) { removeView(join); join = null; return; }
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(0xE6000000);
        box.setClickable(true);
        TextView t = new TextView(getContext());
        t.setText("The game asks who plays");
        t.setTextColor(Color.WHITE);
        t.setTextSize(20);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        box.addView(button("Play with this phone", 2));
        box.addView(button("Continue", 1));
        box.addView(button("Cancel", 0));
        join = box;
        addView(box, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private Button button(String s, int what) {
        Button b = new Button(getContext());
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(v -> Native.ctrlButton(what));
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(Math.round(260 * getResources().getDisplayMetrics().density), LinearLayout.LayoutParams.WRAP_CONTENT);
        l.topMargin = Math.round(12 * getResources().getDisplayMetrics().density);
        b.setLayoutParams(l);
        return b;
    }

    // ---- The in-game menu on this screen (InGamePanel) ----

    /** The menu's panel over the controls. It was made for the game's window, with the TV's density: drawn at this screen's */
    static void menu(View panel) {
        PhonePad p = current;
        if (p == null) return;
        menuGone();
        if (panel.getParent() instanceof ViewGroup) ((ViewGroup) panel.getParent()).removeView(panel);
        Scaled s = new Scaled(p.getContext(), p.getResources().getDisplayMetrics().density / panel.getResources().getDisplayMetrics().density);
        s.addView(panel, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        p.menu = s;
        p.paused(false);
        p.touch.letGo();
        p.addView(s, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    static void menuGone() {
        PhonePad p = current;
        if (p == null || p.menu == null) return;
        ((ViewGroup) p.menu).removeAllViews();
        p.removeView(p.menu);
        p.menu = null;
    }

    /** Lays its child out at 1 / scale of its size and draws it scale times as large; touches come back in the child's pixels */
    static final class Scaled extends FrameLayout {
        private final float scale;
        Scaled(Context c, float scale) {
            super(c);
            this.scale = scale > 0.2f && scale < 6 ? scale : 1;
            setPivotX(0); setPivotY(0);
            setScaleX(this.scale); setScaleY(this.scale);
        }
        @Override protected void onMeasure(int w, int h) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(Math.round(MeasureSpec.getSize(w) / scale), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.round(MeasureSpec.getSize(h) / scale), MeasureSpec.EXACTLY));
        }
    }

    /** This screen is no controller any more: every button it held is let go, and the game's window has the host again */
    public void close() {
        if (closed) return;
        closed = true;
        removeCallbacks(tick);
        if (menu != null) InGamePanel.closeBottom(true);
        menuGone();
        if (current == this) current = null;
        game.padClosed(touch);
    }
}
