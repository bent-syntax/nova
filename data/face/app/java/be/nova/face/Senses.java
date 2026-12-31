package be.nova.face;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.util.Range;
import android.util.Size;
import android.view.Display;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** The camera, the microphone and the loudspeaker. Nothing is kept on the phone: pictures and sound go to the laptop at once and are gone. */
final class Senses {
    interface Owner {
        boolean data(byte[] frame, int most);       // [1 picture, 2 sound, 3 film][8 bytes: milliseconds][not for sound: quarter turns clockwise][JPEG, 16 kHz 16 bit mono, or H.264]. most: drop it when more still wait; false: dropped
        void changed();                             // camera or microphone went on or off, from any thread
    }
    private static final int GAP = 66;   // at most 15 pictures per second
    private final Context context; private final Display display; private final Owner owner;
    private final Handler camera;
    private final ExecutorService speaker = Executors.newSingleThreadExecutor();
    private final AtomicInteger turn = new AtomicInteger();   // goes up when the voice is cut off: what still waits is dropped
    volatile boolean sees, hears;   // on right now
    private volatile boolean wantEyes, wantEars, wantFilm;
    private CameraDevice device; private ImageReader reader; private boolean opening; private long last; private int sensor;
    private MediaCodec encoder; private Surface lens; private byte[] start = {}; private boolean filming, late; private int rate; private volatile boolean broken;   // filming: this camera session is also the webcam; start: what a decoder needs before a key picture; broken: this phone cannot do both
    private Thread ear;
    private volatile AudioTrack track;

    Senses(Context c, Display d, Owner o) { context = c; display = d; owner = o; HandlerThread t = new HandlerThread("camera"); t.start(); camera = new Handler(t.getLooper()); }

    boolean may(String permission) { return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED; }

    /** Called often; only a change does something. */
    void want(boolean eyes, boolean ears, boolean film) {
        if (!film) broken = false;   // the next app tries again
        wantEyes = eyes && may(Manifest.permission.CAMERA); wantFilm = film && !broken && may(Manifest.permission.CAMERA); wantEars = ears && may(Manifest.permission.RECORD_AUDIO);
        camera.post(this::eyes);
        if (wantEars && (ear == null || !ear.isAlive())) { ear = new Thread(this::listen, "ear"); ear.start(); }
    }
    void close() { want(false, false, false); hush(); camera.postDelayed(() -> camera.getLooper().quit(), 500); speaker.shutdown(); }

    // ---------- camera ----------
    @SuppressLint("MissingPermission")
    private void eyes() {
        if (!wantEyes && !wantFilm || device != null && filming != wantFilm) shut();
        if (!wantEyes && !wantFilm || device != null || opening) return;
        try {
            CameraManager m = context.getSystemService(CameraManager.class); String id = null; CameraCharacteristics k = null;
            for (String x : m.getCameraIdList()) { k = m.getCameraCharacteristics(x); Integer f = k.get(CameraCharacteristics.LENS_FACING); if (f != null && f == CameraCharacteristics.LENS_FACING_FRONT) { id = x; break; } }
            if (id == null) return;
            sensor = k.get(CameraCharacteristics.SENSOR_ORIENTATION); Size size = new Size(640, 480); Range<Integer> fps = null;
            filming = wantFilm;
            for (Range<Integer> r : k.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)) if (r.getUpper() >= (filming ? 30 : 15) && (fps == null || r.getUpper() < fps.getUpper() || r.getUpper().equals(fps.getUpper()) && r.getLower() < fps.getLower())) fps = r;
            final Range<Integer> rate = fps; opening = true;
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 3); reader.setOnImageAvailableListener(this::picture, camera);
            List<OutputConfiguration> to = new ArrayList<>(); to.add(new OutputConfiguration(reader.getSurface())); if (filming) { film(k.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)); to.add(new OutputConfiguration(lens)); }
            m.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    opening = false; device = d; if (!wantEyes && !wantFilm) { shut(); return; }
                    try {
                        CaptureRequest.Builder b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD); b.addTarget(reader.getSurface()); if (filming) b.addTarget(lens); if (rate != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, rate);
                        d.createCaptureSession(new SessionConfiguration(SessionConfiguration.SESSION_REGULAR, to, camera::post, new CameraCaptureSession.StateCallback() {
                            @Override public void onConfigured(CameraCaptureSession s) { try { s.setRepeatingRequest(b.build(), null, camera); sees = true; owner.changed(); } catch (Exception e) { Log.w("face", e); shut(); } }
                            @Override public void onConfigureFailed(CameraCaptureSession s) { broken |= filming; shut(); }
                        }));
                    } catch (Exception e) { Log.w("face", e); shut(); }
                }
                @Override public void onDisconnected(CameraDevice d) { opening = false; device = d; shut(); }   // another app took it; want() tries again
                @Override public void onError(CameraDevice d, int e) { opening = false; device = d; Log.w("face", "camera error " + e); shut(); }
            }, camera);
        } catch (Exception e) { opening = false; Log.w("face", e); shut(); }
    }
    /** The film for the webcam of the laptop. The chip of the phone makes it straight from the camera, beside the small pictures. */
    private void film(StreamConfigurationMap can) {
        try {
            boolean big = Arrays.asList(can.getOutputSizes(MediaCodec.class)).contains(new Size(1440, 1080)); MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, big ? 1440 : 640, big ? 1080 : 480); rate = big ? 8_000_000 : 3_000_000;   // 4:3 is all that the camera sees; 16:9 is cut out of it and shows a quarter less
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface); f.setInteger(MediaFormat.KEY_BIT_RATE, rate); f.setInteger(MediaFormat.KEY_FRAME_RATE, 30); f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2); f.setInteger(MediaFormat.KEY_PRIORITY, 0);
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC); late = true;   // starts at a key picture
            encoder.setCallback(new MediaCodec.Callback() {
                @Override public void onInputBufferAvailable(MediaCodec c, int i) { }
                @Override public void onOutputFormatChanged(MediaCodec c, MediaFormat m) { }
                @Override public void onError(MediaCodec c, MediaCodec.CodecException e) { Log.w("face", e); if (c == encoder) { broken = true; shut(); } }
                @Override public void onOutputBufferAvailable(MediaCodec c, int i, MediaCodec.BufferInfo b) {
                    if (c != encoder) return;
                    try {
                    byte[] d = new byte[b.size]; ByteBuffer o = c.getOutputBuffer(i); o.position(b.offset); o.get(d); c.releaseOutputBuffer(i, false);
                    if ((b.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) { start = d; return; }
                    boolean key = (b.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0; if (late && !key) return; byte[] first = key ? start : new byte[0];
                    boolean was = late; late = !owner.data(ByteBuffer.allocate(10 + first.length + d.length).put(head(3, SystemClock.elapsedRealtime())).put((byte) turns()).put(first).put(d).array(), was ? 0 : 8);   // after a gap it goes on when nothing waits any more
                    if (late) { Bundle x = new Bundle(); x.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0); if (!was) x.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, rate = Math.max(1_500_000, rate * 3 / 4)); c.setParameters(x); }   // without this one the next ones are useless: go on from a new key picture, and with less
                    } catch (RuntimeException e) { Log.w("face", e); }   // it failed meanwhile: onError follows
                }
            }, camera);
            encoder.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); lens = encoder.createInputSurface(); encoder.start();
        } catch (Exception e) { broken = true; throw new IllegalStateException(e); }
    }
    private int turns() { return (sensor / 90 + display.getRotation()) % 4; }   // front camera: both turns add up
    private void shut() {
        if (opening) return;
        if (device != null) { device.close(); device = null; } if (reader != null) { reader.close(); reader = null; }
        if (encoder != null) { MediaCodec c = encoder; encoder = null; c.release(); } if (lens != null) { lens.release(); lens = null; }
        if (sees) { sees = false; owner.changed(); }
    }
    private void picture(ImageReader r) {
        try (Image i = r.acquireLatestImage()) {
            long now = SystemClock.elapsedRealtime(); if (i == null || !wantEyes || now - last < GAP - 8) return;
            last = now; int w = i.getWidth(), h = i.getHeight(); byte[] nv = new byte[w * h * 3 / 2]; Image.Plane[] p = i.getPlanes();
            ByteBuffer y = p[0].getBuffer(); for (int row = 0; row < h; row++) { y.position(row * p[0].getRowStride()); y.get(nv, row * w, w); }
            ByteBuffer u = p[1].getBuffer(), v = p[2].getBuffer(); int step = p[1].getPixelStride(), line = p[1].getRowStride(), at = w * h;
            byte[] us = new byte[u.remaining()], vs = new byte[v.remaining()]; u.get(us); v.get(vs);
            for (int row = 0; row < h / 2; row++) for (int c = 0; c < w / 2; c++) { int k = row * line + c * step; nv[at++] = vs[k]; nv[at++] = us[k]; }
            ByteArrayOutputStream o = new ByteArrayOutputStream(60000); o.write(head(1, now), 0, 9); o.write(turns());
            new YuvImage(nv, ImageFormat.NV21, w, h, null).compressToJpeg(new Rect(0, 0, w, h), 82, o); owner.data(o.toByteArray(), 1);
        } catch (IllegalStateException e) { /* closed meanwhile */ }
    }
    private static byte[] head(int type, long ms) { return ByteBuffer.allocate(9).put((byte) type).putLong(ms).array(); }

    // ---------- microphone ----------
    @SuppressLint("MissingPermission")
    private void listen() {
        AudioRecord r = null; AcousticEchoCanceler echo = null;
        try {
            int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            r = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 32000));
            if (AcousticEchoCanceler.isAvailable() && (echo = AcousticEchoCanceler.create(r.getAudioSessionId())) != null) echo.setEnabled(true);   // takes Nova's own voice out of the sound
            r.startRecording(); hears = r.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING; owner.changed(); byte[] b = new byte[2560];   // 80 ms
            while (hears && wantEars) {
                for (int n = 0; n < b.length; ) { int k = r.read(b, n, b.length - n); if (k <= 0) throw new IllegalStateException("microphone stopped: " + k); n += k; }
                owner.data(ByteBuffer.allocate(9 + b.length).put(head(2, SystemClock.elapsedRealtime())).put(b).array(), 60);
            }
        } catch (Exception e) { Log.w("face", e); SystemClock.sleep(2000); }
        finally { if (echo != null) echo.release(); if (r != null) r.release(); if (hears) { hears = false; owner.changed(); } }
    }

    // ---------- voice ----------
    /** rate 0: that was all, let it finish. */
    void voice(int rate) {
        int n = turn.get();
        speaker.execute(() -> {
            AudioTrack t = track; track = null; if (t != null) { try { t.stop(); } catch (IllegalStateException e) { /* never played */ } if (rate > 0) t.release(); else { SystemClock.sleep(300); t.release(); } }
            if (rate < 8000 || rate > 48000 || n != turn.get()) return;
            t = new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).setBufferSizeInBytes(Math.max(rate, AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT))).build();
            t.play(); track = t;
        });
    }
    void play(byte[] pcm) { int n = turn.get(); speaker.execute(() -> { AudioTrack t = track; if (t != null && n == turn.get()) t.write(pcm, 0, pcm.length & ~1); }); }
    /** Quiet, now. */
    void hush() { turn.incrementAndGet(); AudioTrack t = track; if (t != null) try { t.pause(); t.flush(); } catch (IllegalStateException e) { /* gone already */ } }
}
