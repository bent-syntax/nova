package be.nova.phone;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Base64;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Listens for the wake word, keeps the line to the PC open and does what Brain decides. */
public class NovaService extends Service {
    static final String TAG = "Nova", STOP = "stop", CONTROL = "control", HANG_UP = "hangup", DECLINE = "decline";
    private static final int ON = 1, CALLING = 2, MISSED = 3, TAP = 4, PAUSED = 5;

    static volatile NovaService me;                      // null = not running
    static volatile String heard = "", answer = "", problem = ""; // for the screen
    static volatile String line = "Verbinden…";            // state of the connection; "" = connected

    private static volatile boolean front;                 // a screen of this app is open: it shows the same itself
    private static volatile boolean away;                  // the PC does not answer: Away does
    static volatile boolean training;                      // TrainActivity has the microphone
    private static volatile String[] doing = {"think", ""};   // the state and text of the bar on the PC, while she works for this phone
    private Bar bar;
    Brain brain;
    volatile boolean busy;                                 // a normal phone call, also one of WhatsApp and the like
    volatile boolean deaf;                                 // no microphone or no wake word
    private volatile boolean alive = true;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService out = Executors.newCachedThreadPool();
    private NotificationManager nm;
    private AudioManager audio;
    private PowerManager.WakeLock cpu;
    private MediaPlayer player;
    private TextToSpeech tts;
    private int saying;                                    // the answer that Android's own voice may say; -1 = none
    private AudioFocusRequest focus;
    private boolean hasFocus;
    private String shown = "";
    Brain.S before = Brain.S.IDLE;                 // of the bar
    private AudioManager.OnModeChangedListener mode;
    private ConnectivityManager.NetworkCallback nets;
    private final Object bell = new Object();
    private boolean rang;                                  // the network changed: connect again at once
    private volatile HttpURLConnection poll;

    // ---- start and stop ----

    /** Only works while the app is on the screen. */
    static void start(Context c) { Net.prefs(c).edit().putBoolean("on", true).apply(); c.startForegroundService(new Intent(c, NovaService.class)); }

    static void stop(Context c) { Net.prefs(c).edit().putBoolean("on", false).apply(); c.stopService(new Intent(c, NovaService.class)); }

    private static PendingIntent screen(Context c, Class<?> a, int id, boolean answer) {
        return PendingIntent.getActivity(c, id, new Intent(c, a).putExtra("answer", answer).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent action(String a) { return PendingIntent.getService(this, 0, new Intent(this, NovaService.class).setAction(a), PendingIntent.FLAG_IMMUTABLE); }

    private static Notification.Builder note(Context c, String channel, String title, String text) {
        return new Notification.Builder(c, channel).setSmallIcon(R.drawable.note).setColor(0xFFC084FC).setContentTitle(title).setContentText(text);
    }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("on", "Nova luistert", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel("missed", "Gemiste oproepen en berichten", NotificationManager.IMPORTANCE_DEFAULT));
        NotificationChannel call = new NotificationChannel("call", "Nova belt", NotificationManager.IMPORTANCE_HIGH);
        call.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build());
        call.enableVibration(true); call.setVibrationPattern(new long[]{0, 1000, 1000});
        nm.createNotificationChannel(call);
        NotificationChannel remind = new NotificationChannel("remind", "Herinneringen", NotificationManager.IMPORTANCE_HIGH);
        remind.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
        remind.enableVibration(true); remind.setVibrationPattern(new long[]{0, 500, 300, 500}); remind.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(remind);
        NotificationChannel control = new NotificationChannel("control", "Telefoon bedienen staat uit", NotificationManager.IMPORTANCE_DEFAULT); control.setSound(null, null);
        nm.createNotificationChannel(control);
    }

    static void askTap(Context c) {
        channels(c);
        c.getSystemService(NotificationManager.class).notify(TAP, note(c, "missed", "Nova luistert niet", "Tik om Nova weer te laten luisteren").setContentIntent(screen(c, MainActivity.class, 3, false)).setAutoCancel(true).build());
    }

    /** Control was switched off for a bank app: one tap switches it on again, or opens the settings when Android does not let the app do that. */
    static void askControl(Context c, String app) {
        channels(c);
        PendingIntent on = Hands.may(c) ? PendingIntent.getService(c, 0, new Intent(c, NovaService.class).setAction(CONTROL), PendingIntent.FLAG_IMMUTABLE)
            : PendingIntent.getActivity(c, 5, Hands.settings(c), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        c.getSystemService(NotificationManager.class).notify(PAUSED, note(c, "control", "Nova bedient je telefoon niet meer", "Uitgezet voor " + app + ". Klaar? Tik om het weer aan te zetten.").setContentIntent(on).build());
    }
    static void controlled(Context c) { c.getSystemService(NotificationManager.class).cancel(PAUSED); }

    /** A screen of this app opened or closed. */
    static void front(boolean b) { front = b; NovaService j = me; if (j != null) j.main.post(j::follows); }
    static void redraw() { front(front); }

    private String text() { return line.isEmpty() ? Ui.state(this) : line; }

    private Notification permanent() {
        boolean call = brain.inCall();
        return note(this, "on", call ? "In gesprek met Nova" : "Nova luistert", text()).setOngoing(true).setShowWhen(false)
            .setContentIntent(screen(this, call ? CallActivity.class : MainActivity.class, 1, false))
            .addAction(new Notification.Action.Builder(null, call ? "Ophangen" : "Stop met luisteren", action(call ? HANG_UP : STOP)).build()).build();
    }

    @Override public void onCreate() {
        nm = getSystemService(NotificationManager.class); audio = getSystemService(AudioManager.class);
        channels(this);
        brain = new Link(Net.prefs(this).getLong("last", 0));
        bar = new Bar(this);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(VOICE).build();
    }

    @Override public int onStartCommand(Intent i, int f, int startId) {
        String a = i == null ? null : i.getAction();
        if (STOP.equals(a)) { stop(this); return START_NOT_STICKY; }
        if (HANG_UP.equals(a) || DECLINE.equals(a)) { if (me == null) stopSelf(); else brain.stop(); return START_STICKY; }
        if (CONTROL.equals(a)) { Hands.enable(this); if (me == null) stopSelf(); return START_STICKY; }
        if (me != null) return START_STICKY;
        try {
            if (i == null) throw new IllegalStateException("restarted from the background: no microphone");
            startForeground(ON, permanent(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (RuntimeException e) { Log.w(TAG, "cannot listen: " + e); askTap(this); stopSelf(); return START_NOT_STICKY; }
        nm.cancel(TAP); me = this;
        cpu = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nova:listen"); cpu.acquire();
        busy = audio.getMode() != AudioManager.MODE_NORMAL;
        audio.addOnModeChangedListener(getMainExecutor(), mode = m -> { busy = m != AudioManager.MODE_NORMAL; follows(); });
        nets = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { kick(); }
            @Override public void onLost(Network n) { kick(); }
        };
        getSystemService(ConnectivityManager.class).registerNetworkCallback(new NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), nets);
        new Thread(this::listen, "ear").start(); new Thread(this::follow, "events").start();
        Reminders.note(this, true); main.post(this::remind);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        alive = false;
        if (me == this) {
            me = null; brain.stop(); kick(); cpu.release(); audio.removeOnModeChangedListener(mode);
            getSystemService(ConnectivityManager.class).unregisterNetworkCallback(nets);
        }
        bar.hide(); quiet(); audio.abandonAudioFocusRequest(focus); nm.cancel(CALLING);
        if (tts != null) tts.shutdown();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    /** An open reminder comes back on the screen within seconds, not during a phone call. */
    private void remind() {
        if (!alive) return;
        if (!busy && !brain.inCall() && getSystemService(PowerManager.class).isInteractive()) Reminders.front(this);
        main.postDelayed(this::remind, 4000);
    }

    // ---- microphone ----

    private byte[] asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) { return in.readAllBytes(); }
    }

    private void listen() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        Wake wake = null; Mic mic = null;
        try { wake = new Wake(asset("melspectrogram.onnx"), asset("embedding_model.onnx"), asset("wake.bin")); }
        catch (Exception e) { Log.e(TAG, "no wake word", e); }
        while (alive) {
            short[] f = null; boolean hit = false, before = deaf;
            try {
                if (busy || training) { if (mic != null) { mic.close(); mic = null; } Thread.sleep(250); }
                else {
                    if (mic == null) { mic = new Mic(this); if (wake != null) wake.reset(); }
                    mic.read(f = new short[Wake.STEP]);
                    if (wake != null) { float p = wake.step(f); hit = p >= wake.head.threshold; if (hit) Log.i(TAG, "wake " + p); }
                }
                deaf = wake == null;
            } catch (Exception e) {
                Log.w(TAG, "microphone: " + e); deaf = true; f = null;
                if (mic != null) { mic.close(); mic = null; }
                SystemClock.sleep(1000);
            }
            if (deaf != before) main.post(this::follows);
            brain.step(f, hit, busy || training, SystemClock.elapsedRealtime());
        }
        if (mic != null) mic.close();
        try { if (wake != null) wake.close(); } catch (Exception e) { Log.w(TAG, e.toString()); }
    }

    // ---- line to the PC ----

    private String address() { return Net.prefs(this).getString("address", Net.DEFAULT); }

    private void kick() {
        synchronized (bell) { rang = true; bell.notifyAll(); }
        HttpURLConnection h = poll;
        if (h != null) new Thread(h::disconnect).start();  // not on the main thread
    }

    /** The PC answered. If the events were still waiting to try again: now. */
    private void reached() { if (!line.isEmpty()) kick(); }

    private void line(String s) { if (!s.equals(line)) { line = s; main.post(this::follows); } }

    private void follow() {
        int pause = 1; boolean up = false; line = "Verbinden…";
        while (alive) {
            synchronized (bell) { rang = false; }
            try {
                if (!up) {                                 // "nope" is no path of the PC: 404 means that it is there and knows us
                    try { request("/nope", 8000); } catch (Net.Status e) { if (e.code != 404) throw e; }
                    up = true; away = false; pause = 1; problem = ""; line("");
                }
                JSONArray l = request("/events?after=" + brain.last(), 115000).getJSONArray("events");
                for (int k = 0; k < l.length(); k++) {
                    JSONObject e = l.getJSONObject(k); byte[] wav;
                    if (e.getString("kind").equals("remind")) { Reminders.add(this, e.optString("heard"), e.optString("text")); main.post(() -> Reminders.front(this)); }
                    if (e.getString("kind").equals("heard")) { heard = e.optString("text"); doing = new String[]{"think", heard}; main.post(this::follows); }
                    if (e.getString("kind").equals("status")) { doing = new String[]{e.optString("heard"), e.optString("text")}; main.post(this::follows); }
                    if (e.getString("kind").equals("act") && e.getLong("n") > brain.last()) { String id = e.optString("heard"), what = e.optString("text"); out.execute(() -> act(id, what)); }
                    try { wav = Base64.decode(e.optString("wav"), Base64.DEFAULT); } catch (IllegalArgumentException x) { wav = new byte[0]; }
                    brain.event(new Brain.Event(e.getLong("n"), e.getString("kind"), e.optString("text"), e.optString("heard"), wav));
                }
            } catch (Exception e) {
                up = false; away = true;
                synchronized (bell) {
                    if (rang) { pause = 1; continue; }     // cut off by kick(), not by the PC
                    line(e instanceof Net.NoVpn ? "Zet Tailscale aan" : e instanceof Net.Status && ((Net.Status) e).code == 403 ? "Koppel de app opnieuw" : "Computer niet bereikbaar");
                    Log.i(TAG, "events: " + e + ", again in " + pause + " s");
                    try { bell.wait(pause * 1000L); } catch (InterruptedException x) { return; }
                    pause = rang ? 1 : Math.min(60, pause * 2);
                }
            }
        }
    }

    private JSONObject request(String path, int timeout) throws IOException {
        HttpURLConnection h = Net.open(this, address(), path, timeout); poll = h;
        try { return Net.read(h); } finally { poll = null; h.disconnect(); }
    }

    /** Nova does something on this phone; the PC waits for how it went. */
    private void act(String id, String what) {
        try { Net.post(this, address(), "/did?id=" + id, Hands.act(what).toString().getBytes(StandardCharsets.UTF_8), 20000); }
        catch (Exception e) { Log.w(TAG, "did: " + e); }
    }

    /** After pairing. */
    void paired() { kick(); }

    // ---- what Brain wants ----

    private static final AudioAttributes VOICE = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();

    private final class Link extends Brain {
        Link(long last) { super(last); }

        @Override void wake(int id) {
            problem = "";
            out.execute(() -> {
                boolean ok = false;
                if (away) { go(id, true); return; }
                try { ok = Net.post(NovaService.this, address(), "/wake", new byte[0], 4000).optBoolean("go"); reached(); Log.i(TAG, "go " + ok); }
                catch (Exception e) { failed(e); }
                go(id, ok);
            });
        }

        @Override void say(byte[] pcm, boolean woke, int id) {
            doing = new String[]{"think", "Even denken…"};
            boolean locked = getSystemService(KeyguardManager.class).isDeviceLocked(), call = inCall();
            out.execute(() -> {
                if (away) {
                    Brain.Event e = null; try { e = Away.ask(NovaService.this, pcm); } catch (Exception x) { failed(x); }
                    said(id, e != null); if (e != null) event(e); return;
                }
                boolean ok = false; byte[] jpeg = call ? Eye.look() : new byte[0], all = Arrays.copyOf(pcm, pcm.length + jpeg.length);
                System.arraycopy(jpeg, 0, all, pcm.length, jpeg.length);   // the picture of the camera comes after the sound
                try { Net.post(NovaService.this, address(), "/say?wake=" + (woke ? 1 : 0) + "&locked=" + (locked ? 1 : 0) + "&jpeg=" + jpeg.length, all, 20000); ok = true; reached(); Log.i(TAG, "sent " + pcm.length + " + " + jpeg.length); }
                catch (Exception e) { failed(e); }
                said(id, ok);
            });
        }

        @Override void halt() { out.execute(() -> { try { Net.post(NovaService.this, address(), "/stop", new byte[0], 4000); } catch (Exception e) { Log.w(TAG, e.toString()); } }); }

        @Override void play(Event e, int id) { problem = ""; if (!e.text.isEmpty()) answer = e.text; heard = e.heard; main.post(() -> { follows(); sound(e, id); }); }

        @Override void silence() { main.post(NovaService.this::quiet); }

        @Override void cue() { main.post(() -> { beep(ToneGenerator.TONE_PROP_BEEP); buzz(40); }); }

        @Override void ring() { main.post(NovaService.this::callUser); }

        @Override void unring() { main.post(() -> nm.cancel(CALLING)); }

        @Override void missed(Event e) {
            answer = e.text;
            String title = e.kind.equals("call") ? "Gemiste oproep van Nova" : "Nova";
            main.post(() -> nm.notify("" + e.n, MISSED, note(NovaService.this, "missed", title, e.text).setStyle(new Notification.BigTextStyle().bigText(e.text)).setAutoCancel(true).setContentIntent(screen(NovaService.this, MainActivity.class, 3, false)).build()));
        }

        @Override void save(long n) { Net.prefs(NovaService.this).edit().putLong("last", n).commit(); }

        @Override void changed() { main.post(NovaService.this::follows); }
    }

    private void failed(Exception e) {
        Log.w(TAG, "request: " + e);
        problem = e instanceof Net.NoVpn ? "Zet Tailscale aan" : "Ik kan de computer niet bereiken";
        main.post(() -> { buzz(40, 120, 40); if (!front) bar.show("error", problem, false, 5000); });
    }

    /** Music pauses during a conversation; the notification shows what is going on. Main thread. */
    private void follows() {
        if (!alive) return;
        Brain.S s = brain.state(); boolean call = brain.inCall(), want = call || s == Brain.S.LISTEN || s == Brain.S.PLAY;
        if (want != hasFocus) { hasFocus = want; if (want) audio.requestAudioFocus(focus); else audio.abandonAudioFocusRequest(focus); }
        String t = call + text();
        if (!t.equals(shown)) { shown = t; nm.notify(ON, permanent()); }
        boolean ask = s == Brain.S.PLAY && brain.asks();
        if (front || busy || training || s == Brain.S.RING || Hands.photo) bar.hide();
        else if (s == Brain.S.LISTEN) bar.show("listen", "Ik luister…", Hands.busy, 0);
        else if (s == Brain.S.THINK) bar.show(doing[0], doing[1], Hands.busy, 0);
        else if (s == Brain.S.PLAY) bar.show(ask ? "listen" : "done", answer.isEmpty() ? "Klaar" : answer, false, 0);
        else if (before == Brain.S.PLAY) bar.show("done", answer.isEmpty() ? "Klaar" : answer, false, 2500);   // a moment longer, to finish reading
        else if (before != s && !bar.failed()) bar.hide();   // an error hides by itself
        before = s;
    }

    /** Follows the volume of notifications, so it is silent when the phone is. */
    private void beep(int tone) {
        try { ToneGenerator t = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 50); t.startTone(tone, 60); main.postDelayed(t::release, 300); }
        catch (RuntimeException e) { Log.w(TAG, "no tone: " + e); }
    }

    private void buzz(long... ms) { long[] p = new long[ms.length + 1]; System.arraycopy(ms, 0, p, 1, ms.length); getSystemService(Vibrator.class).vibrate(VibrationEffect.createWaveform(p, -1)); }

    private void quiet() {
        saying = -1;
        if (player != null) { player.release(); player = null; }
        if (tts != null) tts.stop();
    }

    private void sound(Brain.Event e, int id) {
        quiet();
        if (!alive) return;
        if (e.wav.length == 0) { speak(e.text, id); return; }
        MediaPlayer p = player = new MediaPlayer();
        try {
            p.setAudioAttributes(VOICE); p.setDataSource(new Bytes(e.wav));
            p.setOnCompletionListener(x -> brain.played(id));
            p.setOnErrorListener((x, a, b) -> { Log.w(TAG, "player " + a + " " + b); speak(e.text, id); return true; });
            p.prepare(); p.start();
        } catch (IOException | RuntimeException x) { Log.w(TAG, "player: " + x); speak(e.text, id); }
    }

    /** The voice of Android, for when the PC sent none. */
    private void speak(String text, int id) {
        saying = id;
        if (text.isEmpty()) { brain.played(id); return; }
        if (tts != null) { speakNow(text, id); return; }
        tts = new TextToSpeech(this, status -> {
            if (status != TextToSpeech.SUCCESS) { Log.w(TAG, "no voice"); if (tts != null) tts.shutdown(); tts = null; brain.played(id); return; }
            tts.setLanguage(new Locale("nl", "BE")); tts.setAudioAttributes(VOICE);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String u) {}
                @Override public void onDone(String u) { brain.played(Integer.parseInt(u)); }
                @Override public void onError(String u) { brain.played(Integer.parseInt(u)); }
            });
            if (saying == id) speakNow(text, id);          // else it was cancelled while the voice was starting
        });
    }

    private void speakNow(String text, int id) {
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, new Bundle(), "" + id) != TextToSpeech.SUCCESS) brain.played(id);
    }

    /** The ringtone and vibration of the channel, repeated; Android itself respects silent mode and do not disturb. */
    private void callUser() {
        if (!alive) return;
        Person nova = new Person.Builder().setName("Nova").setImportant(true).build();
        PendingIntent open = screen(this, CallActivity.class, 2, false);
        Notification n = note(this, "call", "Nova", "Inkomende oproep").setCategory(Notification.CATEGORY_CALL).setOngoing(true).setContentIntent(open).setFullScreenIntent(open, true)
            .setVisibility(Notification.VISIBILITY_PUBLIC).setStyle(Notification.CallStyle.forIncomingCall(nova, action(DECLINE), screen(this, CallActivity.class, 4, true))).build();
        n.flags |= Notification.FLAG_INSISTENT;
        nm.notify(CALLING, n);
    }

    private static final class Bytes extends MediaDataSource {
        private final byte[] b;
        Bytes(byte[] b) { this.b = b; }
        @Override public int readAt(long at, byte[] to, int off, int n) {
            if (at >= b.length) return -1;
            n = (int) Math.min(n, b.length - at); System.arraycopy(b, (int) at, to, off, n); return n;
        }
        @Override public long getSize() { return b.length; }
        @Override public void close() {}
    }
}
