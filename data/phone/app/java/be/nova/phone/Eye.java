package be.nova.phone;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.util.Log;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** The camera in a call: shows itself, and gives the picture of this moment to go along with a sentence. Upright 3:4; the call screen is always upright. */
@SuppressLint("ViewConstructor")
final class Eye extends TextureView implements TextureView.SurfaceTextureListener {
    private static volatile Eye open;                      // only while its picture is on the screen
    private final Activity on;
    private final Runnable failed;
    private boolean front;
    private int turn;                                      // counts starts and stops: a camera that opens too late is closed again
    private CameraDevice camera;

    Eye(Activity a, boolean front, Runnable failed) { super(a); on = a; this.front = front; this.failed = failed; setSurfaceTextureListener(this); }

    @Override protected void onMeasure(int w, int h) {
        int x = MeasureSpec.getSize(w), y = MeasureSpec.getSize(h);
        if (x * 4 > y * 3) x = y * 3 / 4; else y = x * 4 / 3;
        setMeasuredDimension(x, y);
    }

    void flip() { front = !front; stop(); start(); }

    @SuppressLint("MissingPermission")                     // CallActivity asks for it first
    void start() {
        SurfaceTexture t = getSurfaceTexture();
        if (t == null || camera != null) return;           // onSurfaceTextureAvailable comes back here
        int mine = ++turn;
        try {
            CameraManager m = on.getSystemService(CameraManager.class); String id = null;
            for (String x : m.getCameraIdList()) {
                Integer way = m.getCameraCharacteristics(x).get(CameraCharacteristics.LENS_FACING);
                if (way != null && way == (front ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK)) { id = x; break; }
            }
            if (id == null) throw new IllegalStateException("no such camera");
            Size best = new Size(640, 480);
            for (Size s : m.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(SurfaceTexture.class))
                if (s.getWidth() * 3 == s.getHeight() * 4 && s.getWidth() <= 1600 && s.getWidth() > best.getWidth()) best = s;
            t.setDefaultBufferSize(best.getWidth(), best.getHeight());
            m.openCamera(id, on.getMainExecutor(), new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice c) { if (mine != turn) { c.close(); return; } camera = c; show(c, new Surface(t)); }
                @Override public void onDisconnected(CameraDevice c) { c.close(); if (mine == turn) lost("disconnected"); }
                @Override public void onError(CameraDevice c, int e) { c.close(); if (mine == turn) lost("error " + e); }
            });
        } catch (CameraAccessException | RuntimeException e) { lost(e.toString()); }
    }

    private void show(CameraDevice c, Surface s) {
        try {
            CaptureRequest.Builder r = c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW); r.addTarget(s);
            r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            c.createCaptureSession(new SessionConfiguration(SessionConfiguration.SESSION_REGULAR, List.of(new OutputConfiguration(s)), on.getMainExecutor(), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession q) {
                    if (camera != c) return;
                    try { q.setRepeatingRequest(r.build(), null, null); } catch (CameraAccessException | RuntimeException e) { lost(e.toString()); }
                }
                @Override public void onConfigureFailed(CameraCaptureSession q) { if (camera == c) lost("not configured"); }
            }));
        } catch (CameraAccessException | RuntimeException e) { lost(e.toString()); }
    }

    private void lost(String why) { Log.w(NovaService.TAG, "camera: " + why); stop(); failed.run(); }

    void stop() { turn++; if (open == this) open = null; if (camera != null) { camera.close(); camera = null; } }

    /** What the camera sees now, as JPEG; empty when it is off. Not on the main thread. */
    static byte[] look() {
        Eye e = open;
        if (e == null) return new byte[0];
        try {
            FutureTask<Bitmap> f = new FutureTask<>(() -> open == e ? e.getBitmap(960, 1280) : null);
            e.post(f); Bitmap b = f.get(1, TimeUnit.SECONDS);
            if (b == null) return new byte[0];
            if (e.front) { Matrix m = new Matrix(); m.setScale(-1, 1); b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true); } // shown as in a mirror: text must be readable
            ByteArrayOutputStream o = new ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.JPEG, 80, o); return o.toByteArray();
        } catch (Exception x) { Log.w(NovaService.TAG, "picture: " + x); return new byte[0]; }
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) { start(); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) {}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture t) { stop(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture t) { if (camera != null) open = this; }
}
