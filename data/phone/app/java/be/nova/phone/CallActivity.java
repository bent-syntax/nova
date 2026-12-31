package be.nova.phone;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import be.nova.face.CallFace;

/** Incoming call and conversation, also over the lock screen: Nova's face, and the camera when he switches it on. */
public class CallActivity extends Activity {
    private final Handler clock = new Handler(Looper.getMainLooper());
    private TextView state, answer;
    private Button no, yes, film, flip;
    private View face, gap, tools;
    private FrameLayout own;
    private Eye eye;                                       // null = camera off
    private boolean wants;                                 // camera on as soon as the call is there
    private long until;                                    // the service can need a moment to start

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setVolumeControlStream(AudioManager.STREAM_MUSIC); getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.BLACK); getWindow().setNavigationBarColor(Color.BLACK);
        LinearLayout l = Ui.column(this, Gravity.CENTER_HORIZONTAL); l.setBackgroundColor(Color.BLACK); int side = Ui.dp(this, 24); l.setPadding(side, Ui.dp(this, 24), side, Ui.dp(this, 32));
        state = Ui.text(this, "", 18, Ui.PURPLE); state.setGravity(Gravity.CENTER); state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE); l.addView(state, Ui.wide(this, 0));
        l.addView(face = CallFace.make(this), new LinearLayout.LayoutParams(-1, 0, 2));
        answer = Ui.text(this, "", 18, Ui.TEXT); answer.setGravity(Gravity.CENTER); answer.setMaxLines(6); l.addView(answer, Ui.wide(this, 8));
        own = new FrameLayout(this); LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, 0, 3); p.topMargin = Ui.dp(this, 12); l.addView(own, p);

        LinearLayout row = new LinearLayout(this); tools = row;
        film = Ui.button(this, "Camera aan", Ui.CARD, Ui.TEXT, () -> { if (eye == null) camera(); else dark(); });
        flip = Ui.button(this, "Draai camera", Ui.CARD, Ui.TEXT, () -> { if (eye != null) { eye.flip(); Net.prefs(this).edit().putBoolean("front", !front()).apply(); } });
        pair(row, film, flip); l.addView(row, Ui.wide(this, 16));
        row = new LinearLayout(this);
        no = Ui.button(this, "Weigeren", Ui.RED, 0xFFFFFFFF, () -> { if (NovaService.me != null) NovaService.me.brain.stop(); });
        yes = Ui.button(this, "Opnemen", Ui.GREEN, 0xFFFFFFFF, () -> { if (NovaService.me != null) NovaService.me.brain.answer(); });
        gap = pair(row, no, yes); l.addView(row, Ui.wide(this, 12)); setContentView(l);
        if (b == null) take(getIntent());
    }

    /** Two buttons beside each other; gives the space between them. */
    private View pair(LinearLayout row, View a, View b) {
        View space = new View(this);
        row.addView(a, new LinearLayout.LayoutParams(0, Ui.dp(this, 60), 1)); row.addView(space, Ui.dp(this, 12), 1); row.addView(b, new LinearLayout.LayoutParams(0, Ui.dp(this, 60), 1));
        return space;
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); take(i); }

    private void take(Intent i) {
        until = SystemClock.elapsedRealtime() + 1500;
        boolean dial = i.getBooleanExtra("dial", false), pick = i.getBooleanExtra("answer", false);
        if (i.getBooleanExtra("camera", false)) wants = true;
        clock.post(new Runnable() {
            @Override public void run() {
                NovaService j = NovaService.me;
                if (j == null) { if (SystemClock.elapsedRealtime() < until) clock.postDelayed(this, 50); return; }
                if (dial) { if (!j.brain.inCall()) NovaService.answer = NovaService.heard = ""; j.brain.dial(); } else if (pick) j.brain.answer();
            }
        });
    }

    private boolean front() { return Net.prefs(this).getBoolean("front", false); }

    private void camera() {
        wants = false;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[]{Manifest.permission.CAMERA}, 1); return; }
        if (eye != null) return;
        own.addView(eye = new Eye(this, front(), () -> { dark(); NovaService.problem = "De camera werkt niet"; }), new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
    }

    private void dark() { if (eye != null) { eye.stop(); own.removeView(eye); eye = null; } }

    @Override public void onRequestPermissionsResult(int id, String[] p, int[] r) {
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) camera(); else if (r.length > 0) NovaService.problem = "Nova mag de camera niet gebruiken";
    }

    @Override protected void onResume() { super.onResume(); NovaService.front(true); if (eye != null) eye.start(); tick(); }

    @Override protected void onPause() { super.onPause(); NovaService.front(false); clock.removeCallbacksAndMessages(null); if (eye != null) eye.stop(); }

    static String mood(NovaService j) {
        if (j == null) return "waking";
        switch (j.brain.state()) {
            case LISTEN: return "listening";
            case THINK: return "thinking";
            case PLAY: return "talking";
            case RING: return "happy";
            default: return "idle";
        }
    }

    private void tick() {
        NovaService j = NovaService.me; boolean ring = j != null && j.brain.state() == Brain.S.RING, call = j != null && j.brain.inCall();
        if (!ring && !call) { if (SystemClock.elapsedRealtime() > until) { finish(); return; } }
        else until = 0;
        if (call && wants) camera();
        CallFace.show(face, mood(j));
        Ui.set(state, ring ? "Nova belt" : !call ? "Verbinden…" : NovaService.problem.isEmpty() ? Ui.state(j) : NovaService.problem);
        Ui.set(answer, ring ? "" : NovaService.answer);
        Ui.show(own, eye != null); Ui.show(tools, call); Ui.set(film, eye != null ? "Camera uit" : "Camera aan"); flip.setEnabled(eye != null); flip.setAlpha(eye != null ? 1 : .4f);
        Ui.set(no, ring ? "Weigeren" : "Ophangen"); Ui.show(yes, ring); Ui.show(gap, ring);
        clock.postDelayed(this::tick, 200);
    }
}
