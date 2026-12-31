package be.nova.phone;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

/** The microphone: 16 kHz mono. The test build has another version of this file that reads a sound file. */
final class Mic implements AutoCloseable {
    private final AudioRecord r;

    Mic(Context c) throws Exception {
        int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        r = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 64000));
        try { r.startRecording(); } catch (IllegalStateException e) { r.release(); throw e; }
        if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) { r.release(); throw new Exception("microphone in use"); }
    }

    /** Waits until f is full. */
    void read(short[] f) throws Exception {
        for (int n = 0; n < f.length; ) {
            int k = r.read(f, n, f.length - n);
            if (k <= 0) throw new Exception("microphone stopped: " + k);
            n += k;
        }
    }

    @Override public void close() { r.release(); }
}
