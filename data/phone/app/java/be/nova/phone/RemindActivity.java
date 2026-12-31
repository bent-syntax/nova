package be.nova.phone;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** A reminder over everything, also over the lock screen, until OK. Gone some other way: NovaService puts it back. */
public class RemindActivity extends Activity {
    static volatile boolean seen;
    private TextView text;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout l = Ui.column(this, Gravity.CENTER_HORIZONTAL); int side = Ui.dp(this, 24); l.setPadding(side, Ui.dp(this, 64), side, Ui.dp(this, 40));
        TextView name = Ui.text(this, "Nova", 24, Ui.PURPLE); name.setGravity(Gravity.CENTER); l.addView(name, Ui.wide(this, 0));
        text = Ui.text(this, "", 30, Ui.TEXT); text.setGravity(Gravity.CENTER); text.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        ScrollView s = new ScrollView(this); s.setFillViewport(true); s.addView(text); LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, 0, 1); p.topMargin = p.bottomMargin = Ui.dp(this, 24); l.addView(s, p);
        Button ok = Ui.button(this, "OK", Ui.PURPLE, Ui.BACK, () -> { Reminders.ok(this); finish(); }); ok.setTextSize(22);
        l.addView(ok, new LinearLayout.LayoutParams(-1, Ui.dp(this, 88))); setContentView(l);
    }

    @Override protected void onResume() {
        super.onResume(); seen = true;
        if (Reminders.any(this)) Ui.set(text, Reminders.text(this)); else finish();
    }

    @Override protected void onPause() { super.onPause(); seen = false; }

    @Override protected void onNewIntent(android.content.Intent i) { super.onNewIntent(i); Ui.set(text, Reminders.text(this)); }

    @SuppressWarnings("deprecation") @Override public void onBackPressed() { }   // only OK
}
