package be.nova.phone;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Address and six-digit code, once. */
public class PairActivity extends Activity {
    private EditText address, code;
    private TextView info;
    private Button ok;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout l = Ui.column(this, Gravity.START); int side = Ui.dp(this, 24); l.setPadding(side, Ui.dp(this, 28), side, side);
        TextView t = Ui.text(this, "Koppelen", 32, Ui.TEXT); t.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL)); l.addView(t);
        l.addView(Ui.text(this, "Zeg tegen je computer: “Hey Nova, koppel de app”. Tik dan de code van zes cijfers in.", 16, Ui.SOFT), Ui.wide(this, 12));
        code = field(l, "Code", "", InputType.TYPE_CLASS_NUMBER); code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)}); code.setLetterSpacing(.3f); code.setTextSize(26);
        address = field(l, "Adres van de computer", Net.prefs(this).getString("address", Net.DEFAULT), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        info = Ui.text(this, "", 16, Ui.AMBER); info.setMinHeight(Ui.dp(this, 24)); info.setAccessibilityLiveRegion(1); l.addView(info, Ui.wide(this, 16));
        ok = Ui.button(this, "Koppel", Ui.PURPLE, Ui.BACK, this::pair); l.addView(ok, Ui.wide(this, 16));
        ScrollView s = new ScrollView(this); s.addView(l); setContentView(s);
        code.requestFocus();
    }

    private EditText field(LinearLayout l, String label, String value, int type) {
        TextView t = Ui.text(this, label, 14, Ui.SOFT); l.addView(t, Ui.wide(this, 24));
        EditText e = new EditText(this); e.setId(l.getChildCount()); e.setInputType(type); e.setText(value); e.setTextColor(Ui.TEXT); e.setTextSize(18); e.setSingleLine();
        e.setBackground(Ui.round(this, Ui.CARD, 14)); int p = Ui.dp(this, 16); e.setPadding(p, p, p, p); t.setLabelFor(e.getId()); l.addView(e, Ui.wide(this, 6)); return e;
    }

    private void pair() {
        String a = Net.address(address.getText().toString()), c = code.getText().toString();
        if (a == null) { info.setText("Dit adres kan niet. Het moet een Tailscale-adres zijn, zoals " + Net.DEFAULT + "."); return; }
        if (!c.matches("\\d{6}")) { info.setText("De code heeft zes cijfers."); return; }
        ok.setEnabled(false); info.setText("Even geduld…");
        new Thread(() -> {
            String problem = null;
            try {
                String token = Net.post(getApplicationContext(), a, "/pair", ("{\"code\":\"" + c + "\"}").getBytes(StandardCharsets.US_ASCII), 10000).optString("token");
                if (!token.matches("[\\x21-\\x7e]{16,200}")) throw new IOException("no token");
                Net.prefs(this).edit().putString("address", a).putString("token", token).commit();
                if (NovaService.me != null) NovaService.me.paired();
            } catch (Net.NoVpn e) { problem = "Zet Tailscale aan en probeer het opnieuw.";
            } catch (Net.Status e) { problem = e.code == 403 ? "De code klopt niet of is te oud. Vraag Nova een nieuwe." : "De computer antwoordt vreemd (" + e.code + "). Draait Nova?";
            } catch (IOException e) { problem = "Ik kan de computer niet bereiken. Staat hij aan?"; }
            String p = problem;
            runOnUiThread(() -> { if (p == null) finish(); else { info.setText(p); ok.setEnabled(true); } });
        }).start();
    }
}
