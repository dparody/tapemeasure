package app.spotmeasure.android;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.google.ar.core.*;
import com.google.ar.core.exceptions.CameraNotAvailableException;
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public final class MeasureActivity extends Activity {
    private static final int CAMERA_REQUEST = 7, PHOTOS_REQUEST = 8;
    private static final int MAX_READINGS = 5;
    private static final int MINT = 0xffa5ffd8;
    private static final int[] MEASUREMENT_COLORS = {MINT, 0xffffd170, 0xff87d9ff, 0xfff7aae1, 0xffc2bdff};
    private final AtomicReference<Step> markRequested = new AtomicReference<>();
    private final AtomicBoolean resetRequested = new AtomicBoolean();
    private final AtomicBoolean cancelMarkRequested = new AtomicBoolean();
    private final AtomicBoolean photoRequested = new AtomicBoolean();
    private final ExecutorService photoIo = Executors.newSingleThreadExecutor();
    private final MeasureRenderer renderer = new MeasureRenderer();
    private GLSurfaceView cameraView;
    private Overlay overlay;
    private TextView status, legend;
    private Button mark, clear, cancelA, photo;
    private Bitmap pendingSave;
    private boolean photoBusy;
    private Session session;
    private boolean started, installRequested, depthEnabled;
    private volatile DisplayState display = DisplayState.starting("", Step.MARK_A);
    private String shownStatus = "", shownLegend = "";
    private Step shownStep = Step.MARK_A;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(0xff111a20);
        getWindow().setNavigationBarColor(0xff111a20);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xff111a20);
        cameraView = new GLSurfaceView(this);
        cameraView.setEGLContextClientVersion(2);
        cameraView.setPreserveEGLContextOnPause(true);
        cameraView.setRenderer(renderer);
        cameraView.onPause();
        root.addView(cameraView);

        overlay = new Overlay();
        root.addView(overlay);
        LinearLayout header = panel();
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label(22, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setText("Spot Measure");
        titleRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        cancelA = button("Cancel A", false);
        cancelA.setVisibility(View.GONE);
        cancelA.setOnClickListener(v -> {
            markRequested.set(null);
            cancelMarkRequested.set(true);
        });
        titleRow.addView(cancelA, new LinearLayout.LayoutParams(dp(94), dp(48)));
        header.addView(titleRow);
        legend = label(15, Color.WHITE);
        legend.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        legend.setPadding(0, dp(6), 0, 0);
        legend.setVisibility(View.GONE);
        header.addView(legend);
        place(root, header, Gravity.TOP);

        LinearLayout controls = panel();
        status = label(15, 0xffe0e8ed);
        status.setText("Starting camera…");
        status.setMinHeight(dp(50));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        controls.addView(status);
        LinearLayout actions = new LinearLayout(this);
        actions.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        clear = button("Clear", false);
        setAvailable(clear, false);
        actions.addView(clear, new LinearLayout.LayoutParams(dp(72), dp(54)));
        clear.setOnClickListener(v -> {
            markRequested.set(null);
            resetRequested.set(true);
        });

        photo = button("Photo", false);
        setAvailable(photo, false);
        LinearLayout.LayoutParams photoParams = new LinearLayout.LayoutParams(dp(72), dp(54));
        photoParams.leftMargin = dp(8);
        actions.addView(photo, photoParams);
        photo.setOnClickListener(v -> {
            if (photoBusy) return;
            photoBusy = true;
            setAvailable(photo, false);
            photoRequested.set(true);
        });

        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1));
        mark = button("Mark A", true);
        setAvailable(mark, false);
        LinearLayout.LayoutParams markParams = new LinearLayout.LayoutParams(dp(96), dp(54));
        markParams.leftMargin = dp(8);
        actions.addView(mark, markParams);
        mark.setOnClickListener(v -> markRequested.set(shownStep));
        controls.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        place(root, controls, Gravity.BOTTOM);
        setContentView(root);
    }

    private void setAvailable(Button button, boolean available) {
        if (button.isEnabled() != available) button.setEnabled(available);
        float alpha = available ? 1f : 0.5f;
        if (button.getAlpha() != alpha) button.setAlpha(alpha);
    }

    @Override protected void onResume() {
        super.onResume();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST);
            return;
        }
        startCamera();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        boolean granted = grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED;
        if (request == PHOTOS_REQUEST && pendingSave != null) {
            Bitmap image = pendingSave;
            pendingSave = null;
            if (granted) writePhoto(image, false);
            else {
                image.recycle();
                Toast.makeText(this, "Storage access is needed to save to Photos.", Toast.LENGTH_SHORT).show();
            }
        } else if (request == CAMERA_REQUEST) {
            if (granted) startCamera();
            else status.setText("Allow camera access in Android Settings to measure.");
        }
    }

    private void startCamera() {
        if (started) return;
        try {
            if (session == null) {
                if (ArCoreApk.getInstance().requestInstall(this, !installRequested)
                        == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installRequested = true;
                    status.setText("Install or update Google Play Services for AR.");
                    return;
                }
                session = new Session(this);
                Config config = new Config(session);
                config.setPlaneFindingMode(Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL);
                depthEnabled = session.isDepthModeSupported(Config.DepthMode.AUTOMATIC);
                if (depthEnabled) {
                    config.setDepthMode(Config.DepthMode.AUTOMATIC);
                }
                session.configure(config);
            }
            session.resume();
            cameraView.queueEvent(renderer::clearSamples);
            started = true;
            cameraView.onResume();
            overlay.invalidate();
        } catch (UnavailableDeviceNotCompatibleException e) {
            status.setText("This phone does not support Google ARCore.");
        } catch (CameraNotAvailableException e) {
            status.setText("Camera unavailable. Close other camera apps and reopen Spot Measure.");
        } catch (Exception e) {
            status.setText("AR could not start. Check Google Play Services for AR and reopen the app.");
            android.util.Log.e("SpotMeasure", "AR startup failed", e);
        }
    }

    @Override protected void onPause() {
        if (started) {
            cameraView.onPause();
            markRequested.set(null);
            photoRequested.set(false);
            photoBusy = false;
            session.pause();
            started = false;
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (session != null) session.close();
        if (pendingSave != null) pendingSave.recycle();
        photoIo.shutdown();
        super.onDestroy();
    }

    private void showPhoto(Bitmap image) {
        photoBusy = false;
        if (isFinishing() || isDestroyed() || !started) {
            if (image != null) image.recycle();
            return;
        }
        if (image == null) {
            Toast.makeText(this, "Photo unavailable. Aim back at the measured scene and retry.", Toast.LENGTH_SHORT).show();
            return;
        }
        ImageView preview = new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setImageBitmap(image);
        preview.setContentDescription("Captured scene and measurements");
        FrameLayout container = new FrameLayout(this);
        container.addView(preview, new FrameLayout.LayoutParams(-1, dp(280)));
        boolean[] chosen = {false};
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Measurement photo")
            .setView(container)
            .setPositiveButton("Save to Photos", (d, which) -> {
                chosen[0] = true;
                preview.setImageDrawable(null);
                savePhoto(image);
            })
            .setNeutralButton("Share", (d, which) -> {
                chosen[0] = true;
                preview.setImageDrawable(null);
                writePhoto(image, true);
            })
            .setNegativeButton("Cancel", null).create();
        dialog.setOnDismissListener(d -> {
            preview.setImageDrawable(null);
            if (!chosen[0]) image.recycle();
        });
        dialog.show();
    }

    private void savePhoto(Bitmap image) {
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingSave = image;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, PHOTOS_REQUEST);
        } else {
            writePhoto(image, false);
        }
    }

    private void writePhoto(Bitmap image, boolean share) {
        photoIo.execute(() -> {
            try {
                if (share) {
                    Intent chooser = CapturePhoto.shareIntent(this, image);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        try {
                            startActivity(chooser);
                        } catch (ActivityNotFoundException e) {
                            Toast.makeText(this, "No app is available to share this photo.", Toast.LENGTH_SHORT).show();
                        }
                    });
                } else {
                    CapturePhoto.saveToPhotos(this, image);
                    runOnUiThread(() -> Toast.makeText(this, "Saved to Photos", Toast.LENGTH_SHORT).show());
                }
            } catch (java.io.IOException | RuntimeException e) {
                android.util.Log.e("SpotMeasure", "Writing the capture failed", e);
                runOnUiThread(() -> Toast.makeText(this,
                    share ? "Could not share the photo." : "Could not save the photo.", Toast.LENGTH_SHORT).show());
            } finally {
                image.recycle();
            }
        });
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private LinearLayout panel() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(16), dp(12), dp(16), dp(12));
        layout.setBackground(shape(0xf11b272f, 20));
        return layout;
    }

    private void place(FrameLayout root, View view, int gravity) {
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-1, -2, gravity);
        params.setMargins(dp(14), dp(12), dp(14), dp(12));
        root.addView(view, params);
    }

    private TextView label(int size, int color) {
        TextView view = new TextView(this);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private Button button(String text, boolean primary) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextSize(13);
        button.setTextColor(primary ? 0xff10291f : Color.WHITE);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33000000),
            shape(primary ? MINT : 0xff354651, 13), null));
        return button;
    }

    private enum Step {
        MARK_A("Mark A"), MARK_B("Mark B");

        final String label;

        Step(String label) {
            this.label = label;
        }
    }

    private static final class Reading {
        final int id, color;
        final String value;
        final Anchor first, second;

        Reading(int id, String value, Anchor first, Anchor second) {
            this.id = id;
            color = MEASUREMENT_COLORS[(id - 1) % MAX_READINGS];
            this.value = value;
            this.first = first;
            this.second = second;
        }
    }

    private static final class ProjectedReading {
        final Reading reading;
        final float[] a, b;

        ProjectedReading(Reading reading, float[] a, float[] b) {
            this.reading = reading;
            this.a = a;
            this.b = b;
        }

        String label() {
            return reading.id + " · " + reading.value;
        }
    }

    private static final class DisplayState {
        final String hint;
        final boolean ready, canCapture;
        final Step step;
        final float[] a;
        final ProjectedReading[] readings;

        DisplayState(String hint, boolean ready, Step step, float[] a,
                     boolean canCapture, ProjectedReading[] readings) {
            this.hint = hint;
            this.ready = ready;
            this.step = step;
            this.a = a;
            this.canCapture = canCapture;
            this.readings = readings;
        }

        static DisplayState starting(String hint, Step step) {
            return new DisplayState(hint, false, step, null, false, new ProjectedReading[0]);
        }
    }

    private final class Overlay extends View {
        private final ScenePainter painter = new ScenePainter();

        Overlay() {
            super(MeasureActivity.this);
        }

        @Override protected void onDraw(Canvas canvas) {
            DisplayState state = display;
            if (started) {
                updateControls(state);
                painter.drawReadings(canvas, state.readings);
                if (state.a != null) {
                    painter.drawDot(canvas, state.a, MINT);
                    painter.drawLabel(canvas, "A", state.a[0], state.a[1] - dp(18), MINT);
                }
            }
            painter.drawCrosshair(canvas, getWidth() / 2f, getHeight() / 2f, started && state.ready);
        }

        private void updateControls(DisplayState state) {
            if (!shownStatus.equals(state.hint)) {
                shownStatus = state.hint;
                status.setText(shownStatus);
            }
            String summary = summarize(state.readings);
            if (!shownLegend.equals(summary)) {
                shownLegend = summary;
                SpannableStringBuilder colored = new SpannableStringBuilder();
                for (ProjectedReading item : state.readings) {
                    if (colored.length() != 0) colored.append("   ");
                    int start = colored.length();
                    colored.append(item.label());
                    colored.setSpan(new ForegroundColorSpan(item.reading.color),
                        start, colored.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                legend.setText(colored);
                legend.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
            }
            if (state.step != shownStep) {
                shownStep = state.step;
                mark.setText(shownStep.label);
            }
            setAvailable(mark, state.ready);
            setAvailable(clear, state.readings.length > 0 || state.step == Step.MARK_B);
            setAvailable(photo, state.canCapture && !photoBusy);
            int cancelVisibility = state.step == Step.MARK_B ? View.VISIBLE : View.GONE;
            if (cancelA.getVisibility() != cancelVisibility) cancelA.setVisibility(cancelVisibility);
        }
    }

    private String summarize(ProjectedReading[] readings) {
        StringBuilder summary = new StringBuilder();
        for (ProjectedReading item : readings) {
            if (summary.length() != 0) summary.append("   ");
            summary.append(item.label());
        }
        return summary.toString();
    }

    private final class ScenePainter {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        void drawReadings(Canvas canvas, ProjectedReading[] readings) {
            for (ProjectedReading item : readings) {
                int color = item.reading.color;
                if (item.a != null && item.b != null) {
                    paint.setStrokeCap(Paint.Cap.ROUND);
                    paint.setColor(0xdd17232a);
                    paint.setStrokeWidth(dp(5));
                    canvas.drawLine(item.a[0], item.a[1], item.b[0], item.b[1], paint);
                    paint.setColor(color);
                    paint.setStrokeWidth(dp(2));
                    canvas.drawLine(item.a[0], item.a[1], item.b[0], item.b[1], paint);
                    drawLabel(canvas, item.label(), (item.a[0] + item.b[0]) / 2f,
                        (item.a[1] + item.b[1]) / 2f - dp(14), color);
                }
                drawDot(canvas, item.a, color);
                drawDot(canvas, item.b, color);
            }
        }

        void drawPhotoLegend(Canvas canvas, ProjectedReading[] readings) {
            float width = canvas.getWidth();
            float cell = (width - dp(28)) / 2f;
            float x = dp(14) + cell / 2f;
            float y = dp(24);
            for (int i = 0; i < readings.length; i++) {
                drawLabel(canvas, readings[i].label(), x + (i % 2) * cell,
                    y + (i / 2) * dp(24), readings[i].reading.color);
            }
        }

        void drawCrosshair(Canvas canvas, float x, float y, boolean ready) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(5));
            paint.setColor(0xff17232a);
            canvas.drawCircle(x, y, dp(15), paint);
            paint.setColor(ready ? MINT : Color.WHITE);
            paint.setStrokeWidth(dp(2));
            canvas.drawCircle(x, y, dp(15), paint);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(x, y, dp(2), paint);
        }

        void drawDot(Canvas canvas, float[] point, int color) {
            if (point == null) return;
            paint.setColor(0xff17232a);
            canvas.drawCircle(point[0], point[1], dp(6), paint);
            paint.setColor(color);
            canvas.drawCircle(point[0], point[1], dp(4), paint);
        }

        void drawLabel(Canvas canvas, String label, float x, float y, int color) {
            if (x < 0 || x > canvas.getWidth() || y < 0 || y > canvas.getHeight()) return;
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextSize(dp(13));
            float half = paint.measureText(label) / 2 + dp(8);
            float cx = Math.max(half + dp(2), Math.min(canvas.getWidth() - half - dp(2), x));
            paint.setColor(0xee17232a);
            canvas.drawRoundRect(cx - half, y - dp(10), cx + half, y + dp(10), dp(7), dp(7), paint);
            paint.setColor(color);
            canvas.drawText(label, cx, y - (paint.ascent() + paint.descent()) / 2, paint);
        }
    }

    private final class MeasureRenderer implements GLSurfaceView.Renderer {
        private final CameraBackground background = new CameraBackground();
        private final float[] view = new float[16], projection = new float[16], vp = new float[16];
        private final float[] point = new float[4], clip = new float[4];
        private final StableSamples samples = new StableSamples();
        private final ArrayDeque<Reading> readings = new ArrayDeque<>(MAX_READINGS);
        private int nextReading = 1;
        private Anchor a;
        private long lastTargetTime;
        private StableSamples.Sample lastTarget;
        private float[] lastTargetCameraPosition;
        private boolean approximateA;
        private int width, height, texture, lastRotation = -1;
        private boolean geometryDirty;

        @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
            GLES20.glClearColor(0.07f, 0.1f, 0.13f, 1);
            texture = background.create();
        }

        @Override public void onSurfaceChanged(GL10 gl, int w, int h) {
            width = w;
            height = h;
            GLES20.glViewport(0, 0, w, h);
            geometryDirty = true;
        }

        @Override public void onDrawFrame(GL10 gl) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            if (session == null || width == 0 || height == 0) return;
            if (resetRequested.getAndSet(false)) resetMeasurement();
            if (cancelMarkRequested.getAndSet(false)) cancelPendingMark();
            Step capture = markRequested.getAndSet(null);
            int rotation = getWindowManager().getDefaultDisplay().getRotation();
            try {
                if (geometryDirty || rotation != lastRotation) {
                    session.setDisplayGeometry(rotation, width, height);
                    lastRotation = rotation;
                    geometryDirty = false;
                    clearSamples();
                }
                session.setCameraTextureName(texture);
                Frame frame = session.update();
                background.draw(frame);
                DisplayState state = updateMeasurement(frame, capture);
                publish(state);
                if (photoRequested.getAndSet(false)) takePhoto(state);
            } catch (CameraNotAvailableException e) {
                publish(new DisplayState("Camera unavailable. Reopen Spot Measure.", false,
                    step(), null, false, projectReadings(false)));
                if (photoRequested.getAndSet(false)) runOnUiThread(() -> showPhoto(null));
            }
        }

        private void resetMeasurement() {
            while (!readings.isEmpty()) release(readings.removeFirst());
            nextReading = 1;
            cancelPendingMark();
        }

        private void cancelPendingMark() {
            if (a != null) a.detach();
            a = null;
            approximateA = false;
            clearSamples();
        }

        private void release(Reading reading) {
            reading.first.detach();
            reading.second.detach();
        }

        private void remember(Anchor first, Anchor second, boolean approximate) {
            // ARCore updates both anchors in the same metric frame, including when the phone moves or turns.
            float distance = MeasurementGeometry.distance(positionOf(first), positionOf(second));
            String value = (approximate ? "≈ " : "") + formatDistance(distance);
            readings.addLast(new Reading(nextReading++, value, first, second));
            if (readings.size() > MAX_READINGS) release(readings.removeFirst());
        }

        private void clearSamples() {
            samples.clear();
            lastTarget = null;
            lastTargetCameraPosition = null;
            lastTargetTime = 0;
        }

        private Step step() {
            return a == null ? Step.MARK_A : Step.MARK_B;
        }

        private DisplayState updateMeasurement(Frame frame, Step capture) {
            Camera camera = frame.getCamera();
            if (stateOf(a) == TrackingState.STOPPED) {
                cancelPendingMark();
                capture = null;
            }
            Step step = step();
            boolean cameraTracking = camera.getTrackingState() == TrackingState.TRACKING;
            if (!cameraTracking) {
                clearSamples();
                return new DisplayState(trackingHint(camera), false, step, null,
                    false, projectReadings(false));
            }
            camera.getViewMatrix(view, 0);
            camera.getProjectionMatrix(projection, 0, 0.05f, 100f);
            Matrix.multiplyMM(vp, 0, projection, 0, view, 0);
            long time = frame.getTimestamp();
            boolean canCapture = time > 0 && !readings.isEmpty();
            if (stateOf(a) == TrackingState.PAUSED) {
                clearSamples();
                return new DisplayState("Aim back at the first mark to resume.", false, step, null,
                    canCapture, projectReadings(true));
            }

            StableSamples.Sample target = null;
            if (time > 0) {
                float[] cameraPosition = camera.getPose().getTranslation();
                target = samples.add(time, sampleTarget(frame));
                if (target != null) {
                    lastTarget = target;
                    lastTargetCameraPosition = cameraPosition;
                    lastTargetTime = time;
                } else if (lastTarget != null && time - lastTargetTime <= 100_000_000L
                        && MeasurementGeometry.distance(lastTargetCameraPosition, cameraPosition) <= 0.02f
                        && nearCrosshair(lastTarget.position, dp(5))) {
                    // Reuse a hit briefly only if the phone and the crosshair have stayed close.
                    target = lastTarget;
                }
            }
            boolean saveFailed = false;
            boolean finished = false;
            if (capture == step && target != null) {
                try {
                    accept(step, target);
                    finished = step == Step.MARK_B;
                    step = step();
                } catch (com.google.ar.core.exceptions.NotTrackingException
                         | com.google.ar.core.exceptions.ResourceExhaustedException e) {
                    saveFailed = true;
                }
                clearSamples();
                target = null;
            }
            String hint = saveFailed ? "Could not save the mark. Aim and try again."
                : finished ? "Measurement added. Aim at the next point A." : hint(step, target);
            return new DisplayState(hint, target != null, step, screenPoint(positionOf(a)),
                canCapture || finished, projectReadings(true));
        }

        private ProjectedReading[] projectReadings(boolean cameraTracking) {
            ProjectedReading[] projected = new ProjectedReading[readings.size()];
            int index = 0;
            for (Reading reading : readings) {
                float[] first = null, second = null;
                if (cameraTracking) {
                    if (stateOf(reading.first) == TrackingState.TRACKING) first = screenPoint(positionOf(reading.first));
                    if (stateOf(reading.second) == TrackingState.TRACKING) second = screenPoint(positionOf(reading.second));
                }
                projected[index++] = new ProjectedReading(reading, first, second);
            }
            return projected;
        }

        private void takePhoto(DisplayState state) {
            Bitmap image = null;
            try {
                if (state.canCapture) {
                    image = CapturePhoto.readCameraFrame(width, height);
                    Canvas composition = new Canvas(image);
                    ScenePainter painter = new ScenePainter();
                    painter.drawReadings(composition, state.readings);
                    painter.drawPhotoLegend(composition, state.readings);
                }
            } catch (RuntimeException e) {
                android.util.Log.e("SpotMeasure", "Capturing the scene failed", e);
                if (image != null) image.recycle();
                image = null;
            }
            Bitmap captured = image;
            runOnUiThread(() -> showPhoto(captured));
        }

        private String hint(Step step, StableSamples.Sample target) {
            if (target == null) return "Aim at the point and move the phone slowly until the crosshair turns green.";
            return (target.approximate ? "Estimated point. " : "") + "Tap " + step.label + ".";
        }

        private String trackingHint(Camera camera) {
            switch (camera.getTrackingFailureReason()) {
                case INSUFFICIENT_LIGHT: return "Tracking paused. Add light to the scene.";
                case EXCESSIVE_MOTION: return "Tracking paused. Slow down and hold the phone steady.";
                case INSUFFICIENT_FEATURES: return "Tracking paused. Include visible texture or edges in the frame.";
                default: return "Tracking paused. Aim back at the measured area.";
            }
        }

        private StableSamples.Sample sampleTarget(Frame frame) {
            SurfaceHits hits = new SurfaceHits();
            for (HitResult hit : frame.hitTest(width / 2f, height / 2f)) {
                Trackable trackable = hit.getTrackable();
                if (trackable.getTrackingState() != TrackingState.TRACKING
                        || hit.getDistance() < 0.1f || hit.getDistance() > 8f) continue;
                if (trackable instanceof DepthPoint) {
                    if (hits.depth == null) hits.depth = hit;
                    if (hits.plane != null) break;
                } else if (trackable instanceof Plane) {
                    Plane plane = (Plane) trackable;
                    if (plane.isPoseInPolygon(hit.getHitPose())) {
                        if (hits.plane == null) hits.plane = hit;
                        if (hits.depth != null || !depthEnabled) break;
                    } else if (hits.extentPlane == null && plane.isPoseInExtents(hit.getHitPose())) {
                        hits.extentPlane = hit;
                    }
                } else if (trackable instanceof Point && hits.feature == null
                        && nearCrosshair(hit.getHitPose().getTranslation(), dp(12))) {
                    hits.feature = hit;
                }
            }
            HitResult hit = hits.preferred();
            if (hit != null) return new StableSamples.Sample(hit.getHitPose().getTranslation(), hit == hits.extentPlane);
            return hits.feature == null ? null
                : new StableSamples.Sample(hits.feature.getHitPose().getTranslation(), true);
        }

        private boolean nearCrosshair(float[] position, float radius) {
            float[] screen = screenPoint(position);
            return screen != null && Math.hypot(screen[0] - width / 2f, screen[1] - height / 2f) <= radius;
        }

        private void accept(Step step, StableSamples.Sample target) {
            Anchor anchor = session.createAnchor(translation(target.position));
            if (step == Step.MARK_A) {
                a = anchor;
                approximateA = target.approximate;
            } else {
                remember(a, anchor, approximateA || target.approximate);
                a = null;
                approximateA = false;
            }
        }

        private float[] screenPoint(float[] world) {
            if (world == null) return null;
            System.arraycopy(world, 0, point, 0, 3);
            point[3] = 1f;
            Matrix.multiplyMV(clip, 0, vp, 0, point, 0);
            if (clip[3] <= 0) return null;
            return new float[]{(1f + clip[0] / clip[3]) * width / 2f,
                (1f - clip[1] / clip[3]) * height / 2f};
        }
    }

    private static final class SurfaceHits {
        HitResult plane, extentPlane, depth, feature;

        HitResult preferred() {
            if (plane == null) return depth != null ? depth : extentPlane;
            if (depth == null) return plane;
            // Prefer the detected plane unless depth indicates a foreground object.
            return depth.getDistance() + 0.035f < plane.getDistance() ? depth : plane;
        }
    }

    private static TrackingState stateOf(Anchor anchor) {
        return anchor == null ? TrackingState.TRACKING : anchor.getTrackingState();
    }

    private static float[] positionOf(Anchor anchor) {
        return anchor == null ? null : anchor.getPose().getTranslation();
    }

    private static Pose translation(float[] position) {
        return Pose.makeTranslation(position[0], position[1], position[2]);
    }

    private void publish(DisplayState state) {
        display = state;
        overlay.postInvalidateOnAnimation();
    }

    private static String formatDistance(float distance) {
        return distance < 1 ? String.format(Locale.getDefault(), "%.1f cm", distance * 100)
            : String.format(Locale.getDefault(), "%.2f m", distance);
    }
}
