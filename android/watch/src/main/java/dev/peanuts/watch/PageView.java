package dev.peanuts.watch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

/**
 * The companion's page on the watch: the last frame the phone sent, moved at once to the zoom and place the player wants (the phone draws the next one there,
 * WatchProto.place), the player's finger on the page in page pixels, and the crown for the zoom. Zoomed in, a drag that starts at the edge of the screen moves
 * the page; every other touch is the page's. UI thread.
 */
final class PageView extends View {
    interface Link {
        /** A finger on the page, in page pixels */
        void touch(boolean down, float x, float y);
        /** The zoom and place the player wants */
        void view(float zoom, float cx, float cy);
    }

    private static final long MOVE_GAP_MS = 33, VIEW_GAP_MS = 60, HINT_MS = 3500, LINK_MS = 2500;

    private final Link link;
    private final boolean round;
    private Bitmap frame;
    private int pw, ph;              // the page's size
    private float fs, ftx, fty;      // where the frame has the page (screen = page * fs + ft)
    private float zoom = 1f, cx = .5f, cy = .5f, minZoom = 1f;
    private final float[] want = new float[5];
    private final Matrix matrix = new Matrix();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint();
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private String status;
    private long hintUntil, linkUntil;
    private String hint, linkLabel;
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);

    // the finger
    private boolean panning, touching;
    private float lastX, lastY, pageX, pageY;
    private long moveSentAt;
    private boolean viewDue;
    private long viewSentAt;
    private final Runnable sendView = this::sendView;

    PageView(Context c, Link link, boolean round) {
        super(c);
        this.link = link;
        this.round = round;
        setFocusable(true);
        setFocusableInTouchMode(true);
        setKeepScreenOn(false);
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(0xccffd95a);   // the app's yellow
        shade.setColor(0xb0000000);
        text.setColor(Color.WHITE);
        text.setTextAlign(Paint.Align.LEFT);
        small.setColor(0xccffffff);
        small.setTextAlign(Paint.Align.CENTER);
    }

    /** Which way the frames come (Wi-Fi, Bluetooth): said at the screen's foot for a moment when it changes */
    void link(String s) { linkLabel = s; linkUntil = SystemClock.uptimeMillis() + LINK_MS; invalidate(); }

    /** A new frame from the phone, with where it has the page */
    void frame(Bitmap b, int pw, int ph, float s, float tx, float ty) {
        boolean first = frame == null;
        frame = b;
        if (pw != this.pw || ph != this.ph) {
            this.pw = pw; this.ph = ph;
            minZoom = WatchProto.minZoom(pw, ph, getWidth(), getHeight(), round);
            zoom = Math.max(minZoom, Math.min(WatchProto.MAX_ZOOM, zoom));
        }
        fs = s; ftx = tx; fty = ty;
        if (first && hint != null) hintUntil = SystemClock.uptimeMillis() + HINT_MS;
        invalidate();
    }

    /** Text over the page (or in its place); null: none */
    void status(String s) { status = s; invalidate(); }

    /** The help shown over the first frame */
    void hint(String s) { hint = s; }

    /** The phone's game ended or another began: the next page starts as a new one */
    void clear() { frame = null; pw = ph = 0; zoom = 1f; cx = cy = .5f; panning = touching = false; invalidate(); }

    boolean hasFrame() { return frame != null; }

    @Override protected void onDraw(Canvas c) {
        c.drawColor(Color.BLACK);
        int w = getWidth(), h = getHeight();
        if (frame != null && pw > 0 && ph > 0 && fs > 0) {
            WatchProto.place(pw, ph, w, h, zoom, cx, cy, want);
            float k = want[0] / fs;
            matrix.setScale(k, k);
            matrix.postTranslate(want[1] - ftx * k, want[2] - fty * k);
            c.drawBitmap(frame, matrix, paint);
            if (panning) {
                ring.setStrokeWidth(w * 0.03f);
                if (round) c.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f - w * 0.015f, ring);
                else c.drawRect(w * 0.015f, h * 0.015f, w - w * 0.015f, h - h * 0.015f, ring);
            }
        }
        long now = SystemClock.uptimeMillis();
        if (linkLabel != null && now < linkUntil && frame != null) {
            small.setTextSize(Math.min(w, h) * 0.06f);
            c.drawText(linkLabel, w / 2f, h * 0.9f, small);
            postInvalidateDelayed(Math.max(16, linkUntil - now));
        }
        String say = status != null ? status : now < hintUntil ? hint : null;
        if (say != null) {
            text.setTextSize(Math.min(w, h) * 0.075f);
            int width = (int) (w * 0.72f);
            StaticLayout l = StaticLayout.Builder.obtain(say, 0, say.length(), text, width).setAlignment(Layout.Alignment.ALIGN_CENTER).build();
            float top = (h - l.getHeight()) / 2f;
            if (frame != null) c.drawRect(0, top - h * 0.04f, w, top + l.getHeight() + h * 0.04f, shade);
            c.save();
            c.translate((w - width) / 2f, top);
            l.draw(c);
            c.restore();
            if (status == null) postInvalidateDelayed(Math.max(16, hintUntil - SystemClock.uptimeMillis()));
        }
    }

    /** At the edge of the screen: a drag from there moves the page while it is zoomed in */
    private boolean atEdge(float x, float y) {
        int w = getWidth(), h = getHeight();
        if (round) {
            float r = Math.min(w, h) / 2f;
            return Math.hypot(x - w / 2f, y - h / 2f) > r * 0.8f;
        }
        float m = Math.min(w, h) * 0.12f;
        return x < m || y < m || x > w - m || y > h - m;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (frame == null || pw <= 0) return true;
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                hintUntil = 0;
                if (zoom > 1.02f && atEdge(x, y)) { panning = true; lastX = x; lastY = y; invalidate(); return true; }
                WatchProto.place(pw, ph, getWidth(), getHeight(), zoom, cx, cy, want);
                float px = (x - want[1]) / want[0], py = (y - want[2]) / want[0];
                if (px < 0 || py < 0 || px >= pw || py >= ph) return true;   // beside the page: nothing
                touching = true;
                pageX = px; pageY = py;
                link.touch(true, px, py);
                moveSentAt = SystemClock.uptimeMillis();
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                if (panning) {
                    WatchProto.place(pw, ph, getWidth(), getHeight(), zoom, cx, cy, want);
                    cx -= (x - lastX) / (want[0] * pw);
                    cy -= (y - lastY) / (want[0] * ph);
                    WatchProto.place(pw, ph, getWidth(), getHeight(), zoom, cx, cy, want);
                    cx = want[3]; cy = want[4];
                    lastX = x; lastY = y;
                    viewChanged();
                } else if (touching) {
                    WatchProto.place(pw, ph, getWidth(), getHeight(), zoom, cx, cy, want);
                    pageX = Math.max(0, Math.min(pw - 1, (x - want[1]) / want[0]));
                    pageY = Math.max(0, Math.min(ph - 1, (y - want[2]) / want[0]));
                    long now = SystemClock.uptimeMillis();
                    if (now - moveSentAt >= MOVE_GAP_MS) { moveSentAt = now; link.touch(true, pageX, pageY); }
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (panning) { panning = false; invalidate(); }
                if (touching) { touching = false; link.touch(false, pageX, pageY); }
                return true;
            default:
                return true;
        }
    }

    /** The crown: turned forward it zooms in */
    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_SCROLL && e.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            zoomBy(-e.getAxisValue(MotionEvent.AXIS_SCROLL));
            return true;
        }
        return super.onGenericMotionEvent(e);
    }

    private void zoomBy(float steps) {
        if (frame == null || pw <= 0) return;
        float z = (float) (zoom * Math.pow(1.15, steps));
        z = Math.max(minZoom, Math.min(WatchProto.MAX_ZOOM, z));
        if (z == zoom) return;
        zoom = z;
        WatchProto.place(pw, ph, getWidth(), getHeight(), zoom, cx, cy, want);
        cx = want[3]; cy = want[4];
        hintUntil = 0;
        viewChanged();
    }

    private void viewChanged() {
        invalidate();
        if (viewDue) return;
        viewDue = true;
        long wait = Math.max(0, VIEW_GAP_MS - (SystemClock.uptimeMillis() - viewSentAt));
        postDelayed(sendView, wait);
    }

    private void sendView() {
        viewDue = false;
        viewSentAt = SystemClock.uptimeMillis();
        link.view(zoom, cx, cy);
    }

    /** The view to send again after a HELLO (the phone starts each watch at the page's middle, fitted) */
    void resendView() { if (pw > 0) sendView(); }
}
