package be.nova.phone;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The same bar as on the PC (overlay.ratel: colours, icons, sizes), above other apps: what Nova does and what she heard. Main thread only. */
final class Bar {
    private static final int TEXT = 0xFFF5F3FF, CLOCK = 0xFFA59BC0;
    private final Context c;
    private final WindowManager windows;
    private final Handler clock = new Handler(Looper.getMainLooper());
    private final Runnable hide = this::hide;
    private LinearLayout box;                              // null = not on the screen
    private Icon icon;
    private TextView text, time;
    private WindowManager.LayoutParams at;
    private long busy;                                     // since when she thinks or acts

    Bar(Context c) { this.c = c; windows = c.getSystemService(WindowManager.class); }

    private static boolean works(String state) { return state.equals("think") || state.equals("act"); }

    /** state: listen, think, act, done or error, as on the PC. through: touches go through it, because she taps on the screen herself. ms: hides by itself after this; 0 = stays. */
    void show(String state, String what, boolean through, int ms) {
        clock.removeCallbacks(hide);
        if (box == null && !build()) return;
        if (!(works(state) && works(icon.state))) busy = SystemClock.elapsedRealtime();   // one clock runs through both
        icon.show(state); Ui.set(text, what); text.setMaxLines(state.equals("done") || state.equals("listen") ? 4 : 1);
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | (through ? WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE : 0); float alpha = through ? .79f : 1;   // above .8 Android stops the touches below it
        if (at.flags != flags) { at.flags = flags; at.alpha = alpha; windows.updateViewLayout(box, at); }
        tick(); if (ms > 0) clock.postDelayed(hide, ms);
    }

    private boolean build() {
        if (!Settings.canDrawOverlays(c)) return false;
        LinearLayout l = new Pill(c); l.setGravity(Gravity.CENTER_VERTICAL);
        icon = new Icon(c); l.addView(icon, Ui.dp(c, 20), Ui.dp(c, 20));
        Typeface letters = Typeface.create(Typeface.SANS_SERIF, 500, false);
        text = Ui.text(c, "", 15, TEXT); text.setTypeface(letters); text.setEllipsize(TextUtils.TruncateAt.END); text.setMaxWidth(Math.min(Ui.dp(c, 480), c.getResources().getDisplayMetrics().widthPixels - Ui.dp(c, 150)));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2); p.leftMargin = Ui.dp(c, 10); l.addView(text, p);
        time = Ui.text(c, "", 13, CLOCK); time.setFontFeatureSettings("tnum"); time.setMinWidth(Ui.dp(c, 32)); time.setGravity(Gravity.END); p = new LinearLayout.LayoutParams(-2, -2); p.leftMargin = Ui.dp(c, 8); l.addView(time, p);
        l.setOnClickListener(v -> {
            NovaService j = NovaService.me; if (j == null) return;
            if (j.brain.inCall()) c.startActivity(new Intent(c, CallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); else { j.before = Brain.S.IDLE; j.brain.stop(); hide(); }
        });
        at = new WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        at.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL; at.setTitle("Nova"); at.windowAnimations = android.R.style.Animation_Toast;
        try { windows.addView(l, at); } catch (RuntimeException e) { Log.w(NovaService.TAG, "bar: " + e); return false; }
        box = l; return true;
    }

    private void tick() {
        if (box == null) return;
        long s = works(icon.state) ? (SystemClock.elapsedRealtime() - busy) / 1000 : 0;
        Ui.set(time, s < 3 ? "" : s < 60 ? s + " s" : s / 60 + ":" + String.format("%02d", s % 60)); Ui.show(time, works(icon.state));
        clock.removeCallbacks(this.ticks); clock.postDelayed(this.ticks, 500);
    }
    private final Runnable ticks = this::tick;

    boolean failed() { return box != null && icon.state.equals("error"); }
    void hide() { clock.removeCallbacksAndMessages(null); if (box != null) { windows.removeView(box); box = null; } }

    /** The box: dark, round ends, a thin purple rim with light from above, a soft shadow around it. */
    private static final class Pill extends LinearLayout {
        private final Paint back = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int room;                            // for the shadow
        Pill(Context c) {
            super(c); setWillNotDraw(false); room = Ui.dp(c, 12); setPadding(room + Ui.dp(c, 14), room + Ui.dp(c, 9), room + Ui.dp(c, 18), room + Ui.dp(c, 9)); setMinimumHeight(2 * room + Ui.dp(c, 42));
            back.setColor(0xEB0F0B18); back.setShadowLayer(Ui.dp(c, 8), 0, Ui.dp(c, 3), 0x8C05020C); rim.setStyle(Paint.Style.STROKE); rim.setStrokeWidth(Math.max(1, Ui.dp(c, 1)));
        }
        /** Always the width of its content, which has its own limit: Android first offers a narrow width, and then the clock would wrap. */
        @Override protected void onMeasure(int w, int h) { super.onMeasure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), h); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { rim.setShader(new LinearGradient(0, room, 0, h - room, 0xC7A78BFA, 0x66A78BFA, Shader.TileMode.CLAMP)); }
        @Override protected void onDraw(Canvas g) {
            float r = Math.min((getHeight() - 2 * room) / 2f, Ui.dp(getContext(), 24)), e = rim.getStrokeWidth() / 2;
            g.drawRoundRect(room, room, getWidth() - room, getHeight() - room, r, r, back); g.drawRoundRect(room + e, room + e, getWidth() - room - e, getHeight() - room - e, r, r, rim);
        }
    }

    /** The moving icon, drawn in a field of 20 x 20 with the numbers of overlay_icon. */
    private static final class Icon extends View {
        private static final double[] SPEEDS = {3.1, 4.3, 3.7, 4.9};
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        String state = "";
        private long since;
        Icon(Context c) { super(c); pen.setStrokeCap(Paint.Cap.ROUND); ring.setStyle(Paint.Style.STROKE); ring.setStrokeWidth(2.5f); }

        void show(String s) {
            if (s.equals(state)) return;
            state = s; since = SystemClock.elapsedRealtime(); invalidate();
            pen.setColor(s.equals("done") ? 0xFF4ADE80 : s.equals("error") ? 0xFFFB7185 : s.equals("think") ? 0xFFC4B5FD : 0xFFC084FC);
            ring.setShader(new SweepGradient(10, 10, 0x29C084FC, 0xFFC084FC));
        }
        private void line(Canvas g, double x0, double y0, double x1, double y1, double r, double alpha) {
            pen.setStrokeWidth((float) (2 * r)); pen.setAlpha((int) (255 * Math.max(0, Math.min(1, alpha)))); g.drawLine((float) x0, (float) y0, (float) x1 + .001f, (float) y1, pen);
        }
        @Override protected void onDraw(Canvas g) {
            double t = (SystemClock.elapsedRealtime() - since) / 1000.0; g.scale(getWidth() / 20f, getHeight() / 20f);
            switch (state) {
                case "listen": for (int q = 0; q < 4; q++) { double h = 1.4 + 5.2 * Math.abs(Math.sin(t * SPEEDS[q] + q * 1.3)), x = 3.4 + 4.4 * q; line(g, x, 10 - h, x, 10 + h, 1.25, 1); } break;
                case "think": for (int q = 0; q < 3; q++) { double p = Math.max(0, Math.sin(t * 5 - q * .9)), x = 3.4 + 6.6 * q, y = 10.6 - 2.6 * p; line(g, x, y, x, y, 2.1, .45 + .55 * p); } break;
                case "act": g.save(); g.rotate((float) (t * 1.1 % 1 * 360), 10, 10); g.drawCircle(10, 10, 7.2f, ring); g.restore(); break;
                case "done": {
                    double p = Math.min(t / .12, 1), q = Math.min(Math.max(t / .12 - 1, 0) / 1.5, 1); line(g, 10, 10, 10, 10, 9, .2); line(g, 6, 10.4, 6 + 2.8 * p, 10.4 + 2.8 * p, 1.05, 1);
                    if (q > 0) line(g, 8.8, 13.2, 8.8 + 5.4 * q, 13.2 - 6 * q, 1.05, 1); if (q >= 1) return; break;
                }
                default: line(g, 10, 10, 10, 10, 9, .2 * (1.3 + .7 * Math.sin(t * 5))); line(g, 10, 5.8, 10, 10.6, 1.15, 1); line(g, 10, 14, 10, 14, 1.25, 1);
            }
            postInvalidateOnAnimation();
        }
    }
}
