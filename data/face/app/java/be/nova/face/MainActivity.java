package be.nova.face;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import be.nova.face.Face.S;
import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.time.LocalTime;
import java.util.Collections;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The whole screen: the face, what is written under it, the buttons, the test menu, and the connection with the laptop. */
public final class MainActivity extends Activity implements Link.Owner, Senses.Owner {
    private static final int TEXT = 0xFFEEF8FB, SOFT = 0xFF8D9093, DARK = 0xFF202326;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Mood mood = new Mood();
    private SharedPreferences store;
    private Link link;
    private FaceView view; private Face face;
    private TextView caption, question, label; private LinearLayout ask; private FrameLayout menu;
    private Senses senses; private boolean askEyes, askEars, askFilm, open; private ImageView eye, ear;   // ask: what the laptop wants to use
    private Reel reel; private Panel panel;
    private S on; private String id = "", written = "";
    private double replay;

    private static double now() { return System.nanoTime() / 1e9; }
    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b); store = getSharedPreferences("face", MODE_PRIVATE); mood.expected = store.getBoolean("stays", false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams w = getWindow().getAttributes(); for (Display.Mode m : getDisplay().getSupportedModes()) if (Math.round(m.getRefreshRate()) == 60) w.preferredDisplayModeId = m.getModeId();   // 90 Hz only makes the phone warm
        w.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS; getWindow().setAttributes(w); getWindow().setDecorFitsSystemWindows(false);   // the face in the middle of the glass, not beside the camera hole
        FrameLayout all = new FrameLayout(this); all.setBackgroundColor(Color.BLACK);
        view = new FaceView(this); face = view.face; all.addView(view);
        view.setOnClickListener(v -> { if (on == S.SLEEPING && mood.testing() == null) { link.send("{\"tap\":true}"); return; } S[] s = S.values(); test(s[((mood.testing() == null ? -1 : mood.testing().ordinal()) + 1) % s.length]); });
        view.setOnLongClickListener(v -> { fade(menu, true); return true; });
        label = line(13, SOFT); label.setGravity(Gravity.START); FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START); corner.setMargins(dp(24), 0, 0, dp(20)); all.addView(label, corner);
        caption = line(22, TEXT); caption.setMaxLines(2); FrameLayout.LayoutParams low = new FrameLayout.LayoutParams(dp(620), -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL); low.bottomMargin = dp(20); all.addView(caption, low);
        caption.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ask = new LinearLayout(this); ask.setOrientation(LinearLayout.VERTICAL); ask.setGravity(Gravity.CENTER_HORIZONTAL); question = line(22, TEXT); question.setMaxLines(2); ask.addView(question, new LinearLayout.LayoutParams(dp(680), -2));
        LinearLayout two = new LinearLayout(this); two.addView(button("Ja", TEXT, Color.BLACK, () -> answer("yes")), size(190, 64)); two.addView(button("Nee", DARK, TEXT, () -> answer("no")), size(190, 64));
        LinearLayout.LayoutParams row = new LinearLayout.LayoutParams(-2, -2); row.topMargin = dp(10); ask.addView(two, row);
        FrameLayout.LayoutParams bottom = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL); bottom.bottomMargin = dp(16); all.addView(ask, bottom);
        eye = sense(R.drawable.camera, "Camera", "eyes"); ear = sense(R.drawable.mic, "Microfoon", "ears"); LinearLayout top = new LinearLayout(this); top.addView(eye, new LinearLayout.LayoutParams(dp(48), dp(48))); top.addView(ear, new LinearLayout.LayoutParams(dp(48), dp(48)));
        FrameLayout.LayoutParams right = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END); right.setMargins(0, dp(10), dp(24), 0); all.addView(top, right);
        reel = new Reel(this, json -> link.send("{\"seen\":" + json + "}")); FrameLayout.LayoutParams hand = new FrameLayout.LayoutParams(dp(196), dp(344), Gravity.CENTER_VERTICAL | Gravity.END); hand.setMargins(0, dp(6), dp(84), 0); all.addView(reel, hand); all.setClipChildren(false);
        panel = new Panel(this, this::tapped); all.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        menu = menu(); all.addView(menu);
        for (View v : new View[]{label, caption, ask, panel, menu}) { v.setAlpha(0); v.setVisibility(View.GONE); }
        setContentView(all);
        senses = new Senses(this, getDisplay(), this);
        if (!senses.may(Manifest.permission.CAMERA) || !senses.may(Manifest.permission.RECORD_AUDIO)) requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, 1);
        link = new Link(this);
        try { link.start(Link.PORT); } catch (IOException e) { Log.w("face", "not listening", e); }
    }
    @Override protected void onStart() { super.onStart(); open = true; tick(); }
    @Override protected void onStop() { open = false; senses.want(false, false, false); ui.removeCallbacksAndMessages(null); super.onStop(); }
    @Override protected void onDestroy() { reel.close(); panel.destroy(); senses.close(); link.stop(); super.onDestroy(); }
    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has); WindowInsetsController c = getWindow().getInsetsController();
        if (has && c != null) { c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); c.hide(WindowInsets.Type.systemBars()); }
    }

    // ---------- what is on the screen ----------
    private void tick() {
        ui.removeCallbacksAndMessages(null);
        Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b != null) { mood.battery = b.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / Math.max(1, b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)); mood.charging = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0; }
        mood.hour = LocalTime.now().getHour(); refresh(); use();
        ui.postDelayed(this::tick, 250);
    }
    private void refresh() {
        S s = mood.shown(now()); boolean again = s == mood.testing() && s.seconds > 0 && now() > replay;   // in a test a short state starts over
        if (s != on || again) {
            replay = now() + s.seconds + 1; on = s; face.show(s);
            WindowManager.LayoutParams w = getWindow().getAttributes(); w.screenBrightness = s == S.SLEEPING ? .01f : -1; getWindow().setAttributes(w);
        }
        boolean hand = open && reel.loaded() && signing == null && (s == S.SCROLLING || s == S.TALKING && reel.held()); if (hand != reel.held()) reel.hold(hand); face.side = hand;   // when Nova is needed she puts the phone away
        boolean asking = s == S.ASKING; String text = mood.text(s); if (asking) question.setText(text); else if (!text.isEmpty() && !text.equals(written)) caption.setText(written = text);
        face.caption = !asking && !text.isEmpty(); fade(caption, face.caption); fade(ask, asking);
        S t = mood.testing(); if (t != null) label.setText("Test " + (t.ordinal() + 1) + "/" + S.values().length + "\n" + t.label + "\n\nTik: volgende\nLang drukken: menu"); fade(label, t != null);
    }
    private void fade(View v, boolean in) {
        if (in == (v.getTag() != null)) return;
        v.setTag(in ? "on" : null); v.animate().cancel();
        if (in) { v.setVisibility(View.VISIBLE); v.animate().alpha(1).setDuration(250).withEndAction(null); }
        else v.animate().alpha(0).setDuration(180).withEndAction(() -> v.setVisibility(View.GONE));
    }
    private void test(S s) {
        String text = s == S.BUSY ? "Spotify openen" : s == S.ERROR ? "Ik kan de printer niet bereiken" : s == S.NOTIFY ? "Je print is klaar" : s == S.BATTERY ? "Batterij 12%" : s == S.ASKING ? "Mag ik Blender installeren?" : "";
        on = null; mood.test(s, text, now()); refresh();
    }
    private void answer(String a) {
        if (on != S.ASKING) return;   // a second tap while the buttons fade away
        if (mood.testing() != null) { test(a.equals("yes") ? S.DONE : S.IDLE); return; }
        boolean heard = false;
        try { heard = link.send(new JSONObject().put("answer", a).put("id", id).toString()); } catch (JSONException e) { Log.w("face", e); }
        mood.show(heard ? S.IDLE : S.ERROR, heard ? "" : "De laptop is niet bereikbaar", 0, null, now()); refresh();
    }

    // ---------- camera and microphone ----------
    private boolean allowed(String which) { return store.getBoolean(which, true); }
    /** Only while the app is in view, a laptop is there and asks for it, and the user did not switch it off here. */
    private void use() {
        senses.want(open && mood.linked && askEyes && allowed("eyes"), open && mood.linked && askEars && allowed("ears"), open && askFilm && allowed("eyes"));
        lamp(eye, senses.sees, allowed("eyes") && senses.may(Manifest.permission.CAMERA)); ear.setVisibility(askEars || senses.hears || !mood.linked ? View.VISIBLE : View.GONE);   // the laptop listens itself: no icon for a microphone that is not used
        lamp(ear, senses.hears, allowed("ears") && senses.may(Manifest.permission.RECORD_AUDIO));
    }
    private void lamp(ImageView v, boolean active, boolean may) {
        boolean dark = on == S.SLEEPING, film = v == eye && askFilm; v.setImageTintList(ColorStateList.valueOf(!active ? SOFT : film ? 0xFFEF4444 : 0xFF4ADE80)); v.setAlpha(active ? dark ? .5f : 1 : dark ? 0 : .55f);   // red: an app on the laptop films with it
        v.setForeground(may ? null : getDrawable(R.drawable.off)); v.setContentDescription(v.getTag() + (active ? film ? " filmt voor de laptop" : " is aan" : may ? " is klaar" : " is uit"));
    }
    private ImageView sense(int icon, String name, String which) {
        ImageView v = new ImageView(this); v.setImageResource(icon); v.setTag(name); int p = dp(11); v.setPadding(p, p, p, p); v.setForegroundGravity(Gravity.FILL);
        v.setOnClickListener(x -> {
            String need = which.equals("eyes") ? Manifest.permission.CAMERA : Manifest.permission.RECORD_AUDIO; if (!senses.may(need)) { requestPermissions(new String[]{need}, 1); return; }
            boolean now = !allowed(which); store.edit().putBoolean(which, now).apply(); mood.show(S.NOTIFY, name + (now ? " aan" : " uit"), 2, null, now()); refresh(); use(); report();
        }); return v;
    }
    @Override public boolean data(byte[] frame, int most) { return link.send(frame, most); }
    @Override public void changed() { report(); ui.post(this::use); }
    private void report() { link.send("{\"senses\":{\"camera\":" + senses.sees + ",\"mic\":" + senses.hears + "}}"); }

    // ---------- the panel of a call ----------
    private void tapped(String json) { runOnUiThread(() -> { if (json.contains("\"close\"")) fade(panel, false); link.send("{\"panel\":" + json + "}"); }); }

    // ---------- the laptop ----------
    @Override public void sound(byte[] pcm) { senses.play(pcm); }
    @Override public String token() { return store.getString("token", ""); }
    @Override public void paired(String t) { store.edit().putString("token", t).commit(); ui.post(() -> { if (code != null) code.dismiss(); mood.show(S.DONE, "Gekoppeld", 0, null, now()); refresh(); }); }
    @Override public void stays(boolean here) { runOnUiThread(() -> { mood.linked = here; if (here) report(); else { askEyes = askEars = false; senses.hush(); face.lost(); fade(panel, false); if (signing == null) reel.close(); } use(); if (here && !mood.expected) { mood.expected = true; store.edit().putBoolean("stays", true).apply(); } }); }
    @Override public void films(boolean on) { runOnUiThread(() -> { askFilm = on; use(); }); }
    @Override public void message(String json) {
        try {
            JSONObject m = new JSONObject(json); S s = S.of(m.optString("state")), then = S.of(m.optString("then")); double level = m.optDouble("level", -1), bpm = m.optDouble("bpm", 0), seconds = m.optDouble("seconds", 0), laugh = m.optDouble("laugh", 0);
            if (m.has("voice")) senses.voice(m.optInt("voice")); if (m.optBoolean("hush")) senses.hush();   // on this thread: in order with the sound
            JSONObject use = m.optJSONObject("senses"), page = m.optJSONObject("page"), board = m.optJSONObject("panel"); JSONArray look = m.optJSONArray("look"); boolean gone = m.has("look") && look == null;
            String say = m.optString("text"), about = m.optString("id");
            runOnUiThread(() -> {
                if (level >= 0) face.level((float) level);
                if (use != null) { askEyes = use.optBoolean("camera"); askEars = use.optBoolean("mic"); use(); report(); }
                if (gone) face.lost(); else if (look != null && look.length() >= 3) face.look((float) look.optDouble(0, 0), (float) look.optDouble(1, 0), (float) look.optDouble(2, 0), (float) look.optDouble(3, 0));
                if (page != null && signing == null) { reel.open(page.optString("url"), page.optString("js")); refresh(); }
                if (board != null && board.has("html")) { panel.page(board.optString("html")); fade(panel, true); } else if (board != null) panel.run(board.optString("js")); else if (m.has("panel")) fade(panel, false);
                if (m.optBoolean("swipe")) { reel.swipe(); face.swipe(); }
                if (laugh > 0) face.laugh(Math.min(laugh, 10));
                if (bpm >= 40 && bpm <= 220) face.bpm = (float) bpm;
                if (s != null) { face.gaming = "gaming".equals(m.optString("mode")); id = about; mood.show(s, say.length() > 200 ? say.substring(0, 200) : say, Math.min(seconds, 3600), then, now()); if (s == on && s.seconds > 0) on = null; refresh(); }
            });
        } catch (JSONException e) { Log.w("face", "not JSON"); }
    }

    // ---------- the menu ----------
    private FrameLayout signing;
    /** Nova's own TikTok account: the user signs in on this phone, on TikTok's own page. */
    private void signIn() {
        FrameLayout top = signing = new FrameLayout(this); top.setBackgroundColor(Color.BLACK); refresh(); View web = reel.signIn(); FrameLayout.LayoutParams wide = new FrameLayout.LayoutParams(-1, -1); wide.setMargins(dp(40), 0, dp(150), 0); top.addView(web, wide);
        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(dp(120), dp(56), Gravity.END | Gravity.CENTER_VERTICAL); at.rightMargin = dp(16);
        top.addView(button("Klaar", TEXT, Color.BLACK, () -> { android.webkit.CookieManager.getInstance().flush(); reel.close(); ((FrameLayout) top.getParent()).removeView(top); signing = null; link.send("{\"menu\":\"tiktok\"}"); refresh(); }), at);
        ((FrameLayout) view.getParent()).addView(top);
    }
    private AlertDialog code;
    private void pair() {
        String at = "";
        try { for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) for (InetAddress a : Collections.list(n.getInetAddresses())) if (!a.isLoopbackAddress() && Link.allowed(a)) at = a.getHostAddress(); }
        catch (IOException e) { Log.w("face", e); }
        code = new AlertDialog.Builder(this).setTitle("Koppel met de laptop").setNegativeButton("Annuleren", null)
            .setMessage((at.isEmpty() ? "Tailscale staat uit op deze telefoon. Zet het aan en open dit opnieuw, of gebruik de USB-kabel. Typ dan op de laptop, in de map nova:\n\nadb forward tcp:18771 tcp:18771\n.\\nova.exe face pair 127.0.0.1 "
                : "Typ op de laptop, in de map nova:\n\n.\\nova.exe face pair " + at + " ") + link.pair() + "\n\nDe code werkt vijf minuten.")
            .setOnDismissListener(d -> { link.unpair(); code = null; }).show();
    }
    private FrameLayout menu() {
        FrameLayout back = new FrameLayout(this); back.setBackgroundColor(0xE6000000); back.setOnClickListener(v -> fade(back, false));
        GridLayout g = new GridLayout(this); g.setColumnCount(5);
        for (S s : S.values()) g.addView(button(s.label, DARK, TEXT, () -> { fade(back, false); test(s); }), cell());
        g.addView(button("Leer mij kennen", TEXT, Color.BLACK, () -> { fade(back, false); link.send("{\"menu\":\"learn\"}"); }), cell());
        g.addView(button("Herkenning testen", TEXT, Color.BLACK, () -> { fade(back, false); link.send("{\"menu\":\"test\"}"); }), cell());
        g.addView(button("Koppel laptop", TEXT, Color.BLACK, () -> { fade(back, false); pair(); }), cell());
        g.addView(button("TikTok aanmelden", TEXT, Color.BLACK, () -> { fade(back, false); signIn(); }), cell());
        g.addView(button("Soundboard", TEXT, Color.BLACK, () -> { fade(back, false); link.send("{\"menu\":\"panel\"}"); }), cell());
        g.addView(button("Test stoppen", TEXT, Color.BLACK, () -> { fade(back, false); mood.show(S.IDLE, "", 0, null, now()); refresh(); }), cell());
        back.addView(g, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)); return back;
    }
    private GridLayout.LayoutParams cell() { GridLayout.LayoutParams p = new GridLayout.LayoutParams(); p.width = dp(148); p.height = dp(56); p.setGravity(Gravity.TOP); p.setMargins(dp(5), dp(5), dp(5), dp(5)); return p; }
    private LinearLayout.LayoutParams size(int w, int h) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(w), dp(h)); p.setMargins(dp(10), 0, dp(10), 0); return p; }
    private TextView line(float size, int color) { TextView t = new TextView(this); t.setTextSize(size); t.setTextColor(color); t.setGravity(Gravity.CENTER); return t; }
    private Button button(String s, int back, int color, Runnable r) {
        Button b = new Button(this); b.setText(s); b.setAllCaps(false); b.setTextSize(15); b.setTextColor(color); b.setStateListAnimator(null); b.setPadding(dp(8), 0, dp(8), 0); b.setMaxLines(2);
        GradientDrawable g = new GradientDrawable(); g.setColor(back); g.setCornerRadius(dp(32)); b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40808080), g, null)); b.setOnClickListener(v -> r.run()); return b;
    }
}
