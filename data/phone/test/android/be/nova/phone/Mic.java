package be.nova.phone;

import android.content.Context;
import android.os.SystemClock;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;

/** Only in the test build: silence, unless files/mic.raw (16 kHz mono PCM16) appears. That is played once and removed. */
final class Mic implements AutoCloseable {
    private final File file;
    private DataInputStream in;
    private long next = SystemClock.elapsedRealtime();

    Mic(Context c) { file = new File(c.getFilesDir(), "mic.raw"); }

    void read(short[] f) throws Exception {
        next = Math.max(next + 80, SystemClock.elapsedRealtime() - 80);
        SystemClock.sleep(Math.max(0, next - SystemClock.elapsedRealtime()));
        for (int i = 0; i < f.length; i++) f[i] = (short) (Math.random() * 20 - 10);
        if (in == null && file.exists()) { in = new DataInputStream(new FileInputStream(file)); file.delete(); }
        if (in == null) return;
        byte[] b = new byte[f.length * 2]; int n = in.readNBytes(b, 0, b.length);
        for (int i = 0; i < n / 2; i++) f[i] = (short) (b[2 * i] & 255 | b[2 * i + 1] << 8);
        if (n < b.length) { in.close(); in = null; }
    }

    @Override public void close() {}
}
