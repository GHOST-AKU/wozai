package dev.ghost.nearbyim;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.Camera;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import dev.ghost.nearbyim.verification.QrCodes;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Owns the live preview and decoder. Each client draws its own controls and overlays. */
@SuppressWarnings("deprecation")
final class QrCameraPreview extends FrameLayout implements SurfaceHolder.Callback, AutoCloseable {
    interface Listener {
        void decoded(String code);
        void unavailable();
        void focusChanged(QrCameraFocus.State state, Rect indicator, boolean manual);
    }

    private final Activity activity;
    private final Listener listener;
    private final SurfaceView preview;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean decoding = new AtomicBoolean();
    private final DisplayManager displays;
    private final DisplayManager.DisplayListener rotationListener = new DisplayManager.DisplayListener() {
        public void onDisplayAdded(int id) { }
        public void onDisplayRemoved(int id) { }
        public void onDisplayChanged(int id) { updateGeometry(); }
    };
    private Camera camera;
    private QrCameraFocus focus;
    private QrCameraFocus.State focusState = QrCameraFocus.State.UNAVAILABLE;
    private boolean active, closed, delivered, frontFacing;
    private int previewWidth, previewHeight, rotation, sensorOrientation;
    private float tapX = Float.NaN, tapY = Float.NaN, focusX, focusY;
    private long lastFrame;

    QrCameraPreview(Activity activity, String focusDescription, Listener listener) {
        super(activity);
        this.activity = activity;
        this.listener = listener;
        displays = activity.getSystemService(DisplayManager.class);
        preview = new SurfaceView(activity);
        preview.setTag("qrPreview");
        preview.setContentDescription(focusDescription);
        preview.setFocusable(true);
        preview.getHolder().addCallback(this);
        preview.setOnClickListener(view -> {
            if (Float.isNaN(tapX)) refocus();
            else focusAt(tapX, tapY);
            tapX = tapY = Float.NaN;
        });
        preview.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                tapX = event.getX();
                tapY = event.getY();
                view.performClick();
            } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                tapX = tapY = Float.NaN;
            }
            return true;
        });
        addView(preview, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));
        addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) updateGeometry();
        });
    }

    void start() {
        if (closed || active || delivered) return;
        active = true;
        if (displays != null) displays.registerDisplayListener(rotationListener, main);
        startCamera();
    }

    void stop() {
        if (!active) return;
        active = false;
        if (displays != null) displays.unregisterDisplayListener(rotationListener);
        stopCamera();
    }

    @Override public void close() {
        stop();
        closed = true;
        preview.getHolder().removeCallback(this);
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
    }

    void retry() { startCamera(); }
    void refocus() { focusAt(preview.getWidth() / 2f, preview.getHeight() / 2f); }

    @Override public void surfaceCreated(SurfaceHolder surface) { startCamera(); }
    @Override public void surfaceChanged(SurfaceHolder surface, int format, int width, int height) { updateGeometry(); }
    @Override public void surfaceDestroyed(SurfaceHolder surface) { stopCamera(); }

    private int displayRotation() {
        int degrees = activity.getWindowManager().getDefaultDisplay().getRotation() * 90;
        return frontFacing ? (360 - (sensorOrientation + degrees) % 360) % 360
                           : (sensorOrientation - degrees + 360) % 360;
    }

    private void updateGeometry() {
        if (camera == null) return;
        int currentRotation = displayRotation();
        var fit = QrPreviewGeometry.fit(getWidth(), getHeight(), previewWidth, previewHeight, currentRotation);
        if (fit.width() == 0) return;
        try {
            if (rotation != currentRotation) {
                camera.setDisplayOrientation(currentRotation);
                rotation = currentRotation;
            }
        } catch (RuntimeException unavailable) { return; }
        var layout = preview.getLayoutParams();
        if (layout.width != fit.width() || layout.height != fit.height()) {
            preview.setLayoutParams(new LayoutParams(fit.width(), fit.height(), Gravity.CENTER));
            tapX = tapY = Float.NaN;
            listener.focusChanged(focusState, null, false);
        }
    }

    @SuppressLint("MissingPermission")
    private void startCamera() {
        if (!active || delivered || camera != null || !preview.getHolder().getSurface().isValid()
                || activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            int count = Camera.getNumberOfCameras();
            if (count == 0) throw new IllegalStateException("No camera");
            int selected = 0;
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (int index = 0; index < count; index++) {
                Camera.getCameraInfo(index, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) {
                    selected = index;
                    break;
                }
            }
            Camera.getCameraInfo(selected, info);
            frontFacing = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT;
            sensorOrientation = info.orientation;
            Camera opened = Camera.open(selected);
            camera = opened;
            Camera.Parameters parameters = opened.getParameters();
            Camera.Size size = parameters.getPreviewSize();
            List<Camera.Size> sizes = parameters.getSupportedPreviewSizes();
            if (sizes != null) {
                size = null;
                for (Camera.Size candidate : sizes) {
                    if (candidate.width <= 1024 && candidate.height <= 768
                            && (size == null || candidate.width * candidate.height > size.width * size.height)) {
                        size = candidate;
                    }
                }
            }
            if (size == null || size.width > 2048 || size.height > 2048) throw new IllegalStateException("No bounded preview");
            int width = size.width, height = size.height;
            previewWidth = width;
            previewHeight = height;
            parameters.setPreviewSize(width, height);
            parameters.setPreviewFormat(ImageFormat.NV21);
            opened.setParameters(parameters);
            focus = cameraFocus(opened);
            focus.configure();
            rotation = displayRotation();
            opened.setDisplayOrientation(rotation);
            opened.setPreviewDisplay(preview.getHolder());
            opened.setPreviewCallbackWithBuffer((data, source) -> frame(source, data, width, height));
            int bytes = width * height * 3 / 2;
            opened.addCallbackBuffer(new byte[bytes]);
            opened.addCallbackBuffer(new byte[bytes]);
            opened.startPreview();
            post(this::updateGeometry);
            focus.start();
        } catch (Exception unavailable) {
            stopCamera();
            listener.unavailable();
        }
    }

    private void frame(Camera source, byte[] data, int width, int height) {
        if (camera != source || data == null) return;
        long now = SystemClock.elapsedRealtime();
        if (data.length >= width * height && now - lastFrame >= 250 && decoding.compareAndSet(false, true)) {
            lastFrame = now;
            byte[] luma = Arrays.copyOf(data, width * height);
            try {
                worker.execute(() -> {
                    try {
                        String code = QrCodes.decodeLuma(luma, width, height);
                        if (code != null) main.post(() -> {
                            if (active && camera == source && !delivered && !activity.isFinishing()) {
                                delivered = true;
                                stopCamera();
                                listener.decoded(code);
                            }
                        });
                    } catch (RuntimeException invalidFrame) { }
                    finally { decoding.set(false); }
                });
            } catch (RejectedExecutionException stopped) { decoding.set(false); }
        }
        try { source.addCallbackBuffer(data); } catch (RuntimeException stopped) { }
    }

    private QrCameraFocus cameraFocus(Camera opened) {
        return new QrCameraFocus(new QrCameraFocus.Device() {
            public List<String> supportedModes() { return opened.getParameters().getSupportedFocusModes(); }
            public String currentMode() { return opened.getParameters().getFocusMode(); }
            public void setMode(String mode) {
                Camera.Parameters parameters = opened.getParameters();
                parameters.setFocusMode(mode);
                opened.setParameters(parameters);
            }
            public void setFocusArea(QrFocusPoint.Area area) {
                applyArea(opened, area, true);
                applyArea(opened, area, false);
            }
            public void autoFocus(QrCameraFocus.Completion completion) {
                opened.autoFocus((success, source) -> completion.completed(success));
            }
            public void cancelAutoFocus() { opened.cancelAutoFocus(); }
        }, new QrCameraFocus.Scheduler() {
            public void postDelayed(Runnable task, long delay) { main.postDelayed(task, delay); }
            public void remove(Runnable task) { main.removeCallbacks(task); }
        }, (state, area) -> {
            if (camera == opened && active) {
                focusState = state;
                listener.focusChanged(state, indicator(state, area), area != null);
            }
        });
    }

    private void focusAt(float x, float y) {
        if (focus == null) return;
        QrFocusPoint.Area area = QrFocusPoint.at(x, y, preview.getWidth(), preview.getHeight(),
                previewWidth, previewHeight, rotation, frontFacing);
        if (area == null) return;
        focusX = x;
        focusY = y;
        focus.focusNow(area);
    }

    private static void applyArea(Camera camera, QrFocusPoint.Area area, boolean autofocus) {
        try {
            Camera.Parameters parameters = camera.getParameters();
            if ((autofocus ? parameters.getMaxNumFocusAreas() : parameters.getMaxNumMeteringAreas()) <= 0) return;
            List<Camera.Area> areas = area == null ? null
                    : List.of(new Camera.Area(new Rect(area.left, area.top, area.right, area.bottom), 1000));
            if (autofocus) parameters.setFocusAreas(areas); else parameters.setMeteringAreas(areas);
            camera.setParameters(parameters);
        } catch (RuntimeException unsupported) { }
    }

    private Rect indicator(QrCameraFocus.State state, QrFocusPoint.Area area) {
        if (state == QrCameraFocus.State.IDLE || state == QrCameraFocus.State.UNAVAILABLE) return null;
        int width = preview.getWidth(), height = preview.getHeight();
        int side = Math.min(Math.round(72 * getResources().getDisplayMetrics().density), Math.min(width, height));
        if (side <= 0) return null;
        float x = area == null ? width / 2f : focusX, y = area == null ? height / 2f : focusY;
        int left = preview.getLeft() + Math.max(0, Math.min(width - side, Math.round(x - side / 2f)));
        int top = preview.getTop() + Math.max(0, Math.min(height - side, Math.round(y - side / 2f)));
        return new Rect(left, top, left + side, top + side);
    }

    private void stopCamera() {
        Camera previous = camera;
        camera = null;
        if (focus != null) focus.stop();
        focus = null;
        tapX = tapY = Float.NaN;
        if (previous != null) {
            try { previous.setPreviewCallbackWithBuffer(null); previous.stopPreview(); }
            catch (RuntimeException stopped) { }
            try { previous.release(); } catch (RuntimeException stopped) { }
            focusState = QrCameraFocus.State.UNAVAILABLE;
            listener.focusChanged(focusState, null, false);
        }
    }
}
