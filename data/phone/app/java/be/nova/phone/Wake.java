package be.nova.phone;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;

/** The wake word: the features of openWakeWord plus our own small network (wake.bin). Give it 1280 samples (80 ms) at a time, get a score from 0 to 1. */
final class Wake implements AutoCloseable {
    static final int STEP = 1280, KEEP = 480, MEL = 32, WIN = 76, EMB = 96, HIST = 16, WARM = 25;

    /** The network on top of the features. */
    static final class Head {
        final int in, hidden;
        final float[] mean, scale, w1, b1, w2;
        final float b2, threshold;

        Head(byte[] file) {
            ByteBuffer b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
            in = b.getInt(); hidden = b.getInt();
            if (in != EMB * HIST || hidden < 1 || file.length != 4L * (2 + 2 * in + (long) in * hidden + 2 * hidden + 2)) throw new IllegalArgumentException("wake.bin has the wrong size");
            mean = read(b, in); scale = read(b, in); w1 = read(b, in * hidden); b1 = read(b, hidden); w2 = read(b, hidden);
            b2 = b.getFloat(); threshold = b.getFloat();
        }

        private static float[] read(ByteBuffer b, int n) { float[] a = new float[n]; for (int i = 0; i < n; i++) a[i] = b.getFloat(); return a; }

        float score(float[] x) {
            float[] h = b1.clone();
            for (int i = 0; i < in; i++) {
                float v = (x[i] - mean[i]) / scale[i];
                for (int j = 0, k = i * hidden; j < hidden; j++) h[j] += v * w1[k + j];
            }
            double o = b2;
            for (int j = 0; j < hidden; j++) if (h[j] > 0) o += h[j] * w2[j];
            return (float) (1 / (1 + Math.exp(-o)));
        }
    }

    final Head head;
    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession mel, emb;
    private final float[] sound = new float[KEEP + STEP], spec = new float[WIN * MEL], hist = new float[HIST * EMB];
    private int steps;

    Wake(byte[] melModel, byte[] embModel, byte[] headFile) throws OrtException {
        head = new Head(headFile);
        OrtSession.SessionOptions o = new OrtSession.SessionOptions();
        o.setIntraOpNumThreads(1); o.setInterOpNumThreads(1);
        mel = env.createSession(melModel, o); emb = env.createSession(embModel, o);
        reset();
    }

    /** After a gap in the sound. */
    void reset() { java.util.Arrays.fill(sound, 0); java.util.Arrays.fill(spec, 1); java.util.Arrays.fill(hist, 0); steps = 0; }

    float step(short[] pcm) throws OrtException {
        System.arraycopy(sound, STEP, sound, 0, KEEP);
        for (int i = 0; i < STEP; i++) sound[KEEP + i] = pcm[i];
        float[] m = run(mel, sound, 1, sound.length);              // 8 lines of 32 for each 80 ms
        for (int i = 0; i < m.length; i++) m[i] = m[i] / 10 + 2;   // as openWakeWord does it
        push(spec, m); push(hist, run(emb, spec, 1, WIN, MEL, 1));
        return ++steps < WARM ? 0 : head.score(hist);              // the history must be real sound first
    }

    private static void push(float[] all, float[] add) {
        System.arraycopy(all, add.length, all, 0, all.length - add.length);
        System.arraycopy(add, 0, all, all.length - add.length, add.length);
    }

    private float[] run(OrtSession s, float[] x, long... shape) throws OrtException {
        try (OnnxTensor in = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), shape);
             OrtSession.Result out = s.run(Collections.singletonMap(s.getInputNames().iterator().next(), in))) {
            FloatBuffer b = ((OnnxTensor) out.get(0)).getFloatBuffer();
            float[] y = new float[b.remaining()]; b.get(y); return y;
        }
    }

    @Override public void close() throws OrtException { mel.close(); emb.close(); }
}
