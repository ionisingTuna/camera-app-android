package dev.mannion.camera;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SuppressWarnings("deprecation")
public final class MainActivity extends Activity implements SurfaceHolder.Callback {
    private static final int PERMISSION_REQUEST = 11;
    private static final String[] FLASH_MODES = {
        Camera.Parameters.FLASH_MODE_OFF, Camera.Parameters.FLASH_MODE_AUTO, Camera.Parameters.FLASH_MODE_ON
    };
    private static final String[] FLASH_LABELS = {"Off", "Auto", "On"};
    private static final int INK = 0xff0e171a, STAGE = 0xff080e10, PANEL = 0xff1c2c31;
    private static final int LINE = 0xff34494e, MINT = 0xff9af5d5, PAPER = 0xffeffaf6;
    private static final int MUTED = 0xffa5bebc, DISABLED = 0xff708688, CORAL = 0xffffb68f;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private FrameLayout root, stage, previewHolder, focusMark, review;
    private SurfaceView surface;
    private TextView flash, lens, status, lensLabel, gallery, action;
    private View shutter;
    private LinearLayout prompt;
    private TextView promptTitle, promptBody;
    private Camera camera;
    private final Camera.CameraInfo info = new Camera.CameraInfo();
    private int cameraId = -1, rear = -1, front = -1, flashMode, displayAngle, deviceAngle, focusGeneration;
    private int previewW, previewH;
    private boolean resumed, surfaceReady, previewing, exposing, saving, permissionAsked;
    private Uri lastPhoto;
    private OrientationEventListener orientation;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(INK);
        getWindow().setNavigationBarColor(INK);
        permissionAsked = getPreferences(MODE_PRIVATE).getBoolean("asked", false);
        String recent = getPreferences(MODE_PRIVATE).getString("photo", null);
        if (recent != null) lastPhoto = Uri.parse(recent);
        orientation = new OrientationEventListener(this) {
            @Override public void onOrientationChanged(int degrees) {
                if (degrees != ORIENTATION_UNKNOWN) deviceAngle = ((degrees + 45) / 90 * 90) % 360;
            }
        };
        buildUi();
        try {
            for (int id = 0; id < Camera.getNumberOfCameras(); id++) {
                Camera.CameraInfo entry = new Camera.CameraInfo();
                Camera.getCameraInfo(id, entry);
                if (entry.facing == Camera.CameraInfo.CAMERA_FACING_FRONT && front < 0) front = id;
                if (entry.facing == Camera.CameraInfo.CAMERA_FACING_BACK && rear < 0) rear = id;
            }
        } catch (RuntimeException ignored) { /* The unavailable UI handles camera service failures. */ }
        cameraId = rear >= 0 ? rear : front;
        if (state != null && state.getBoolean("front") && front >= 0) cameraId = front;
        if (cameraId < 0) showPrompt("Camera unavailable", "No camera was found on this device.", null);
        controls();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("front", front >= 0 && cameraId == front);
        super.onSaveInstanceState(state);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        orientation.enable();
        openIfReady();
    }

    @Override protected void onPause() {
        resumed = false;
        orientation.disable();
        closeCamera();
        super.onPause();
    }

    @Override protected void onDestroy() {
        io.shutdown();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private boolean hasPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestCamera() {
        if (!permissionAsked || shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            permissionAsked = true;
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked", true).apply();
            requestPermissions(new String[]{ Manifest.permission.CAMERA }, PERMISSION_REQUEST);
        } else {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null)));
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == PERMISSION_REQUEST) openIfReady();
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        openIfReady();
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        closeCamera();
    }

    private void openIfReady() {
        if (!resumed || !surfaceReady || camera != null || cameraId < 0 || review != null) return;
        if (!hasPermission()) {
            String button = permissionAsked && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                ? "Open settings" : "Allow camera";
            showPrompt("Ready when you are", "Allow camera access to take photos. Nothing is uploaded.", button);
            return;
        }
        try {
            Camera.getCameraInfo(cameraId, info);
            camera = Camera.open(cameraId);
            Camera.Parameters p = camera.getParameters();
            List<Camera.Size> options = p.getSupportedPictureSizes();
            if (options != null && !options.isEmpty()) {
                Camera.Size photo = options.get(0);
                for (Camera.Size size : options) if (area(size) > area(photo)) photo = size;
                p.setPictureSize(photo.width, photo.height);
            }
            Camera.Size photo = p.getPictureSize();
            Camera.Size pv = choosePreview(p.getSupportedPreviewSizes(), p.getPreviewSize(), photo);
            p.setPreviewSize(pv.width, pv.height);
            previewW = pv.width;
            previewH = pv.height;
            p.setJpegQuality(95);
            setDefaultFocus(p);
            List<String> flashModes = p.getSupportedFlashModes();
            flashMode = 0;
            if (flashModes != null && flashModes.contains(FLASH_MODES[0])) p.setFlashMode(FLASH_MODES[0]);
            camera.setParameters(p);
            int rotation = getWindowManager().getDefaultDisplay().getRotation();
            int screen = rotation == Surface.ROTATION_90 ? 90 : rotation == Surface.ROTATION_180 ? 180
                : rotation == Surface.ROTATION_270 ? 270 : 0;
            displayAngle = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                ? (360 - (info.orientation + screen) % 360) % 360
                : (info.orientation - screen + 360) % 360;
            deviceAngle = (360 - screen) % 360;
            camera.setDisplayOrientation(displayAngle);
            fitPreview();
            camera.setPreviewDisplay(surface.getHolder());
            camera.startPreview();
            previewing = true;
            prompt.setVisibility(View.GONE);
            if (!saving) status.setText(canFocus(p) ? "Tap preview to focus" : "Ready to shoot");
        } catch (IOException | RuntimeException unavailable) {
            closeCamera();
            showPrompt("Can't open the camera", "Close any other camera app, then try again.", "Try again");
        }
        controls();
    }

    private static long area(Camera.Size s) { return (long)s.width * s.height; }

    private static Camera.Size choosePreview(List<Camera.Size> choices, Camera.Size fallback, Camera.Size photo) {
        if (choices == null || choices.isEmpty()) return fallback;
        double aspect = (double)photo.width / photo.height, bestScore = Double.MAX_VALUE;
        Camera.Size best = fallback;
        for (Camera.Size size : choices) {
            double score = Math.abs(size.width / (double)size.height - aspect) * 1000
                + Math.abs(Math.log(area(size) / (1280.0 * 960.0))) * 5;
            if (score < bestScore) { best = size; bestScore = score; }
        }
        return best;
    }

    private void fitPreview() {
        if (previewW == 0 || previewH == 0 || stage.getWidth() == 0 || stage.getHeight() == 0) return;
        int w = previewW, h = previewH;
        if (displayAngle % 180 != 0) { w = previewH; h = previewW; }
        float scale = Math.min(stage.getWidth() / (float)w, stage.getHeight() / (float)h);
        previewHolder.setLayoutParams(new FrameLayout.LayoutParams(
            Math.round(w * scale), Math.round(h * scale), Gravity.CENTER));
    }

    private void closeCamera() {
        focusGeneration++;
        if (focusMark != null) focusMark.setVisibility(View.GONE);
        Camera old = camera;
        camera = null;
        previewing = false;
        exposing = false;
        if (old != null) {
            try { old.stopPreview(); } catch (RuntimeException ignored) { }
            old.release();
        }
        if (shutter != null) controls();
    }

    private static boolean canFocus(Camera.Parameters p) {
        List<String> modes = p.getSupportedFocusModes();
        return modes != null && modes.contains(Camera.Parameters.FOCUS_MODE_AUTO);
    }

    private static void setDefaultFocus(Camera.Parameters p) {
        List<String> modes = p.getSupportedFocusModes();
        if (modes != null && modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
            p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
        else if (canFocus(p)) p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
    }

    private void focus(float tapX, float tapY) {
        Camera current = camera;
        if (!previewing || exposing || current == null) return;
        try {
            Camera.Parameters p = current.getParameters();
            if (!canFocus(p)) { status.setText("This lens has fixed focus"); return; }
            current.cancelAutoFocus();
            p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            float sx = 2 * tapX / Math.max(1, surface.getWidth()) - 1;
            float sy = 2 * tapY / Math.max(1, surface.getHeight()) - 1;
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) sx = -sx;
            float x = sx, y = sy;
            if (displayAngle == 90) { x = sy; y = -sx; }
            if (displayAngle == 180) { x = -sx; y = -sy; }
            if (displayAngle == 270) { x = -sy; y = sx; }
            int cx = Math.max(-870, Math.min(870, Math.round(x * 1000)));
            int cy = Math.max(-870, Math.min(870, Math.round(y * 1000)));
            List<Camera.Area> area = Collections.singletonList(new Camera.Area(
                new Rect(cx-130, cy-130, cx+130, cy+130), 800));
            if (p.getMaxNumFocusAreas() > 0) p.setFocusAreas(area);
            if (p.getMaxNumMeteringAreas() > 0) p.setMeteringAreas(area);
            current.setParameters(p);
            FrameLayout.LayoutParams pos = new FrameLayout.LayoutParams(dp(46), dp(46));
            pos.gravity = Gravity.TOP | Gravity.LEFT;
            pos.leftMargin = Math.round(tapX) - dp(23);
            pos.topMargin = Math.round(tapY) - dp(23);
            focusMark.setLayoutParams(pos);
            focusMark.setBackground(shape(Color.TRANSPARENT, 9, MINT, 2));
            focusMark.setVisibility(View.VISIBLE);
            status.setText("Focusing");
            int generation = ++focusGeneration;
            current.autoFocus((ok, source) -> {
                if (source != camera || generation != focusGeneration || exposing) return;
                focusMark.setBackground(shape(Color.TRANSPARENT, 9, ok ? MINT : CORAL, 2));
                status.setText(ok ? "Focus locked" : "Try focusing again");
            });
            main.postDelayed(() -> {
                if (camera != current || generation != focusGeneration || exposing) return;
                focusMark.setVisibility(View.GONE);
                try {
                    current.cancelAutoFocus();
                    Camera.Parameters next = current.getParameters();
                    if (next.getMaxNumFocusAreas() > 0) next.setFocusAreas(null);
                    if (next.getMaxNumMeteringAreas() > 0) next.setMeteringAreas(null);
                    setDefaultFocus(next);
                    current.setParameters(next);
                } catch (RuntimeException ignored) { }
                if (!saving) status.setText("Tap preview to focus");
            }, 2400);
        } catch (RuntimeException failed) { status.setText("Focus is unavailable"); }
    }

    private List<String> availableFlash() {
        if (camera == null) return null;
        try { return camera.getParameters().getSupportedFlashModes(); }
        catch (RuntimeException unavailable) { return null; }
    }

    private void cycleFlash() {
        if (camera == null || !previewing || exposing) return;
        try {
            Camera.Parameters p = camera.getParameters();
            List<String> supported = p.getSupportedFlashModes();
            if (supported == null) return;
            for (int i = 1; i <= FLASH_MODES.length; i++) {
                int mode = (flashMode + i) % FLASH_MODES.length;
                if (!supported.contains(FLASH_MODES[mode])) continue;
                p.setFlashMode(FLASH_MODES[mode]);
                camera.setParameters(p);
                flashMode = mode;
                break;
            }
        } catch (RuntimeException failure) { status.setText("Couldn't change flash mode"); }
        controls();
    }

    private void flip() {
        if (rear < 0 || front < 0 || exposing || saving) return;
        closeCamera();
        cameraId = cameraId == rear ? front : rear;
        openIfReady();
    }

    private void capture() {
        if (!resumed || !previewing || exposing || saving || camera == null || review != null) return;
        Camera current = camera;
        focusGeneration++;
        focusMark.setVisibility(View.GONE);
        status.setText("Taking photo");
        exposing = true;
        controls();
        try {
            Camera.Parameters p = current.getParameters();
            int angle = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                ? (info.orientation - deviceAngle + 360) % 360 : (info.orientation + deviceAngle) % 360;
            p.setRotation(angle);
            current.setParameters(p);
            current.takePicture(null, null, (jpeg, source) -> {
                if (source != camera) return;
                exposing = false;
                saving = jpeg != null && jpeg.length > 0;
                try { current.startPreview(); previewing = true; }
                catch (RuntimeException stopped) { closeCamera(); openIfReady(); }
                status.setText(saving ? "Saving photo" : "No image received. Try again.");
                controls();
                if (saving) io.execute(() -> storePhoto(jpeg));
            });
            main.postDelayed(() -> {
                if (camera != current || !exposing) return;
                closeCamera();
                openIfReady();
                status.setText("Capture timed out. Try again.");
            }, 5000);
        } catch (RuntimeException failure) {
            closeCamera();
            openIfReady();
            status.setText("Couldn't take the photo. Try again.");
        }
    }

    private void storePhoto(byte[] bytes) {
        ContentResolver resolver = getApplicationContext().getContentResolver();
        Uri item = null;
        try {
            ContentValues row = new ContentValues();
            String time = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(new Date());
            row.put(MediaStore.Images.Media.DISPLAY_NAME, "Still_" + time + ".jpg");
            row.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            row.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Still Camera");
            row.put(MediaStore.Images.Media.IS_PENDING, 1);
            item = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row);
            if (item == null) throw new IOException("No MediaStore row");
            try (OutputStream out = resolver.openOutputStream(item)) {
                if (out == null) throw new IOException("No stream for photo");
                out.write(bytes);
            }
            ContentValues visible = new ContentValues();
            visible.put(MediaStore.Images.Media.IS_PENDING, 0);
            if (resolver.update(item, visible, null, null) != 1) throw new IOException("Photo not published");
            getPreferences(MODE_PRIVATE).edit().putString("photo", item.toString()).apply();
        } catch (IOException | RuntimeException failed) {
            if (item != null) try { resolver.delete(item, null, null); } catch (RuntimeException ignored) { }
            item = null;
        }
        Uri result = item;
        main.post(() -> {
            if (isDestroyed()) return;
            saving = false;
            if (result != null) lastPhoto = result;
            status.setText(result != null ? "Saved to gallery" : "Couldn't save the photo. Try again.");
            status.announceForAccessibility(status.getText());
            controls();
        });
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(INK);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(18), 0, dp(16), 0);
        column.addView(top, new LinearLayout.LayoutParams(-1, dp(76)));
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        top.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        TextView title = text("Still Camera", 23, PAPER, true);
        brand.addView(title);
        TextView build = text("PHOTO  /  v" + version(), 10, MINT, true);
        build.setLetterSpacing(.15f);
        build.setPadding(0, dp(3), 0, 0);
        brand.addView(build);
        flash = pill("Flash off");
        top.addView(flash, new LinearLayout.LayoutParams(dp(109), dp(48)));
        flash.setOnClickListener(v -> cycleFlash());

        stage = new FrameLayout(this);
        stage.setBackgroundColor(STAGE);
        column.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitPreview());
        previewHolder = new FrameLayout(this);
        stage.addView(previewHolder, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        previewHolder.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        surface.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_UP) { v.performClick(); focus(e.getX(), e.getY()); }
            return true;
        });
        surface.setOnClickListener(null);
        focusMark = new FrameLayout(this);
        focusMark.setVisibility(View.GONE);
        focusMark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        previewHolder.addView(focusMark, new FrameLayout.LayoutParams(dp(46), dp(46)));

        prompt = new LinearLayout(this);
        prompt.setBackground(shape(PANEL, 24, LINE, 1));
        prompt.setOrientation(LinearLayout.VERTICAL);
        prompt.setGravity(Gravity.CENTER);
        prompt.setPadding(dp(18), dp(22), dp(18), dp(22));
        FrameLayout.LayoutParams promptBox = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        promptBox.setMargins(dp(24), 0, dp(24), 0);
        stage.addView(prompt, promptBox);
        promptTitle = text("Opening camera", 21, PAPER, true);
        promptTitle.setGravity(Gravity.CENTER);
        prompt.addView(promptTitle);
        promptBody = text("", 15, MUTED, false);
        promptBody.setGravity(Gravity.CENTER);
        promptBody.setPadding(0, dp(8), 0, dp(16));
        prompt.addView(promptBody);
        action = pill("Allow camera");
        action.setBackground(shape(MINT, 15, Color.TRANSPARENT, 0));
        action.setTextColor(INK);
        action.setVisibility(View.GONE);
        prompt.addView(action, new LinearLayout.LayoutParams(-1, dp(48)));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(16), dp(11), dp(16), dp(10));
        column.addView(bottom, new LinearLayout.LayoutParams(-1, -2));
        status = text("Photo mode", 13, MUTED, false);
        status.setGravity(Gravity.CENTER);
        bottom.addView(status, new LinearLayout.LayoutParams(-1, dp(25)));
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        bottom.addView(controls, new LinearLayout.LayoutParams(-1, dp(84)));
        gallery = pill("Last photo");
        gallery.setOnClickListener(v -> showLastPhoto());
        controls.addView(gallery, new LinearLayout.LayoutParams(0, dp(48), 1));

        FrameLayout capture = new FrameLayout(this);
        capture.setContentDescription("Take photo");
        capture.setFocusable(true);
        capture.setBackground(shape(Color.TRANSPARENT, 36, MINT, 2));
        View disk = new View(this);
        disk.setBackground(shape(MINT, 28, Color.TRANSPARENT, 0));
        capture.addView(disk, new FrameLayout.LayoutParams(dp(54), dp(54), Gravity.CENTER));
        LinearLayout.LayoutParams shutterBox = new LinearLayout.LayoutParams(dp(68), dp(68));
        shutterBox.setMargins(dp(12), 0, dp(12), 0);
        controls.addView(capture, shutterBox);
        shutter = capture;
        capture.setOnClickListener(v -> capture());

        lens = pill("Flip lens");
        lens.setOnClickListener(v -> flip());
        controls.addView(lens, new LinearLayout.LayoutParams(0, dp(48), 1));
        lensLabel = text("", 10, MINT, true);
        lensLabel.setGravity(Gravity.CENTER);
        lensLabel.setLetterSpacing(.18f);
        bottom.addView(lensLabel, new LinearLayout.LayoutParams(-1, dp(17)));
    }

    private String version() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException unavailable) { return "0.1.0"; }
    }

    private void controls() {
        if (shutter == null) return;
        boolean ready = camera != null && previewing && !exposing && review == null;
        boolean captureReady = ready && !saving;
        shutter.setEnabled(captureReady);
        shutter.setAlpha(captureReady ? 1 : .4f);
        List<String> available = availableFlash();
        boolean flashSupported = available != null
            && (available.contains(FLASH_MODES[1]) || available.contains(FLASH_MODES[2]));
        setPill(flash, ready && flashSupported, flashSupported ? "Flash " + FLASH_LABELS[flashMode].toLowerCase(Locale.ROOT)
            : "No flash");
        flash.setContentDescription(flashSupported ? "Flash " + FLASH_LABELS[flashMode] : "Flash unavailable");
        setPill(lens, captureReady && rear >= 0 && front >= 0, "Flip lens");
        lens.setContentDescription("Switch front and rear cameras");
        setPill(gallery, lastPhoto != null && !exposing && review == null, "Last photo");
        lensLabel.setText(cameraId < 0 ? "PHOTO MODE" : cameraId == front ? "FRONT LENS" : "REAR LENS");
    }

    private void showPrompt(String title, String body, String button) {
        promptTitle.setText(title);
        promptBody.setText(body);
        prompt.setVisibility(View.VISIBLE);
        action.setVisibility(button == null ? View.GONE : View.VISIBLE);
        action.setText(button);
        action.setOnClickListener(v -> { if (hasPermission()) openIfReady(); else requestCamera(); });
        controls();
    }

    private void showLastPhoto() {
        if (lastPhoto == null || review != null || exposing) return;
        Uri uri = lastPhoto;
        closeCamera();
        FrameLayout overlay = new FrameLayout(this);
        review = overlay;
        overlay.setBackgroundColor(INK);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(12), dp(16), dp(10));
        overlay.addView(content, new FrameLayout.LayoutParams(-1, -1));
        TextView back = pill("Back to camera");
        content.addView(back, new LinearLayout.LayoutParams(dp(145), dp(48)));
        back.setOnClickListener(v -> closeReview());
        TextView label = text("Loading photo", 16, MUTED, true);
        label.setPadding(0, dp(10), 0, dp(10));
        content.addView(label, new LinearLayout.LayoutParams(-1, -2));
        ImageView image = new ImageView(this);
        image.setBackgroundColor(STAGE);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription("Last photo taken with Still Camera");
        content.addView(image, new LinearLayout.LayoutParams(-1, 0, 1f));
        back.requestFocus();
        controls();
        io.execute(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), uri),
                    (decoder, info, source) -> {
                        int longest = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                        if (longest > 1600) {
                            float scale = 1600f / longest;
                            decoder.setTargetSize(Math.max(1, Math.round(info.getSize().getWidth() * scale)),
                                Math.max(1, Math.round(info.getSize().getHeight() * scale)));
                        }
                    });
            } catch (IOException | RuntimeException unavailable) { /* Display the missing photo state. */ }
            Bitmap decoded = bitmap;
            main.post(() -> {
                if (review != overlay || isDestroyed()) return;
                if (decoded == null) label.setText("This photo is no longer available");
                else { label.setText("Last photo  /  Saved to gallery"); image.setImageBitmap(decoded); }
            });
        });
    }

    private void closeReview() {
        if (review == null) return;
        root.removeView(review);
        review = null;
        openIfReady();
    }

    @Override public void onBackPressed() {
        if (review != null) closeReview(); else super.onBackPressed();
    }

    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (key == KeyEvent.KEYCODE_CAMERA && event.getRepeatCount() == 0 && review == null) {
            capture(); return true;
        }
        return super.onKeyDown(key, event);
    }

    private int dp(float px) { return Math.round(px * getResources().getDisplayMetrics().density); }

    private TextView text(String value, int sp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private TextView pill(String value) {
        TextView view = text(value, 13, PAPER, true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(4), 0, dp(4), 0);
        view.setFocusable(true);
        view.setBackground(shape(PANEL, 14, LINE, 1));
        return view;
    }

    private void setPill(TextView view, boolean active, String label) {
        view.setText(label);
        view.setTextColor(active ? PAPER : DISABLED);
        view.setEnabled(active);
    }

    private GradientDrawable shape(int color, int corners, int outline, int width) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(corners));
        if (width > 0) g.setStroke(dp(width), outline);
        return g;
    }
}
