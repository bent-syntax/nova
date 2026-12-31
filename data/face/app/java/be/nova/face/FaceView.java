package be.nova.face;

import static be.nova.face.Face.*;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;
import java.time.LocalTime;

/** Draws the numbers of Face, once per screen refresh. Knows nothing about the laptop. */
final class FaceView extends View {
    private static final int EYES = 0xFFEEF8FB, LINE = 0xFFF4F8F9, BROWS = 0xFF8D9093, GREY_EYES = 0xFF6B6F72, BLUE = 0xFF3EA6FF;
    private static final int SMALL = 4;   // the glow is drawn at a quarter of the size: it is blurred anyway, and that saves most of the work
    final Face face = new Face(System.nanoTime());
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path(), part = new Path(), check = new Path(), bell = new Path();
    private final PathMeasure measure = new PathMeasure();
    private final RenderNode glow = new RenderNode("glow");
    private long last;

    FaceView(Context c) {
        super(c);
        line.setStyle(Paint.Style.STROKE); line.setStrokeCap(Paint.Cap.ROUND); line.setStrokeJoin(Paint.Join.ROUND); fill.setStrokeJoin(Paint.Join.ROUND);
        text.setTextAlign(Paint.Align.CENTER); text.setTextSize(34); text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL)); text.setFontFeatureSettings("tnum");
        check.moveTo(-36, 4); check.lineTo(-10, 30); check.lineTo(40, -28);
        bell.moveTo(-36, 26); bell.quadTo(-24, 14, -24, -6); bell.quadTo(-24, -36, 0, -36); bell.quadTo(24, -36, 24, -6); bell.quadTo(24, 14, 36, 26); bell.close();
        setContentDescription("Gezicht van Nova");
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        glow.setPosition(0, 0, w / SMALL, h / SMALL); glow.setClipToBounds(true);
        float blur = 7f * scale() / SMALL; glow.setRenderEffect(RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL));
    }

    private float scale() { return Math.min(getHeight() / 560f, getWidth() / 1000f); }

    @Override protected void onDraw(Canvas c) {
        long t = System.nanoTime(); if (last != 0) face.step((t - last) / 1e9f); last = t;
        c.drawColor(Color.BLACK);
        if (c.isHardwareAccelerated()) {
            Canvas g = glow.beginRecording(); g.scale(1f / SMALL, 1f / SMALL); field(g, true); glow.endRecording();
            c.save(); c.scale(SMALL, SMALL); c.drawRenderNode(glow); c.restore();
        }
        c.save(); field(c, false); c.restore();
        if (!isShown()) return;
        if (face.state() == S.SLEEPING && face.age() > 4) postInvalidateDelayed(50); else postInvalidateOnAnimation();   // asleep: 20 pictures per second are enough for breathing, and the phone stays cool
    }
    @Override protected void onWindowVisibilityChanged(int v) { super.onWindowVisibilityChanged(v); last = 0; if (v == VISIBLE) invalidate(); }

    private static float up(float v) { return Math.max(0, Math.min(1, v)); }
    private static int mix(int a, int b, float k) {
        k = up(k); return Color.rgb(Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * k), Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * k), Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k));
    }
    private int lit(int color, float alpha) { return Color.argb(Math.round(255 * up(alpha) * up(face.now[LIGHT])), Color.red(color), Color.green(color), Color.blue(color)); }
    private Paint pen(int color, float alpha, float width) { line.setColor(lit(color, alpha)); line.setStrokeWidth(width); return line; }

    /** Everything, in the 1000 x 560 field in the middle of the screen. shine: only what gets a glow. */
    private void field(Canvas c, boolean shine) {
        float[] v = face.now; float s = scale(), side = getWidth() / s / 2, h = getHeight() / s;
        c.save(); c.translate(getWidth() / 2f, getHeight() / 2f); c.scale(s, s);   // the middle of the screen is 500, 280
        if (v[BORDER] > .01f) { fill.setStyle(Paint.Style.FILL); Paint p = pen(BLUE, v[BORDER], 10); c.drawRoundRect(-side + 7, -h / 2 + 7, side - 7, h / 2 - 7, 46, 46, p); }
        c.save(); c.translate(v[FACE_X], v[FACE_Y]); c.rotate(v[TILT]); c.scale(v[SIZE], v[SIZE]); c.translate(-500, -280);
        int eyes = mix(EYES, GREY_EYES, v[GREY]), mouth = mix(LINE, GREY_EYES, v[GREY]);
        if (!shine) { brow(c, 0, 350, 69, 1); brow(c, RIGHT, 650, 77, -1); }
        eye(c, 0, 335, 205, 1, eyes); eye(c, RIGHT, 665, 208, -1, eyes); mouth(c, mouth);
        c.restore(); c.translate(-500, -280);
        symbols(c, side);
        if (!shine && v[CLOCK] > .01f) { LocalTime n = LocalTime.now(); text.setColor(lit(BROWS, v[CLOCK])); c.drawText(String.format("%02d:%02d", n.getHour(), n.getMinute()), 500, 538, text); }
        c.restore();
    }

    /** The shape of the approved example, with room to bend it. in: 1 when the inner side is on the right. */
    private void eye(Canvas c, int e, float cx, float cy, int in, int color) {
        float[] v = face.now; float w = v[e + W], o = face.lid, h = Math.max(8, v[e + H] * o), a = v[e + A] * o, bend = v[e + BEND], slant = v[e + SLANT] * o, soft = Math.max(0, v[e + SOFT]);
        float x = cx + v[e + DX], y = cy + v[e + DY], top = y - h / 2, low = y + h / 2, r = Math.max(0, Math.min(v[e + R], h * (.5f + Math.min(soft, 16) / 34)));   // a soft eye may be a dome
        float left = top + (in < 0 ? Math.max(slant, 0) : Math.max(-slant, 0)), right = top + (in > 0 ? Math.max(slant, 0) : Math.max(-slant, 0)), mid = (left + right) / 2 + bend, bow = w * (1 - .45f * Math.min(1, Math.abs(bend) / 18));
        path.rewind(); path.moveTo(x - w, low); path.lineTo(x - w, Math.min(left + r, low)); path.quadTo(x - bow, left + bend, x, mid); path.quadTo(x + bow, right + bend, x + w, Math.min(right + r, low)); path.lineTo(x + w, low);
        path.quadTo(x, low - 2 * a + 2 * bend, x - w, low); path.close();
        fill.setColor(lit(color, 1)); fill.setStrokeWidth(soft); fill.setStyle(soft > .3f ? Paint.Style.FILL_AND_STROKE : Paint.Style.FILL);
        c.save(); c.rotate(v[e + ROT], x, y); c.drawPath(path, fill); c.restore();
    }

    private void brow(Canvas c, int e, float cx, float cy, int in) {
        float[] v = face.now; float x = cx + v[e + DX], y = cy + v[e + BROW] + (1 - face.lid) * 8, s = in * v[e + BROW_SLANT] / 2;
        path.rewind(); path.moveTo(x - 45, y - 1 - s); path.quadTo(x, y - 13, x + 45, y + 1 + s);
        c.drawPath(path, pen(BROWS, 1, 18));
    }

    private void mouth(Canvas c, int color) {
        float[] v = face.now; float x = 500 + v[MOUTH_X], y = 420 + v[MOUTH_Y], w = v[MOUTH_W], d = 2 * v[MOUTH_D], open = Math.max(0, v[MOUTH_OPEN]), k = v[MOUTH_SKEW];
        path.rewind(); path.moveTo(x - w, y + k); path.quadTo(x, y + d + open, x + w, y - k);
        Paint p = pen(color, 1, 22);
        if (open > 1) { path.quadTo(x, y + d - open, x - w, y + k); path.close(); fill.setStyle(Paint.Style.FILL); fill.setColor(lit(color, 1)); c.drawPath(path, fill); }
        c.drawPath(path, p);
    }

    private void symbols(Canvas c, float side) {
        float[] v = face.now; float x = 500 + Math.min(side - 130, 400), y = 130, a = (float) face.age();
        if (v[CHECK] > .01f) {
            measure.setPath(check, false); part.rewind(); measure.getSegment(0, measure.getLength() * (face.state() == S.DONE ? up((a - .25f) / .4f) : 1), part, true);
            c.save(); c.translate(x, y); if (face.state() != S.DONE || a > .25f) c.drawPath(part, pen(LINE, v[CHECK], 18)); c.restore();
        }
        if (v[QUESTION] > .01f) {
            c.save(); c.translate(x, y); c.rotate(8 + 4 * (float) Math.sin(a * 2.4)); path.rewind(); path.moveTo(-26, -26); path.cubicTo(-26, -66, 34, -64, 30, -24); path.cubicTo(28, -4, 0, -2, 0, 22);
            c.drawPath(path, pen(LINE, v[QUESTION], 17)); c.drawPoint(0, 54, pen(LINE, v[QUESTION], 21)); c.restore();
        }
        if (v[BELL] > .01f) {
            float swing = 24 * (float) (Math.sin(a * 17) * Math.exp(-(a % 2.6) * 1.8));
            c.save(); c.translate(x, y); c.rotate(swing, 0, -40); fill.setStyle(Paint.Style.FILL_AND_STROKE); fill.setStrokeWidth(12); fill.setColor(lit(LINE, v[BELL])); c.drawPath(bell, fill);
            c.drawPoint(-swing * .3f, 48, pen(LINE, v[BELL], 19)); c.drawPoint(0, -44, pen(LINE, v[BELL], 14)); c.restore();
        }
        if (v[WIFI] > .01f) {
            c.save(); c.translate(x, y + 30); c.drawPoint(0, 0, pen(GREY_EYES, v[WIFI], 20));
            for (int i = 1; i < 3; i++) { float r = 37 * i; c.drawArc(-r, -r, r, r, 225, 90, false, pen(GREY_EYES, v[WIFI] * (.7f + .3f * (float) Math.sin(a * 2.4 - i * .8)), 13)); }
            c.drawLine(-52, -74, 52, 18, pen(Color.BLACK, v[WIFI], 30)); c.drawLine(-52, -74, 52, 18, pen(GREY_EYES, v[WIFI], 13)); c.restore();
        }
    }
}
