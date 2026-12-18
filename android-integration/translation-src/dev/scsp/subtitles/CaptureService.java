package dev.scsp.subtitles;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.input.InputManager;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.Surface;
import android.view.WindowManager;
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CaptureService extends Service {
    static final String EXTRA_CONSENT = "projectionConsent";
    private static final String STOP = "dev.scsp.subtitles.STOP";
    private static final String TAG = "SCSP";
    private static final String CAPTURE_ONLY_TAG = "SCSPCaptureOnly";
    private static final String OCR_ONLY_TAG = "SCSPOcrOnly";
    private static final String SCAN_TRACE_TAG = "SCSPScan";
    private static final String CHANNEL = "story_subtitles";
    private static final int NOTIFICATION_ID = 1;
    private static final int SAMPLE_MS = 125;
    private static final int STORY_SAMPLE_MS = 48;
    private static final int STORY_STABLE_MS = 42;
    private static final int STORY_GAP_MS = 4200;
    private static final int SCAN_GAP_MS = 1150;
    private static final int COVERED_REFRESH_MS = 2500;
    private static final int MOTION_HOLD_MS = 700;
    private static final int MOTION_REFRESH_MS = 8000;
    private static final int HOME_SCAN_GAP_MS = 4700;
    private static final int GRID_COLUMNS = 64;
    private static final int GRID_ROWS = 36;
    private static final int TILE_COLUMNS = 8;
    private static final int TILE_ROWS = 6;
    private static final int MODE_POLL_MS = 1000;
    private static volatile boolean running;

    private enum CaptureMode {
        CAPTURE, RECOGNITION, FULL
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ocrExecutor = Executors.newSingleThreadExecutor();
    private final int[] sampled = new int[GRID_COLUMNS * GRID_ROWS];
    private final int[] reference = new int[GRID_COLUMNS * GRID_ROWS];
    private final int[] previousSample = new int[GRID_COLUMNS * GRID_ROWS];
    private final boolean[] covered = new boolean[GRID_COLUMNS * GRID_ROWS];
    private final boolean[] previousCovered = new boolean[GRID_COLUMNS * GRID_ROWS];
    private final int[] changedTiles = new int[GRID_COLUMNS / TILE_COLUMNS * (GRID_ROWS / TILE_ROWS)];
    private final int[] stepTiles = new int[changedTiles.length];
    private final long[] tileLastMovedAt = new long[changedTiles.length];
    private final long[] movingUntil = new long[changedTiles.length];
    private final StoryRegion storyRegion = new StoryRegion();
    private int[] storyPanelSource;
    private int storyPanelToken;
    private volatile StoryPanel displayedPanel;
    private volatile StoryPanel precedingPanel;
    private final Runnable recognizeStory = this::scheduleStory;
    private final Runnable scanStoryGap = this::requestStoryGapSnapshot;
    private final Runnable sampleLatest = this::sampleLatest;
    private final Runnable refreshCovered = this::requestCoveredRefresh;
    private final Runnable snapshotTimeout = this::cancelSnapshot;
    private final Runnable pollCaptureMode = this::updateCaptureMode;

    private HandlerThread captureThread;
    private Handler capture;
    private DisplayManager displays;
    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader reader;
    private boolean listenerRegistered;
    private int width;
    private int height;
    private int density;
    private int rotation = -1;
    private int projectedWidth;
    private int projectedHeight;
    private boolean engineReady;
    private boolean engineLoadStarted;
    private volatile CaptureMode mode;
    private boolean scanBusy;
    private boolean samplePending;
    private boolean haveReference;
    private boolean havePreviousSample;
    private boolean storyActive;
    private boolean storyBlank;
    private long storyChangedAt;
    private long storySubmitted = -1;
    private long cachedSpeakerVersion;
    private String cachedSpeaker = "";
    private volatile boolean snapshotRequested;
    private boolean newScene;
    private volatile int snapshotToken;
    private long cleanAfterNanos;
    private Point captureMarker;
    private final Rect overlayViewport = new Rect();
    private long nextSampleAt;
    private long nextScanAt;
    private long nextMotionScanAt;
    private long nextHomeScanAt;
    private HomeNavigation homeNavigation;
    private ByteBuffer packedFrame;
    private List<ScreenTranslator.Label> labels = Collections.emptyList();
    private List<LabelReference> labelReferences = Collections.emptyList();
    private volatile long generation;
    private volatile boolean ending;

    // Engines are used only by the OCR executor. The overlay belongs to the main thread.
    private StoryEngine engine;
    private ScreenTranslator translator;
    private WindowManager overlayWindows;
    private ScreenOverlay overlay;
    private volatile boolean overlayAttached;

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {}

        @Override
        public void onDisplayRemoved(int displayId) {}

        @Override
        public void onDisplayChanged(int displayId) {
            if (displayId == Display.DEFAULT_DISPLAY && !ending) {
                refreshDisplay();
            }
        }
    };

    private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            Log.i(TAG, "Screen sharing ended");
            main.post(CaptureService.this::stopSelf);
        }

        @Override
        public void onCapturedContentResize(int newWidth, int newHeight) {
            projectedWidth = newWidth;
            projectedHeight = newHeight;
            if (!ending) {
                refreshDisplay();
            }
        }
    };

    static boolean isRunning() {
        return running;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) {
            return START_NOT_STICKY;
        }
        Intent consent = Build.VERSION.SDK_INT >= 33
                ? intent.getParcelableExtra(EXTRA_CONSENT, Intent.class)
                : intent.getParcelableExtra(EXTRA_CONSENT);
        if (consent == null || !Settings.canDrawOverlays(this)) {
            fail("请先允许悬浮窗和屏幕共享", null);
            return START_NOT_STICKY;
        }
        try {
            Notification notification = notification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (RuntimeException error) {
            fail("无法启动屏幕共享服务", error);
            return START_NOT_STICKY;
        }
        running = true;
        displays = getSystemService(DisplayManager.class);
        captureThread = new HandlerThread("subtitle-capture");
        captureThread.start();
        capture = new Handler(captureThread.getLooper());
        capture.post(() -> {
            updateCaptureMode();
            startProjection(consent);
        });
        return START_NOT_STICKY;
    }

    private void updateCaptureMode() {
        if (ending) {
            return;
        }
        CaptureMode selected = Log.isLoggable(CAPTURE_ONLY_TAG, Log.DEBUG) ? CaptureMode.CAPTURE
                : Log.isLoggable(OCR_ONLY_TAG, Log.DEBUG) ? CaptureMode.RECOGNITION
                : CaptureMode.FULL;
        if (mode != selected) {
            if (mode != null) {
                resetScreen();
            }
            mode = selected;
            Log.i(TAG, "Capture mode: " + mode.name().toLowerCase(Locale.ROOT));
            if (mode != CaptureMode.CAPTURE && !engineLoadStarted) {
                loadEngines();
            }
            sampleLatest();
        }
        capture.postDelayed(pollCaptureMode, MODE_POLL_MS);
    }

    private void loadEngines() {
        engineLoadStarted = true;
        ocrExecutor.execute(() -> {
            if (ending) {
                return;
            }
            try {
                long began = SystemClock.elapsedRealtime();
                engine = new StoryEngine(this);
                translator = new ScreenTranslator(this, engine);
                Log.i(TAG, "Engine ready in " + (SystemClock.elapsedRealtime() - began) + " ms");
                capture.post(() -> {
                    engineReady = true;
                    sampleLatest();
                });
            } catch (Exception | LinkageError error) {
                fail("无法加载字幕识别模型", error);
            }
        });
    }

    private Notification notification() {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, "剧情字幕", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, CaptureService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("游戏翻译正在识别")
                .setContentText("译文会显示在识别到的文字位置")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(
                                "android", android.R.drawable.ic_menu_close_clear_cancel),
                        "停止字幕", stop).build())
                .setOngoing(true)
                .build();
    }

    private void startProjection(Intent consent) {
        if (ending) {
            return;
        }
        try {
            MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
            projection = manager.getMediaProjection(Activity.RESULT_OK, consent);
            if (projection == null) {
                throw new IllegalStateException("Missing projection");
            }
            projection.registerCallback(projectionCallback, capture);
            displays.registerDisplayListener(displayListener, capture);
            listenerRegistered = true;
            refreshDisplay();
        } catch (RuntimeException error) {
            fail("无法开始屏幕共享，请重新启动字幕", error);
        }
    }

    @SuppressWarnings("deprecation")
    private void refreshDisplay() {
        Display display = displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            fail("无法读取屏幕尺寸", null);
            return;
        }
        DisplayMetrics metrics = new DisplayMetrics();
        display.getRealMetrics(metrics);
        int newRotation = display.getRotation();
        int newWidth = metrics.widthPixels;
        int newHeight = metrics.heightPixels;
        // Some emulator builds report the previous activity's axis order during
        // the app-to-game transition. Keep the logical size and apply the display rotation.
        Display.Mode displayMode = display.getMode();
        boolean quarterTurn = newRotation == Surface.ROTATION_90 || newRotation == Surface.ROTATION_270;
        boolean landscape = (displayMode.getPhysicalWidth() > displayMode.getPhysicalHeight()) ^ quarterTurn;
        if (displayMode.getPhysicalWidth() != displayMode.getPhysicalHeight()
                && landscape != (newWidth > newHeight)) {
            newWidth = metrics.heightPixels;
            newHeight = metrics.widthPixels;
        }
        boolean fullDisplay = projectedWidth == 0
                || (projectedWidth == newWidth && projectedHeight == newHeight);
        if (!fullDisplay) {
            resetScreen();
            return;
        }
        if (width == newWidth && height == newHeight && density == metrics.densityDpi
                && rotation == newRotation) {
            return;
        }
        resetScreen();
        rotation = newRotation;
        width = newWidth;
        height = newHeight;
        density = metrics.densityDpi;
        ImageReader replacement = null;
        try {
            replacement = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            replacement.setOnImageAvailableListener(this::onImage, capture);
            if (virtualDisplay == null) {
                virtualDisplay = projection.createVirtualDisplay("SCSP subtitles", width, height,
                        density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        replacement.getSurface(), null, capture);
                if (virtualDisplay == null) {
                    throw new IllegalStateException("Missing virtual display");
                }
            } else {
                virtualDisplay.setSurface(null);
                virtualDisplay.resize(width, height, density);
                virtualDisplay.setSurface(replacement.getSurface());
            }
            if (reader != null) {
                reader.close();
            }
            reader = replacement;
            Log.i(TAG, "Capture " + width + "x" + height + " rotation=" + rotation);
        } catch (RuntimeException error) {
            if (replacement != null) {
                replacement.close();
            }
            fail("无法读取共享画面", error);
        }
    }

    private void onImage(ImageReader source) {
        if (ending || source == null || source != reader || (!engineReady && mode != CaptureMode.CAPTURE)) {
            return;
        }
        if (snapshotRequested && cleanAfterNanos == 0) {
            // Do not drain the only blank frame on a static display before the
            // overlay callback acknowledges its draw.
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!snapshotRequested && now < nextSampleAt) {
            if (!samplePending) {
                samplePending = true;
                capture.postDelayed(sampleLatest, nextSampleAt - now);
            }
            return;
        }
        if (samplePending) {
            capture.removeCallbacks(sampleLatest);
            samplePending = false;
        }
        try (Image image = source.acquireLatestImage()) {
            if (image == null || image.getWidth() != width || image.getHeight() != height
                    || (projectedWidth != 0 && (projectedWidth != width || projectedHeight != height))) {
                return;
            }
            if (mode == CaptureMode.CAPTURE) {
                nextSampleAt = now + SAMPLE_MS;
                return;
            }
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer pixels = plane.getBuffer().order(ByteOrder.BIG_ENDIAN);
            if (plane.getPixelStride() != 4 || !image.getCropRect().contains(0, 0, width, height)
                    || (long) (height - 1) * plane.getRowStride() + (long) width * 4 > pixels.limit()) {
                return;
            }
            if (snapshotRequested) {
                if (cleanAfterNanos != 0 && image.getTimestamp() >= cleanAfterNanos
                        && (captureMarker == null
                        || ScreenOverlay.hasCaptureMarker(pixels, plane.getRowStride(), width, height,
                                snapshotToken, captureMarker))) {
                    submitSnapshot(pixels, plane.getRowStride(), now);
                }
                return;
            }
            nextSampleAt = now + SAMPLE_MS;
            if (sampleStory(pixels, plane.getRowStride(), now)) {
                nextSampleAt = now + STORY_SAMPLE_MS;
                return;
            }
            boolean navigationChanged = homeNavigation != null
                    && !homeNavigation.matches(pixels, plane.getRowStride(), width, height);
            if (navigationChanged) {
                homeNavigation = null;
            }
            if (!haveReference && !scanBusy) {
                if (overlayAttached) {
                    requestSnapshot();
                } else {
                    submitSnapshot(pixels, plane.getRowStride(), now);
                }
                return;
            }
            readScene(pixels, plane.getRowStride());
            int sceneChange = sceneChange(now, true);
            if ((sceneChange == 2 || navigationChanged) && !newScene) {
                newScene = true;
                homeNavigation = null;
                generation++;
                setLabels(Collections.emptyList(), Collections.emptyList());
                long id = generation;
                main.post(() -> {
                    if (id == generation) {
                        removeOverlay();
                    }
                });
            }
            if (!scanBusy && (newScene || (now >= nextScanAt && sceneChange != 0
                    && (homeNavigation == null || now >= nextHomeScanAt)))) {
                if (!overlayAttached && labels.isEmpty()) {
                    submitSnapshot(pixels, plane.getRowStride(), now);
                } else {
                    requestSnapshot();
                }
            }
        } catch (RuntimeException error) {
            fail("读取共享画面时发生错误", error);
        }
    }

    private void sampleLatest() {
        samplePending = false;
        onImage(reader);
    }

    private boolean sampleStory(ByteBuffer pixels, int stride, long now) {
        StoryPanel visible = panelInFrame(pixels, stride);
        switch (storyRegion.sample(pixels, stride, width, height, visible)) {
            case CHANGED:
                if (!storyActive) {
                    clearMotion();
                    homeNavigation = null;
                }
                storyActive = true;
                storyBlank = false;
                capture.removeCallbacks(scanStoryGap);
                storyChangedAt = now;
                clearStoryOverlay(visible != null);
                storyPanelSource = StoryPanel.readSource(pixels, stride, StoryPanel.bounds(width, height), visible);
                capture.postDelayed(recognizeStory, STORY_STABLE_MS);
                return true;
            case UNCHANGED:
                return true;
            case EMPTY:
                if (!storyBlank) {
                    storyBlank = true;
                    storyChangedAt = now;
                    clearStoryOverlay(false);
                    capture.postDelayed(scanStoryGap, STORY_GAP_MS);
                }
                return true;
            case OUTSIDE:
                if (storyActive) {
                    storyActive = false;
                    storyBlank = false;
                    capture.removeCallbacks(scanStoryGap);
                    haveReference = false;
                    clearStoryOverlay(false);
                }
                return false;
            default:
                throw new AssertionError();
        }
    }

    private StoryPanel panelInFrame(ByteBuffer pixels, int stride) {
        StoryPanel active = displayedPanel;
        if (active != null && active.isInFrame(pixels, stride, width, height)) return active;
        StoryPanel preceding = precedingPanel;
        return preceding != null && preceding.isInFrame(pixels, stride, width, height)
                ? preceding : null;
    }

    private void requestStoryGapSnapshot() {
        if (storyActive && storyBlank && !scanBusy) {
            newScene = true;
            requestSnapshot();
        }
    }

    private void resumeRecognition() {
        if (mode == CaptureMode.CAPTURE) {
            return;
        }
        if (!storyActive) {
            requestSnapshot();
        } else if (!storyBlank) {
            scheduleStory();
        } else if (SystemClock.elapsedRealtime() >= storyChangedAt + STORY_GAP_MS) {
            requestStoryGapSnapshot();
        }
    }

    private void clearStoryOverlay(boolean retainPanel) {
        long id = ++generation;
        capture.removeCallbacks(refreshCovered);
        capture.removeCallbacks(recognizeStory);
        setLabels(Collections.emptyList(), Collections.emptyList());
        if (!retainPanel) {
            storyPanelSource = null;
            main.post(() -> {
                if (id == generation) removeOverlay();
            });
        }
    }

    private void scheduleStory() {
        if (ending || !storyActive || storyBlank || scanBusy || snapshotRequested
                || storySubmitted == generation) {
            return;
        }
        long wait = storyChangedAt + STORY_STABLE_MS - SystemClock.elapsedRealtime();
        if (wait > 0) {
            capture.removeCallbacks(recognizeStory);
            capture.postDelayed(recognizeStory, wait);
            return;
        }
        long id = generation;
        long changedAt = storyChangedAt;
        Bitmap first = storyRegion.firstCrop();
        Bitmap second = storyRegion.secondCrop();
        storySubmitted = id;
        scanBusy = true;
        ocrExecutor.execute(() -> {
            String translated = "";
            try {
                if (!ending && id == generation) {
                    long began = SystemClock.elapsedRealtime();
                    translated = engine.translate(first, second);
                    Log.i(TAG, "Story OCR " + (SystemClock.elapsedRealtime() - began)
                            + " ms, elapsed " + (SystemClock.elapsedRealtime() - changedAt)
                            + " ms, matched=" + !translated.isEmpty());
                }
            } catch (Exception | LinkageError error) {
                Log.w(TAG, "Story recognition failed", error);
            } finally {
                first.recycle();
                second.recycle();
                String result = translated;
                capture.post(() -> completeStory(id, result));
            }
        });
    }

    private void completeStory(long id, String result) {
        scanBusy = false;
        if (ending) {
            return;
        }
        if (id != generation) {
            resumeRecognition();
            return;
        }
        if (result.isEmpty()) {
            newScene = true;
            requestSnapshot();
            return;
        }
        long speakerVersion = storyRegion.speakerVersion();
        presentStory(id, result, speakerVersion == cachedSpeakerVersion ? cachedSpeaker : "");
        if (speakerVersion != 0 && speakerVersion != cachedSpeakerVersion) {
            recognizeSpeaker(id, speakerVersion, result);
        }
    }

    private void recognizeSpeaker(long id, long speakerVersion, String dialogue) {
        Bitmap crop = storyRegion.speakerCrop();
        ocrExecutor.execute(() -> {
            try {
                if (!ending && id == generation) {
                    String speaker = engine.lookupSpeaker(engine.readText(crop));
                    capture.post(() -> {
                        if (!ending && speakerVersion == storyRegion.speakerVersion()) {
                            cachedSpeakerVersion = speakerVersion;
                            cachedSpeaker = speaker;
                            if (id == generation && !speaker.isEmpty()) {
                                presentStory(id, dialogue, speaker);
                            }
                        }
                    });
                }
            } catch (RuntimeException | LinkageError error) {
                Log.w(TAG, "Speaker recognition failed", error);
            } finally {
                crop.recycle();
            }
        });
    }

    private void presentStory(long id, String story, String speaker) {
        if (mode != CaptureMode.FULL || storyPanelSource == null) return;
        int screenWidth = width, screenHeight = height;
        Rect bounds = StoryPanel.bounds(screenWidth, screenHeight);
        StoryPanel panel = StoryPanel.draw(bounds, storyPanelSource, story, speaker, windowOpacity(),
                ++storyPanelToken);
        List<ScreenTranslator.Label> subtitle = Collections.singletonList(new ScreenTranslator.Label(bounds, "", story));
        setLabels(subtitle, Collections.emptyList());
        main.post(() -> {
            if (!ending && id == generation) {
                showOverlay(screenWidth, screenHeight, subtitle, panel);
            }
        });
    }

    private void readScene(ByteBuffer pixels, int stride) {
        for (int row = 0; row < GRID_ROWS; row++) {
            int y = (row * 2 + 1) * height / (2 * GRID_ROWS);
            for (int col = 0; col < GRID_COLUMNS; col++) {
                int x = (col * 2 + 1) * width / (2 * GRID_COLUMNS);
                sampled[row * GRID_COLUMNS + col] = pixels.getInt(y * stride + x * 4);
            }
        }
    }

    private static boolean different(int a, int b) {
        // The buffer contains RGBA, with alpha in the last byte.
        return Math.abs(((a >>> 24) & 255) - ((b >>> 24) & 255))
                + Math.abs(((a >>> 16) & 255) - ((b >>> 16) & 255))
                + Math.abs(((a >>> 8) & 255) - ((b >>> 8) & 255)) >= 96;
    }

    private int sceneChange(long now, boolean observeMotion) {
        int changed = 0;
        int stepChanged = 0;
        int compared = 0;
        boolean tileChanged = false;
        int animatedChanged = 0;
        boolean animatedTileChanged = false;
        Arrays.fill(changedTiles, 0);
        if (observeMotion) {
            Arrays.fill(stepTiles, 0);
        }
        for (int row = 0; row < GRID_ROWS; row++) {
            int tileRow = row / TILE_ROWS * (GRID_COLUMNS / TILE_COLUMNS);
            for (int col = 0; col < GRID_COLUMNS; col++) {
                int i = row * GRID_COLUMNS + col;
                if (!covered[i]) {
                    compared++;
                    int tile = tileRow + col / TILE_COLUMNS;
                    if (different(sampled[i], reference[i])) {
                        if (movingUntil[tile] > now) {
                            animatedChanged++;
                            animatedTileChanged |= ++changedTiles[tile] >= 10;
                        } else {
                            changed++;
                            tileChanged |= ++changedTiles[tile] >= 10;
                        }
                    }
                    if (observeMotion && havePreviousSample && !previousCovered[i]
                            && different(sampled[i], previousSample[i])) {
                        stepChanged++;
                        stepTiles[tile]++;
                    }
                }
            }
        }
        // A broad change between consecutive samples can be a cut even if the old
        // screen contained animations. Learn repeated local motion after this check.
        boolean cut = compared != 0
                && (stepChanged * 100 >= compared * 40 || changed * 100 >= compared * 40);
        if (observeMotion) {
            if (cut) {
                clearMotion();
            } else {
                for (int tile = 0; tile < stepTiles.length; tile++) {
                    if (stepTiles[tile] >= 2) {
                        if (tileLastMovedAt[tile] != 0 && now - tileLastMovedAt[tile] <= MOTION_HOLD_MS) {
                            movingUntil[tile] = now + MOTION_HOLD_MS;
                        }
                        tileLastMovedAt[tile] = now;
                    }
                }
            }
            System.arraycopy(sampled, 0, previousSample, 0, sampled.length);
            System.arraycopy(covered, 0, previousCovered, 0, covered.length);
            havePreviousSample = true;
        }
        if (compared == 0) {
            return 0;
        }
        if (cut) {
            return 2;
        }
        return tileChanged || changed * 100 >= compared * 12
                || (now >= nextMotionScanAt && (animatedTileChanged || animatedChanged * 100 >= compared * 12))
                ? 1 : 0;
    }

    private void clearMotion() {
        Arrays.fill(tileLastMovedAt, 0);
        Arrays.fill(movingUntil, 0);
        havePreviousSample = false;
    }

    private void requestSnapshot() {
        if (ending || !engineReady || mode == CaptureMode.CAPTURE
                || scanBusy || snapshotRequested || reader == null) {
            return;
        }
        capture.removeCallbacks(refreshCovered);
        snapshotRequested = true;
        cleanAfterNanos = 0;
        captureMarker = null;
        int token = ++snapshotToken;
        if (overlayAttached) {
            // Release layers buffered before requesting the transparent redraw.
            try (Image ignored = reader.acquireLatestImage()) {
                // Acquiring the latest image also drops any earlier queued image.
            }
        }
        capture.postDelayed(snapshotTimeout, 250);
        main.post(() -> {
            if (ending || !snapshotRequested || token != snapshotToken) {
                return;
            }
            ScreenOverlay current = overlay;
            if (current == null) {
                capture.post(() -> acceptCleanFrames(token, 1, null));
            } else {
                long blankAt = System.nanoTime();
                Point marker = current.setCaptureMarker(token);
                capture.post(() -> acceptCleanFrames(token, blankAt, marker));
            }
        });
    }

    private void requestCoveredRefresh() {
        long wait = nextHomeScanAt - SystemClock.elapsedRealtime();
        if (homeNavigation != null && wait > 0) {
            capture.postDelayed(refreshCovered, wait);
        } else {
            requestSnapshot();
        }
    }

    private void acceptCleanFrames(int token, long afterNanos, Point marker) {
        if (snapshotRequested && snapshotToken == token) {
            cleanAfterNanos = afterNanos;
            captureMarker = marker;
            sampleLatest();
        }
    }

    private void cancelSnapshot() {
        if (!snapshotRequested) {
            return;
        }
        finishSnapshotRequest();
        nextScanAt = SystemClock.elapsedRealtime() + SCAN_GAP_MS;
        if ((!storyActive && !labels.isEmpty()) || newScene) {
            capture.postDelayed(refreshCovered, COVERED_REFRESH_MS);
        }
    }

    private void finishSnapshotRequest() {
        snapshotRequested = false;
        capture.removeCallbacks(snapshotTimeout);
        int token = snapshotToken;
        main.post(() -> {
            if (overlay != null && token == snapshotToken) {
                overlay.clearCaptureMarker();
            }
        });
    }

    private void submitSnapshot(ByteBuffer pixels, int stride, long now) {
        readScene(pixels, stride);
        String reason = !haveReference ? "initial" : newScene ? "scene" : "visible change";
        if (snapshotRequested && haveReference && !newScene && sceneChange(now, false) == 0) {
            if (!coveredSourceChanged(pixels, stride)) {
                finishSnapshotRequest();
                capture.postDelayed(refreshCovered, COVERED_REFRESH_MS);
                return;
            }
            reason = "covered source";
        }
        if (Log.isLoggable(SCAN_TRACE_TAG, Log.DEBUG)) {
            Log.d(SCAN_TRACE_TAG, "Screen OCR requested by " + reason);
        }
        System.arraycopy(sampled, 0, reference, 0, sampled.length);
        haveReference = true;
        newScene = false;
        Bitmap frame = snapshot(pixels, stride);
        if (snapshotRequested) {
            if (captureMarker != null) {
                ScreenOverlay.removeCaptureMarker(frame, captureMarker);
            }
            finishSnapshotRequest();
        }
        scanBusy = true;
        nextScanAt = now + SCAN_GAP_MS;
        nextMotionScanAt = now + MOTION_REFRESH_MS;
        nextHomeScanAt = now + HOME_SCAN_GAP_MS;
        long id = generation;
        boolean styleUi = !storyActive && mode == CaptureMode.FULL;
        boolean retryStory = storyActive && !storyBlank && mode == CaptureMode.FULL;
        int scanWidth = width;
        int scanHeight = height;
        ocrExecutor.execute(() -> {
            List<ScreenTranslator.Label> found = Collections.emptyList();
            List<LabelReference> sources = Collections.emptyList();
            HomeNavigation navigation = null;
            int[] storySource = null;
            try {
                if (!ending && id == generation) {
                    long began = SystemClock.elapsedRealtime();
                    found = translator.translate(frame, () -> !ending && id == generation);
                    sources = sourceReferences(frame, found);
                    navigation = HomeNavigation.from(frame, found);
                    if (styleUi && !ending && id == generation) {
                        found = UiLabelStyle.apply(frame, found, navigation != null, windowOpacity());
                    } else if (retryStory && !found.isEmpty()) {
                        Rect source = StoryPanel.bounds(scanWidth, scanHeight);
                        storySource = new int[source.width() * source.height()];
                        frame.getPixels(storySource, 0, source.width(), source.left, source.top,
                                source.width(), source.height());
                    }
                    Log.i(TAG, "Screen OCR " + scanWidth + "x" + scanHeight + " found "
                            + found.size() + " labels in " + (SystemClock.elapsedRealtime() - began) + " ms");
                }
            } catch (Exception | LinkageError error) {
                Log.e(TAG, "Screen recognition failed", error);
            } finally {
                frame.recycle();
                List<ScreenTranslator.Label> result = found;
                List<LabelReference> resultSources = sources;
                HomeNavigation resultNavigation = navigation;
                int[] cleanStorySource = storySource;
                capture.post(() -> completeScan(id, result, resultSources, resultNavigation, cleanStorySource));
            }
        });
    }

    private Bitmap snapshot(ByteBuffer pixels, int stride) {
        int rowBytes = width * 4;
        int frameBytes = rowBytes * height;
        Bitmap frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        if (stride == rowBytes) {
            pixels.position(0);
            frame.copyPixelsFromBuffer(pixels);
            return frame;
        }
        if (packedFrame == null || packedFrame.capacity() < frameBytes) {
            packedFrame = ByteBuffer.allocateDirect(frameBytes);
        }
        packedFrame.clear();
        for (int row = 0; row < height; row++) {
            int start = row * stride;
            pixels.limit(start + rowBytes);
            pixels.position(start);
            packedFrame.put(pixels);
        }
        packedFrame.flip();
        frame.copyPixelsFromBuffer(packedFrame);
        return frame;
    }

    private void completeScan(long id, List<ScreenTranslator.Label> result, List<LabelReference> sources,
                              HomeNavigation navigation, int[] cleanStorySource) {
        scanBusy = false;
        if (ending) {
            return;
        }
        if (id != generation) {
            resumeRecognition();
            return;
        }
        homeNavigation = storyActive ? null : navigation;
        if (homeNavigation != null && Log.isLoggable(SCAN_TRACE_TAG, Log.DEBUG)) {
            Log.d(SCAN_TRACE_TAG, "Home navigation stable scan interval enabled");
        }
        if (storyActive && !storyBlank && cleanStorySource != null
                && presentScannedStory(id, result, cleanStorySource)) {
            return;
        }
        setLabels(result, sources);
        int screenWidth = width;
        int screenHeight = height;
        main.post(() -> {
            if (!ending && id == generation) {
                showOverlay(screenWidth, screenHeight, result, null);
            }
        });
        capture.removeCallbacks(refreshCovered);
        if ((!storyActive || storyBlank) && !result.isEmpty()) {
            capture.postDelayed(refreshCovered, COVERED_REFRESH_MS);
        }
    }

    private boolean presentScannedStory(long id, List<ScreenTranslator.Label> labels, int[] source) {
        Rect region = StoryPanel.bounds(width, height);
        int divider = height * 833 / 1080;
        String name = "";
        StringBuilder dialogue = new StringBuilder();
        boolean haveFirstLine = false;
        boolean haveSecondLine = false;
        for (ScreenTranslator.Label label : labels) {
            if (!region.contains(label.box)) continue;
            if (label.box.centerY() < divider) {
                name = label.zh;
            } else {
                if (dialogue.length() > 0) dialogue.append('\n');
                dialogue.append(label.zh);
                if (label.box.top < height * 884 / 1080) haveFirstLine = true;
                if (label.box.bottom > height * 907 / 1080) haveSecondLine = true;
            }
        }
        // Keep an unmatched first line visible instead of hiding it behind a partial translation.
        if (!haveFirstLine || (storyRegion.hasSecondLine() && !haveSecondLine)) return false;
        storyPanelSource = source;
        presentStory(id, dialogue.toString(), name);
        return true;
    }

    private void setLabels(List<ScreenTranslator.Label> result, List<LabelReference> sources) {
        labels = result;
        labelReferences = sources;
        for (int row = 0; row < GRID_ROWS; row++) {
            int y = (row * 2 + 1) * height / (2 * GRID_ROWS);
            for (int col = 0; col < GRID_COLUMNS; col++) {
                int x = (col * 2 + 1) * width / (2 * GRID_COLUMNS);
                boolean underLabel = false;
                if (mode == CaptureMode.FULL) {
                    for (ScreenTranslator.Label label : labels) {
                        if (label.box.contains(x, y)) {
                            underLabel = true;
                            break;
                        }
                    }
                }
                covered[row * GRID_COLUMNS + col] = underLabel;
            }
        }
    }

    private static List<LabelReference> sourceReferences(Bitmap frame, List<ScreenTranslator.Label> found) {
        List<LabelReference> sources = new ArrayList<>(found.size());
        for (ScreenTranslator.Label label : found) {
            Rect box = new Rect(label.box);
            if (box.intersect(0, 0, frame.getWidth(), frame.getHeight())) {
                sources.add(new LabelReference(frame, box));
            }
        }
        return sources;
    }

    private boolean coveredSourceChanged(ByteBuffer pixels, int stride) {
        for (LabelReference source : labelReferences) {
            if (source.changed(pixels, stride)) {
                return true;
            }
        }
        return false;
    }

    private void resetScreen() {
        generation++;
        haveReference = false;
        newScene = false;
        homeNavigation = null;
        clearMotion();
        storyRegion.reset();
        storyPanelSource = null;
        storyActive = false;
        storyBlank = false;
        setLabels(Collections.emptyList(), Collections.emptyList());
        snapshotRequested = false;
        samplePending = false;
        nextSampleAt = 0;
        nextScanAt = 0;
        capture.removeCallbacks(sampleLatest);
        capture.removeCallbacks(refreshCovered);
        capture.removeCallbacks(recognizeStory);
        capture.removeCallbacks(scanStoryGap);
        capture.removeCallbacks(snapshotTimeout);
        main.post(this::removeOverlay);
    }

    private void showOverlay(int screenWidth, int screenHeight, List<ScreenTranslator.Label> result, StoryPanel panel) {
        if (mode != CaptureMode.FULL) {
            return;
        }
        if (result.isEmpty()) {
            removeOverlay();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            fail("悬浮窗权限已关闭", null);
            return;
        }
        try {
            Rect viewport = panel == null ? new Rect(0, 0, screenWidth, screenHeight) : panel.bounds;
            if (overlay != null && !overlayViewport.equals(viewport)) removeOverlay();
            if (overlay != null) {
                if (panel == null) overlay.setLabels(result, viewport);
                else overlay.setStoryPanel(panel);
                rememberPanel(panel);
                return;
            }
            if (overlayWindows == null) {
                overlayWindows = Build.VERSION.SDK_INT >= 30
                        ? createDisplayContext(displays.getDisplay(Display.DEFAULT_DISPLAY))
                            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                            .getSystemService(WindowManager.class)
                        : getSystemService(WindowManager.class);
            }
            ScreenOverlay view = new ScreenOverlay(this);
            if (panel == null) view.setLabels(result, viewport);
            else view.setStoryPanel(panel);
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    viewport.width(), viewport.height(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT);
            params.x = viewport.left;
            params.y = viewport.top;
            params.setTitle("SCSP translations");
            params.gravity = Gravity.TOP | Gravity.LEFT;
            if (Build.VERSION.SDK_INT >= 28) {
                params.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            if (Build.VERSION.SDK_INT >= 30) {
                params.setFitInsetsTypes(0);
            }
            params.alpha = panel == null ? windowOpacity() : panel.opacity;
            overlayWindows.addView(view, params);
            overlayViewport.set(viewport);
            overlay = view;
            overlayAttached = true;
            rememberPanel(panel);
        } catch (RuntimeException error) {
            fail("无法显示悬浮字幕", error);
        }
    }

    private void rememberPanel(StoryPanel panel) {
        if (displayedPanel != null) precedingPanel = displayedPanel;
        displayedPanel = panel;
    }

    private float windowOpacity() {
        return Build.VERSION.SDK_INT >= 31
                ? getSystemService(InputManager.class).getMaximumObscuringOpacityForTouch() : 1f;
    }

    private void removeOverlay() {
        if (overlay != null) {
            try {
                overlayWindows.removeViewImmediate(overlay);
            } catch (IllegalArgumentException error) {
                Log.w(TAG, "Translation window already removed", error);
            }
            overlay = null;
            overlayAttached = false;
            rememberPanel(null);
        }
    }

    private void fail(String message, Throwable error) {
        if (error == null) {
            Log.e(TAG, message);
        } else {
            Log.e(TAG, message, error);
        }
        main.post(() -> {
            if (!ending) {
                removeOverlay();
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                stopSelf();
            }
        });
    }

    @Override
    public void onDestroy() {
        ending = true;
        running = false;
        removeOverlay();
        if (capture != null) {
            capture.post(() -> {
                capture.removeCallbacks(refreshCovered);
                capture.removeCallbacks(recognizeStory);
                capture.removeCallbacks(scanStoryGap);
                capture.removeCallbacks(snapshotTimeout);
                capture.removeCallbacks(sampleLatest);
                capture.removeCallbacks(pollCaptureMode);
                if (listenerRegistered) {
                    displays.unregisterDisplayListener(displayListener);
                }
                if (virtualDisplay != null) {
                    virtualDisplay.release();
                }
                if (reader != null) {
                    reader.close();
                }
                if (projection != null) {
                    projection.unregisterCallback(projectionCallback);
                    projection.stop();
                }
                shutdownEngine();
                captureThread.quitSafely();
            });
        } else {
            shutdownEngine();
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private void shutdownEngine() {
        ocrExecutor.execute(() -> {
            if (translator != null) {
                try {
                    translator.close();
                } catch (Exception error) {
                    Log.w(TAG, "Closing screen translator", error);
                }
            }
            if (engine != null) {
                try {
                    engine.close();
                } catch (Exception error) {
                    Log.w(TAG, "Closing subtitle engine", error);
                }
            }
        });
        ocrExecutor.shutdown();
    }

    private static final class HomeNavigation {
        private static final int[] CENTERS = {388, 483, 584, 688, 784, 917};
        private static final String[] TITLES = {
                "キャラクター", "ドレスオーダー", "ストーリー", "ショップ", "ガシャ", "ライブ"
        };
        private static final int[] ICON_ROWS = {874, 887, 900, 913};
        private static final int[] ICON_OFFSETS = {-24, -16, -8, 0, 8, 16, 24};
        private static final int POINTS_PER_ICON = ICON_ROWS.length * ICON_OFFSETS.length;
        private final int[] x = new int[CENTERS.length * POINTS_PER_ICON];
        private final int[] y = new int[x.length];
        private final int[] original = new int[x.length];
        private final int[] brightness = new int[CENTERS.length];
        private final int width;
        private final int height;

        static HomeNavigation from(Bitmap frame, List<ScreenTranslator.Label> labels) {
            int anchors = 0;
            for (ScreenTranslator.Label label : labels) {
                if (label.box.centerY() * 1000 < frame.getHeight() * 925
                        || label.box.height() * 1000 > frame.getHeight() * 60) {
                    continue;
                }
                int center = label.box.centerX() * 1000 / frame.getWidth();
                for (int button = 0; button < CENTERS.length; button++) {
                    if (Math.abs(center - CENTERS[button]) <= 35 && TITLES[button].equals(label.jp)) {
                        anchors |= 1 << button;
                        break;
                    }
                }
            }
            return Integer.bitCount(anchors) >= 4 ? new HomeNavigation(frame) : null;
        }

        private HomeNavigation(Bitmap frame) {
            width = frame.getWidth();
            height = frame.getHeight();
            int index = 0;
            for (int button = 0; button < CENTERS.length; button++) {
                for (int row : ICON_ROWS) {
                    for (int offset : ICON_OFFSETS) {
                        x[index] = (CENTERS[button] + offset) * width / 1000;
                        y[index] = row * height / 1000;
                        int pixel = frame.getPixel(x[index], y[index]) << 8;
                        original[index++] = pixel;
                        brightness[button] += brightness(pixel);
                    }
                }
            }
        }

        boolean matches(ByteBuffer pixels, int stride, int frameWidth, int frameHeight) {
            if (width != frameWidth || height != frameHeight) {
                return false;
            }
            int changedIcons = 0;
            int dimmedIcons = 0;
            int index = 0;
            for (int button = 0; button < CENTERS.length; button++) {
                int changed = 0;
                int light = 0;
                for (int point = 0; point < POINTS_PER_ICON; point++, index++) {
                    int pixel = pixels.getInt(y[index] * stride + x[index] * 4);
                    if (different(pixel, original[index])) {
                        changed++;
                    }
                    light += brightness(pixel);
                }
                // One large icon change or distributed changes distinguish a different
                // layout from an animated badge. A modal can dim otherwise identical icons.
                if (changed >= 18 || (changed >= 10 && ++changedIcons >= 2)
                        || (light * 100 < brightness[button] * 84 && ++dimmedIcons >= 4)) {
                    return false;
                }
            }
            return true;
        }

        private static int brightness(int rgba) {
            return (rgba >>> 24) + 2 * ((rgba >>> 16) & 255) + ((rgba >>> 8) & 255);
        }
    }

    private static final class LabelReference {
        private final int[] x;
        private final int[] y;
        private final int[] original;

        LabelReference(Bitmap frame, Rect box) {
            x = sampleAxis(box.left, box.width(), 64);
            y = sampleAxis(box.top, box.height(), 14);
            original = new int[x.length * y.length];
            int[] row = new int[box.width()];
            int index = 0;
            for (int py : y) {
                frame.getPixels(row, 0, row.length, box.left, py, row.length, 1);
                for (int px : x) {
                    // Bitmap returns ARGB integers. Match the RGBA order of the capture plane.
                    original[index++] = row[px - box.left] << 8;
                }
            }
        }

        private static int[] sampleAxis(int start, int length, int limit) {
            int count = Math.min(limit, length);
            int[] points = new int[count];
            for (int i = 0; i < count; i++) {
                points[i] = start + (2 * i + 1) * length / (2 * count);
            }
            return points;
        }

        boolean changed(ByteBuffer pixels, int stride) {
            int index = 0;
            int changed = 0;
            int threshold = Math.min(6, Math.max(1, original.length / 12));
            for (int py : y) {
                for (int px : x) {
                    if (different(original[index++], pixels.getInt(py * stride + px * 4))
                            && ++changed >= threshold) {
                        return true;
                    }
                }
            }
            return false;
        }
    }
}
