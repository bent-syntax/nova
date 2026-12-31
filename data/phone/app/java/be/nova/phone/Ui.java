package be.nova.phone;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The few building blocks of the screens. */
final class Ui {
    static final int BACK = 0xFF0E0B14, CARD = 0xFF1A1523, PURPLE = 0xFFC084FC, TEXT = 0xFFF3EEFA, SOFT = 0xFFA79DB8, RED = 0xFFE5484D, GREEN = 0xFF2F9E62, AMBER = 0xFFF5B454;

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static LinearLayout column(Context c, int gravity) {
        LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.VERTICAL); l.setGravity(gravity); return l;
    }

    static TextView text(Context c, String s, float size, int color) {
        TextView t = new TextView(c); t.setText(s); t.setTextSize(size); t.setTextColor(color); t.setLineSpacing(0, 1.15f); return t;
    }

    static GradientDrawable round(Context c, int color, float radius) {
        GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(c, radius)); return g;
    }

    static Button button(Context c, String s, int back, int color, Runnable r) {
        Button b = new Button(c); b.setText(s); b.setAllCaps(false); b.setTextSize(17); b.setTextColor(color); b.setStateListAnimator(null);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); b.setMinHeight(dp(c, 56)); b.setPadding(dp(c, 20), 0, dp(c, 20), 0);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), round(c, back, 28), null));
        b.setOnClickListener(v -> r.run()); return b;
    }

    static LinearLayout.LayoutParams at(Context c, int width, int height, float top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, height); p.topMargin = dp(c, top); return p;
    }

    static LinearLayout.LayoutParams wide(Context c, float top) { return at(c, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, top); }

    /** Changes the text only when needed: a screen reader reads every change. */
    static void set(TextView t, String s) { if (!s.contentEquals(t.getText())) t.setText(s); }

    static void show(View v, boolean on) { v.setVisibility(on ? View.VISIBLE : View.GONE); }

    static String state(NovaService j) {
        if (j == null) return "Nova staat uit";
        if (j.busy) return "Je bent aan het bellen";
        switch (j.brain.state()) {
            case LISTEN: return "Ik luister…";
            case THINK: return "Even denken…";
            case PLAY: return "Nova praat";
            case RING: return "Nova belt";
            default: return j.deaf ? "Ik hoor niets" : "Zeg “Hey Nova”";
        }
    }
}
