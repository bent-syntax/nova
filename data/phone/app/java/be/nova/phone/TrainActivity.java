package be.nova.phone;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Teaches Nova his voice as this microphone hears it: he reads sentences aloud, the PC decides whether each one is good enough and keeps the result (speaker_course in speaker.ratel). */
public class TrainActivity extends Activity {
    private static final int FAR = 11;                     // from this sentence on with the phone further away, as he also uses it
    private TextView step, line, state;
    private Button go;
    private volatile Thread work;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout l = Ui.column(this, Gravity.CENTER_HORIZONTAL); int side = Ui.dp(this, 24); l.setPadding(side, Ui.dp(this, 32), side, Ui.dp(this, 32));
        step = Ui.text(this, "Je stem leren", 18, Ui.PURPLE); step.setGravity(Gravity.CENTER); l.addView(step, Ui.wide(this, 0));
        line = Ui.text(this, "Je leest 16 zinnen voor. Ga op een stille plek zitten, in de buurt van je computer: daar geef je eerst je pincode in.", 24, Ui.TEXT); line.setGravity(Gravity.CENTER); line.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        l.addView(line, new LinearLayout.LayoutParams(-1, 0, 1));
        state = Ui.text(this, "", 18, Ui.SOFT); state.setGravity(Gravity.CENTER); state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE); l.addView(state, Ui.wide(this, 16));
        go = Ui.button(this, "Begin", Ui.PURPLE, Ui.BACK, () -> { if (work == null) begin(); else finish(); }); l.addView(go, Ui.wide(this, 24)); setContentView(l);
    }

    @Override protected void onResume() { super.onResume(); NovaService.front(true); }

    /** Leaving stops it: nothing was kept yet. */
    @Override protected void onPause() { super.onPause(); NovaService.front(false); Thread t = work; if (t != null) { end(t, "Gestopt. Er is niets bewaard."); t.interrupt(); } }

    private void begin() {
        go.setText("Stop"); Thread t = work = new Thread(this::run, "training"); NovaService.training = true; t.start();
    }

    private void show(String s, String l, String what, int color) { Thread t = Thread.currentThread(); runOnUiThread(() -> { if (work != t) return; Ui.set(step, s); Ui.set(line, l); Ui.set(state, what); state.setTextColor(color); }); }

    private void end(Thread t, String said) { runOnUiThread(() -> { if (work != t) return; work = null; NovaService.training = false; Ui.set(step, "Je stem leren"); Ui.set(line, said); Ui.set(state, ""); go.setText("Opnieuw"); }); }

    private JSONObject ask(int i, byte[] pcm) throws Exception { return Net.post(this, Net.prefs(this).getString("address", Net.DEFAULT), "/train?i=" + i, pcm, i < 0 ? 150000 : 60000); }

    private void run() {
        Thread me = Thread.currentThread(); String said;
        try {
            show("Je stem leren", "Geef je pincode in op je computer.", "Ik wacht…", Ui.SOFT);
            JSONObject r = ask(-1, new byte[0]); JSONArray lines = r.optJSONArray("lines");
            if (lines == null) { end(me, r.optString("error")); return; }
            String hint = "Lees deze zin luidop voor";
            int color = Ui.PURPLE;
            try (Mic mic = new Mic(this)) {
                for (int i = 0; ; ) {
                    if (me.isInterrupted()) return;
                    if (i == FAR && color == Ui.PURPLE) hint = "Leg je telefoon nu op tafel, een meter van je, en lees voor";
                    String title = "Zin " + (i + 1) + " van " + lines.length(), text = lines.getString(i);
                    show(title, text, hint, color);
                    byte[] pcm = sentence(mic);
                    if (pcm == null) { hint = "Ik hoorde niets. Lees de zin luidop voor"; color = Ui.AMBER; continue; }
                    show(title, text, "Even controleren…", Ui.SOFT);
                    r = ask(i, pcm);
                    if (r.has("next")) { i = r.getInt("next"); hint = "Goed. Lees nu deze zin voor"; color = Ui.PURPLE; }
                    else if (r.has("again")) { hint = r.getString("again") + " Lees de zin nog eens voor"; color = Ui.AMBER; }
                    else { said = r.optString("done", r.optString("error")); break; }
                }
            }
        } catch (Net.NoVpn e) { said = "Zet Tailscale aan en probeer opnieuw."; }
        catch (Net.Status e) { said = e.code == 404 ? "Je computer heeft een oudere versie van Nova." : "Koppel de app opnieuw."; }
        catch (Exception e) { Log.w(NovaService.TAG, "training: " + e); said = "Dat is niet gelukt. Is je computer aan? Er is niets bewaard."; }
        end(me, said);
    }

    /** One sentence, with half a second before it; null when nothing was said. */
    private static byte[] sentence(Mic mic) throws Exception {
        Endpoint ear = new Endpoint(); List<short[]> rec = new ArrayList<>(); short[] f;
        for (int i = 0; i < 6; i++) mic.read(new short[Wake.STEP]);     // what was recorded while the last one was checked
        for (int i = 0; i < 6; i++) { mic.read(f = new short[Wake.STEP]); ear.learn(f); }
        ear.start(12000, rec, 0);
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            mic.read(f = new short[Wake.STEP]); rec.add(f); int r = ear.step(f);
            if (!ear.started && rec.size() > 6) rec.remove(0);
            if (r == Endpoint.NOTHING) return null;
            if (r == Endpoint.DONE) return Brain.bytes(rec);
        }
    }
}
