package com.phoneremote.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

/** Reads the pairing code from the PC screen. */
@SuppressWarnings("deprecation")
public class ScanActivity extends Activity implements TextureView.SurfaceTextureListener, Camera.PreviewCallback {
    private TextureView view;
    private Camera cam;
    private Handler work;
    private HandlerThread thread;
    private volatile boolean busy, done;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(Color.BLACK);
        view = new TextureView(this);
        view.setSurfaceTextureListener(this);
        f.addView(view);
        float d = getResources().getDisplayMetrics().density;
        View box = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setStroke((int) (3 * d), 0xFF5FD3A6);
        g.setCornerRadius(18 * d);
        box.setBackground(g);
        f.addView(box, new FrameLayout.LayoutParams((int) (250 * d), (int) (250 * d), Gravity.CENTER));
        TextView t = new TextView(this);
        t.setText(Say.t(this, "Point the camera at the square code on the PC"));
        t.setTextColor(Color.WHITE);
        t.setTextSize(17);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(0x99000000);
        t.setPadding((int) (20 * d), (int) (16 * d), (int) (20 * d), (int) (56 * d));
        f.addView(t, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(f);
        thread = new HandlerThread("scan");
        thread.start();
        work = new Handler(thread.getLooper());
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        try {
            cam = Camera.open();
            if (cam == null) throw new RuntimeException("no camera");
            Camera.Parameters p = cam.getParameters();
            Camera.Size best = null;
            for (Camera.Size s : p.getSupportedPreviewSizes())
                if (best == null || Math.abs(s.width * s.height - 1280 * 720) < Math.abs(best.width * best.height - 1280 * 720)) best = s;
            p.setPreviewSize(best.width, best.height);
            if (p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            cam.setParameters(p);
            Camera.CameraInfo ci = new Camera.CameraInfo();
            Camera.getCameraInfo(0, ci);
            cam.setDisplayOrientation(ci.orientation);
            // Fill the screen without stretching (the sensor image is turned a quarter).
            float vw = best.height, vh = best.width, s = Math.max(w / vw, h / vh);
            Matrix m = new Matrix();
            m.setScale(vw * s / w, vh * s / h, w / 2f, h / 2f);
            view.setTransform(m);
            cam.setPreviewTexture(st);
            cam.setPreviewCallback(this);
            cam.startPreview();
        } catch (Exception e) {
            Toast.makeText(this, Say.t(this, "The camera is not available. Type the code instead."), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override public void onPreviewFrame(byte[] data, Camera c) {
        if (busy || done || data == null) return;
        busy = true;
        Camera.Size s = c.getParameters().getPreviewSize();
        work.post(() -> {
            try {
                LuminanceSource l = new PlanarYUVLuminanceSource(data, s.width, s.height, 0, 0, s.width, s.height, false);
                String r = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(l))).getText();
                done = true;
                runOnUiThread(() -> { setResult(RESULT_OK, new Intent().putExtra("code", r)); finish(); });
            } catch (ReaderException e) { /* nothing in this frame */ }
            busy = false;
        });
    }

    private void release() { if (cam != null) { cam.setPreviewCallback(null); cam.stopPreview(); cam.release(); cam = null; } }
    @Override protected void onPause() { super.onPause(); release(); if (!isFinishing()) finish(); }
    @Override protected void onDestroy() { super.onDestroy(); thread.quit(); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { release(); return true; }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s) { }
}
