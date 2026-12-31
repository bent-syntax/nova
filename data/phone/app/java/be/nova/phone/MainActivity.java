package be.nova.phone;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** The main screen: what Nova is doing, the last answer, and what still has to be allowed. */
public class MainActivity extends Activity {
    private final Handler clock = new Handler(Looper.getMainLooper());
    private TextView state, line, heard, answer, problem;
    private View dot, card, hint;
    private GradientDrawable orb;
    private String drawn = "";
    private Switch on;
    private Button call, video, pair, mic, notes, battery, full, over, hands, learn;
    private TextView handsHint;

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        LinearLayout l = Ui.column(this, Gravity.CENTER_HORIZONTAL);
        int side = Ui.dp(this, 24); l.setPadding(side, Ui.dp(this, 20), side, Ui.dp(this, 28));

        LinearLayout top = new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = Ui.text(this, "Nova", 20, Ui.TEXT); name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        top.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        dot = new View(this); top.addView(dot, Ui.dp(this, 8), Ui.dp(this, 8));
        line = Ui.text(this, "", 14, Ui.SOFT); line.setPadding(Ui.dp(this, 8), 0, 0, 0); top.addView(line);
        l.addView(top, Ui.wide(this, 0));

        orb = new GradientDrawable(); orb.setShape(GradientDrawable.OVAL);
        View o = new View(this); o.setBackground(orb); l.addView(o, Ui.at(this, Ui.dp(this, 132), Ui.dp(this, 132), 52));
        state = Ui.text(this, "", 32, Ui.TEXT); state.setGravity(Gravity.CENTER); state.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        state.setPadding(0, 0, 0, Ui.dp(this, 16)); state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE); l.addView(state, Ui.wide(this, 32));
        problem = Ui.text(this, "", 16, Ui.AMBER); problem.setGravity(Gravity.CENTER); l.addView(problem, Ui.wide(this, 0));

        LinearLayout c = Ui.column(this, Gravity.START); c.setBackground(Ui.round(this, Ui.CARD, 20)); int in = Ui.dp(this, 18); c.setPadding(in, in, in, in); card = c;
        heard = Ui.text(this, "", 15, Ui.SOFT); heard.setPadding(0, 0, 0, Ui.dp(this, 8)); c.addView(heard);
        answer = Ui.text(this, "", 17, Ui.TEXT); answer.setTextIsSelectable(true); c.addView(answer);
        l.addView(c, Ui.wide(this, 16));

        mic = ask("Microfoon toestaan", this::askMic); notes = ask("Meldingen toestaan", () -> askPermission(Manifest.permission.POST_NOTIFICATIONS, 2));
        battery = ask("Altijd laten luisteren (batterij)", () -> settings(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS));
        full = ask("Oproepen op volledig scherm", () -> settings(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT));
        over = ask("Nova boven andere apps laten zien", () -> settings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
        hands = ask("Nova mag mijn telefoon bedienen", () -> { if (Hands.may(this)) Hands.enable(this); else startActivity(Hands.settings(this)); });
        for (Button x : new Button[]{mic, notes, battery, full, over, hands}) l.addView(x, Ui.wide(this, 12));
        handsHint = Ui.text(this, "Kies daar Nova en zet het aan. Is het grijs? Open de app-info van Nova, tik op ⋮ en dan op Beperkte instellingen toestaan.", 14, Ui.SOFT); l.addView(handsHint, Ui.wide(this, 4));

        call = Ui.button(this, "Bel Nova", Ui.PURPLE, Ui.BACK, () -> dial(false)); l.addView(call, Ui.wide(this, 28));
        video = ask("Videobellen met Nova", () -> dial(true)); l.addView(video, Ui.wide(this, 12));
        on = new Switch(this); on.setText("Luisteren"); on.setTextSize(17); on.setTextColor(Ui.TEXT); on.setMinHeight(Ui.dp(this, 56));
        on.setOnClickListener(v -> { if (on.isChecked()) go(); else NovaService.stop(this); });
        l.addView(on, Ui.wide(this, 12));
        hint = Ui.text(this, "Uit: Nova luistert niet en kan je niet bellen.", 14, Ui.SOFT); l.addView(hint, Ui.wide(this, 0));
        learn = ask("Leer mijn stem met deze microfoon", () -> { if (go()) startActivity(new Intent(this, TrainActivity.class)); }); l.addView(learn, Ui.wide(this, 16));
        pair = Ui.button(this, "Koppelen", 0, Ui.PURPLE, () -> startActivity(new Intent(this, PairActivity.class))); l.addView(pair, Ui.wide(this, 16));

        ScrollView s = new ScrollView(this); s.setFillViewport(true); s.addView(l); setContentView(s);
    }

    private Button ask(String s, Runnable r) { return Ui.button(this, s, 0xFF2D2140, Ui.PURPLE, r); }

    @Override protected void onResume() {
        super.onResume(); NovaService.front(true);
        if (paired() && Net.prefs(this).getBoolean("on", true) && may(Manifest.permission.RECORD_AUDIO)) NovaService.start(this);
        tick();
    }

    @Override protected void onPause() { super.onPause(); NovaService.front(false); clock.removeCallbacksAndMessages(null); }

    @Override public void onRequestPermissionsResult(int id, String[] p, int[] r) {
        if (r.length > 0 && r[0] != PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(p[0])) settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS); // Android does not ask again
    }

    private boolean paired() { return !Net.prefs(this).getString("token", "").isEmpty(); }

    private boolean may(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    private void askPermission(String p, int id) { requestPermissions(new String[]{p}, id); }

    private void askMic() { askPermission(Manifest.permission.RECORD_AUDIO, 1); }

    private void settings(String action) { startActivity(new Intent(action, Uri.parse("package:" + getPackageName()))); }

    /** Switches on; false when something is missing. */
    private boolean go() {
        if (!paired()) { startActivity(new Intent(this, PairActivity.class)); return false; }
        if (!may(Manifest.permission.RECORD_AUDIO)) { askMic(); return false; }
        NovaService.start(this); return true;
    }

    private void dial(boolean camera) {
        NovaService j = NovaService.me;
        if (j != null && !j.brain.inCall() && (j.brain.state() == Brain.S.THINK || j.brain.state() == Brain.S.PLAY)) { j.brain.stop(); return; }
        if (go()) startActivity(new Intent(this, CallActivity.class).putExtra("dial", true).putExtra("camera", camera));
    }

    private void tick() {
        NovaService j = NovaService.me; Brain.S s = j == null ? Brain.S.IDLE : j.brain.state();
        boolean paired = paired(), calling = j != null && j.brain.inCall();
        Ui.set(state, !paired ? "Nog niet gekoppeld" : Ui.state(j));
        String l = !paired || j == null ? "" : NovaService.line.isEmpty() ? "Verbonden" : NovaService.line;
        Ui.set(line, l); line.setTextColor(l.equals("Verbonden") || l.isEmpty() ? Ui.SOFT : Ui.AMBER);
        String look = l + s + (j == null);
        if (!look.equals(drawn)) {                         // else the screen is drawn again four times a second for nothing
            drawn = look;
            dot.setBackground(Ui.round(this, l.isEmpty() ? 0 : l.equals("Verbonden") ? Ui.GREEN : Ui.AMBER, 4));
            orb.setColor(s != Brain.S.IDLE ? Ui.PURPLE : 0x1FC084FC); orb.setStroke(Ui.dp(this, 3), j == null ? 0xFF4A4158 : Ui.PURPLE);
        }
        Ui.set(problem, NovaService.problem); Ui.show(problem, !NovaService.problem.isEmpty());
        Ui.set(heard, "Jij: " + NovaService.heard); Ui.show(heard, !NovaService.heard.isEmpty());
        Ui.set(answer, NovaService.answer); Ui.show(card, !NovaService.answer.isEmpty());
        Ui.show(mic, !may(Manifest.permission.RECORD_AUDIO));
        Ui.show(notes, Build.VERSION.SDK_INT >= 33 && !may(Manifest.permission.POST_NOTIFICATIONS));
        Ui.show(battery, !getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()));
        Ui.show(full, Build.VERSION.SDK_INT >= 34 && !getSystemService(NotificationManager.class).canUseFullScreenIntent());
        Ui.show(over, !Settings.canDrawOverlays(this)); Ui.show(hands, Hands.me == null); Ui.show(handsHint, Hands.me == null && !Hands.may(this));
        Ui.show(video, paired && !calling && (s == Brain.S.IDLE || s == Brain.S.LISTEN));
        Ui.set(call, !paired ? "Koppel met je computer" : s == Brain.S.RING ? "Opnemen" : calling ? "Terug naar het gesprek" : s == Brain.S.THINK || s == Brain.S.PLAY ? "Stop" : "Bel Nova");
        on.setChecked(j != null); Ui.show(on, paired); Ui.show(hint, paired); Ui.show(pair, paired); Ui.show(learn, paired && !calling); Ui.set(pair, "Opnieuw koppelen");
        clock.postDelayed(this::tick, 250);
    }
}
