package be.nova.phone;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** While the PC is off: the phone itself turns speech into text and back, the home server (away/away.py) thinks. */
final class Away {
    static final String ADDRESS = "100.64.0.2:18770";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static Brain.Event ask(Context c, byte[] pcm) throws Exception {
        String heard = text(c, pcm), said = heard.isEmpty() ? "Dat heb ik niet verstaan." : Net.post(c, ADDRESS, "/text", new JSONObject().put("text", heard).toString().getBytes(StandardCharsets.UTF_8), 75000).getString("text");
        return new Brain.Event(Net.prefs(c).getLong("last", 0) + 1, "say", said, heard, voice(c, said));
    }

    private static String text(Context c, byte[] pcm) throws Exception {
        CompletableFuture<String> got = new CompletableFuture<>(); ParcelFileDescriptor[] p = ParcelFileDescriptor.createPipe(); SpeechRecognizer[] r = new SpeechRecognizer[1];
        new Thread(() -> { try (OutputStream o = new ParcelFileDescriptor.AutoCloseOutputStream(p[1])) { o.write(pcm); o.write(new byte[32000]); } catch (Exception e) { /* it had enough */ } }).start();
        MAIN.post(() -> { try {
            r[0] = SpeechRecognizer.createSpeechRecognizer(c);
            r[0].setRecognitionListener(new RecognitionListener() {
                @Override public void onResults(Bundle b) { ArrayList<String> l = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION); got.complete(l == null || l.isEmpty() ? "" : l.get(0)); }
                @Override public void onError(int e) { if (e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) got.complete(""); else got.completeExceptionally(new Exception("speech " + e)); }
                @Override public void onReadyForSpeech(Bundle b) {} @Override public void onBeginningOfSpeech() {} @Override public void onRmsChanged(float f) {} @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {} @Override public void onPartialResults(Bundle b) {} @Override public void onEvent(int i, Bundle b) {}
            });
            r[0].startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE, "nl-BE")
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, p[0]).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1));
        } catch (RuntimeException e) { got.completeExceptionally(e); } });
        try { return got.get(20, TimeUnit.SECONDS); } finally { MAIN.post(() -> { if (r[0] != null) r[0].destroy(); }); p[0].close(); }
    }

    private static byte[] voice(Context c, String s) throws Exception {
        CompletableFuture<Integer> up = new CompletableFuture<>(), done = new CompletableFuture<>(); File f = new File(c.getCacheDir(), "away.wav"); TextToSpeech t = new TextToSpeech(c, up::complete);
        try {
            if (up.get(10, TimeUnit.SECONDS) != TextToSpeech.SUCCESS) throw new Exception("no voice");
            t.setLanguage(new Locale("nl", "BE"));
            t.setOnUtteranceProgressListener(new UtteranceProgressListener() { @Override public void onStart(String i) {} @Override public void onDone(String i) { done.complete(0); } @Override public void onError(String i) { done.completeExceptionally(new Exception("no voice")); } });
            t.synthesizeToFile(s, null, f, "a"); done.get(30, TimeUnit.SECONDS); return Files.readAllBytes(f.toPath());
        } finally { t.shutdown(); }
    }
}
