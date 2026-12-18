package dev.scsp.subtitles;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.util.Log;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

final class ScreenTranslator implements AutoCloseable {
    private static final String TAG = "ScreenTranslator";
    private static final String COVERAGE_TAG = "SCSPCoverage";
    private static final Pattern JAPANESE = Pattern.compile("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}]");
    private static final String CHARACTER_NAVIGATION = "キャラクター";
    private static final String DRESS_NAVIGATION = "ドレスオーダー";
    private static final String STORY_NAVIGATION = "ストーリー";
    private static final Pattern JOINED_HOME_NAVIGATION = Pattern.compile(
            CHARACTER_NAVIGATION + "\\s*キ?\\s*" + DRESS_NAVIGATION);
    private static final int MAX_SIDE = 1536;
    private static final float PIXEL_THRESHOLD = 0.30f;
    private static final float BOX_THRESHOLD = 0.5f;
    private static final int MIN_CORE_SIDE = 3;
    private static final int MAX_JOINED_LINES = 4;
    private static final float[] BLUE = normalizationTable(0.485f, 0.229f);
    private static final float[] GREEN = normalizationTable(0.456f, 0.224f);
    private static final float[] RED = normalizationTable(0.406f, 0.225f);

    private final StoryEngine reader;
    private final OrtEnvironment environment;
    private final OrtSession detector;
    private final String inputName;
    private FloatBuffer input;
    private int[] pixels = new int[0];
    private float[] channels = new float[0];
    private int[] queue = new int[0];
    private byte[] remaining = new byte[0];
    private boolean closed;
    private static final int TILE = 160;
    private long[] lastTiles;
    private int lastWidth, lastHeight;
    private List<Line> lastLines = Collections.emptyList();

    ScreenTranslator(Context context, StoryEngine reader) throws IOException, OrtException {
        this.reader = reader;
        environment = OrtEnvironment.getEnvironment();
        try (InputStream model = context.getAssets().open("ch_det.onnx");
             ByteArrayOutputStream bytes = new ByteArrayOutputStream(model.available());
             OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = model.read(buffer)) != -1) {
                bytes.write(buffer, 0, count);
            }
            options.setIntraOpNumThreads(2);
            options.setInterOpNumThreads(1);
            options.setCPUArenaAllocator(false);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            detector = environment.createSession(bytes.toByteArray(), options);
        }
        inputName = detector.getInputNames().iterator().next();
    }

    synchronized List<Label> translate(Bitmap frame) {
        return translate(frame, () -> true);
    }

    synchronized List<Label> translate(Bitmap frame, BooleanSupplier current) {
        if (closed || frame == null) {
            return Collections.emptyList();
        }
        try {
            int width = frame.getWidth(), height = frame.getHeight();
            long[] tiles = tileHashes(frame);
            List<Rect> dirty = new ArrayList<>();
            List<Rect> patches = new ArrayList<>();
            List<Line> lines = new ArrayList<>();
            List<Rect> boxes = null;
            float scale = Math.min(1f, (float) MAX_SIDE / Math.max(width, height));
            if (width == lastWidth && height == lastHeight) {
                int columns = (width + TILE - 1) / TILE;
                for (int i = 0; i < tiles.length; i++) {
                    if (tiles[i] == lastTiles[i]) continue;
                    int x = i % columns * TILE, y = i / columns * TILE;
                    Rect cell = new Rect(x, y, Math.min(width, x + TILE), Math.min(height, y + TILE));
                    dirty.add(cell);
                    Rect patch = new Rect(cell);
                    for (Line old : lastLines) {
                        if (Rect.intersects(old.box, cell)) patch.union(old.box);
                    }
                    patch.inset(-32, -32);
                    patch.intersect(0, 0, width, height);
                    mergePatch(patches, patch);
                }
                long area = 0;
                for (Rect patch : patches) area += (long) patch.width() * patch.height();
                if (patches.size() <= 5 && area < (long) width * height * 0.65) {
                    boxes = detectPatches(frame, patches, dirty, scale, current);
                    if (boxes != null) {
                        for (Line old : lastLines) {
                            if (!intersectsAny(old.box, dirty)) {
                                lines.add(new Line(old.box, old.jp, old.match));
                            }
                        }
                    }
                }
            }
            if (!current.getAsBoolean()) return Collections.emptyList();
            if (boxes == null) boxes = detect(frame, scale);
            for (Rect box : boxes) {
                if (!current.getAsBoolean()) return Collections.emptyList();
                String japanese = readText(frame, box);
                if (TemplateLookup.malformedDeadline(japanese)) {
                    japanese = recoverDeadline(frame, box, japanese, current);
                }
                StoryEngine.TextMatch match = reader.matchText(japanese);
                if (match.quality != StoryEngine.MatchQuality.EXACT
                        && splitHomeNavigation(lines, frame, box, japanese, current)) continue;
                if (!japanese.isEmpty()) lines.add(new Line(box, japanese, match));
            }
            if (!current.getAsBoolean()) return Collections.emptyList();
            recoverHomeButtons(lines, frame, current);
            if (!current.getAsBoolean()) return Collections.emptyList();
            lines.sort(Comparator.comparingInt((Line line) -> line.box.centerY())
                    .thenComparingInt(line -> line.box.left));
            lastLines = lines;
            lastTiles = tiles;
            lastWidth = width;
            lastHeight = height;
            return translateLines(lines);
        } catch (OrtException e) {
            Log.w(TAG, "Screen text detection failed", e);
            return Collections.emptyList();
        }
    }

    private long[] tileHashes(Bitmap frame) {
        int width = frame.getWidth(), height = frame.getHeight();
        int columns = (width + TILE - 1) / TILE;
        long[] hashes = new long[columns * ((height + TILE - 1) / TILE)];
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            frame.getPixels(row, 0, width, 0, y, width, 1);
            int base = y / TILE * columns;
            for (int col = 0; col < columns; col++) {
                long hash = hashes[base + col];
                int end = Math.min(width, (col + 1) * TILE);
                for (int x = col * TILE; x < end; x++) hash = (hash ^ row[x]) * 1099511628211L;
                hashes[base + col] = hash;
            }
        }
        return hashes;
    }

    private static void mergePatch(List<Rect> patches, Rect patch) {
        for (int i = 0; i < patches.size();) {
            if (Rect.intersects(patches.get(i), patch)) {
                patch.union(patches.remove(i));
                i = 0;
            } else {
                i++;
            }
        }
        patches.add(patch);
    }

    private static boolean intersectsAny(Rect box, List<Rect> boxes) {
        for (Rect other : boxes) if (Rect.intersects(box, other)) return true;
        return false;
    }

    private List<Rect> detectPatches(Bitmap frame, List<Rect> patches, List<Rect> dirty,
                                     float scale, BooleanSupplier current) throws OrtException {
        List<Rect> result = new ArrayList<>();
        for (Rect patch : patches) {
            if (!current.getAsBoolean()) break;
            Bitmap crop = Bitmap.createBitmap(frame, patch.left, patch.top, patch.width(), patch.height());
            try {
                for (Rect box : detect(crop, scale)) {
                    box.offset(patch.left, patch.top);
                    if (!intersectsAny(box, dirty)) continue;
                    // A new label can extend outside the context retained around a dirty tile.
                    if ((patch.left > 0 && box.left <= patch.left + 2)
                            || (patch.top > 0 && box.top <= patch.top + 2)
                            || (patch.right < frame.getWidth() && box.right >= patch.right - 2)
                            || (patch.bottom < frame.getHeight() && box.bottom >= patch.bottom - 2)) return null;
                    result.add(box);
                }
            } finally {
                if (crop != frame) crop.recycle();
            }
        }
        return result;
    }

    private String readText(Bitmap frame, Rect box) {
        Bitmap crop = Bitmap.createBitmap(frame, box.left, box.top, box.width(), box.height());
        try {
            return reader.readText(crop);
        } finally {
            if (crop != frame) crop.recycle();
        }
    }

    private String recoverDeadline(Bitmap frame, Rect box, String original, BooleanSupplier current) {
        // Changing the crop slightly can clarify a slash that the recognizer read as 7.
        int padding = Math.max(2, box.height() / 9);
        int trim = Math.max(1, box.height() / 16);
        int[][] margins = {{0, padding}, {0, padding + 1}, {0, -trim}, {-trim, 0}, {trim, trim}};
        for (int[] margin : margins) {
            if (!current.getAsBoolean()) break;
            int top = Math.max(0, box.top - margin[0]);
            int bottom = Math.min(frame.getHeight(), box.bottom + margin[1]);
            if (top == box.top && bottom == box.bottom) continue;
            String recovered = readText(frame, new Rect(box.left, top, box.right, bottom));
            if (TemplateLookup.validDeadline(recovered)) return recovered;
        }
        return original;
    }

    private List<Rect> detect(Bitmap frame, float scale) throws OrtException {
        int frameWidth = frame.getWidth();
        int frameHeight = frame.getHeight();
        int width = modelDimension(frameWidth * scale);
        int height = modelDimension(frameHeight * scale);
        int area = width * height;
        if (input == null || input.capacity() < 3 * area) {
            input = ByteBuffer.allocateDirect(3 * area * Float.BYTES)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        if (pixels.length < width) {
            pixels = new int[width];
            channels = new float[3 * width];
        }
        Bitmap resized = Bitmap.createScaledBitmap(frame, width, height, true);
        try {
            input.clear();
            for (int y = 0; y < height; y++) {
                resized.getPixels(pixels, 0, width, 0, y, width, 1);
                for (int x = 0; x < width; x++) {
                    int color = pixels[x];
                    channels[x] = BLUE[color & 255];
                    channels[width + x] = GREEN[(color >>> 8) & 255];
                    channels[2 * width + x] = RED[(color >>> 16) & 255];
                }
                for (int c = 0; c < 3; c++) {
                    input.position(c * area + y * width);
                    input.put(channels, c * width, width);
                }
            }
            input.position(0);
            input.limit(3 * area);
        } finally {
            if (resized != frame) {
                resized.recycle();
            }
        }
        try (OnnxTensor tensor = OnnxTensor.createTensor(environment, input,
                     new long[] {1, 3, height, width});
             OrtSession.Result result = detector.run(Collections.singletonMap(inputName, tensor))) {
            float[][] probability = ((float[][][][]) result.get(0).getValue())[0][0];
            return connectedBoxes(probability, frameWidth, frameHeight);
        }
    }

    private static float[] normalizationTable(float mean, float deviation) {
        float[] table = new float[256];
        for (int i = 0; i < table.length; i++) {
            table[i] = (i / 255f - mean) / deviation;
        }
        return table;
    }

    private static int modelDimension(float pixels) {
        return Math.max(32, Math.round(pixels / 32) * 32);
    }

    private List<Rect> connectedBoxes(float[][] probability, int frameWidth, int frameHeight) {
        int height = probability.length;
        int width = probability[0].length;
        int area = width * height;
        if (remaining.length < area) {
            remaining = new byte[area];
            queue = new int[area];
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                remaining[y * width + x] = probability[y][x] > PIXEL_THRESHOLD ? (byte) 1 : 0;
            }
        }

        List<Rect> boxes = new ArrayList<>();
        float scaleX = (float) frameWidth / width;
        float scaleY = (float) frameHeight / height;
        for (int pixel = 0; pixel < area; pixel++) {
            if (remaining[pixel] == 0) {
                continue;
            }
            Rect core = collectCore(pixel, width, height);
            if (core.width() < MIN_CORE_SIDE || core.height() < MIN_CORE_SIDE
                    || boxScore(probability, core) < BOX_THRESHOLD) {
                continue;
            }
            // DB locates text cores. Expand them after scoring to restore the full glyphs.
            float padding = Math.min(10f, (float) core.width() * core.height()
                    / (core.width() + core.height()));
            boxes.add(new Rect(
                    Math.max(0, (int) Math.floor((core.left - padding) * scaleX)),
                    Math.max(0, (int) Math.floor((core.top - padding) * scaleY)),
                    Math.min(frameWidth, (int) Math.ceil((core.right + padding) * scaleX)),
                    Math.min(frameHeight, (int) Math.ceil((core.bottom + padding) * scaleY))));
        }
        boxes.sort(Comparator.comparingInt(Rect::centerY).thenComparingInt(box -> box.left));
        return boxes;
    }

    private Rect collectCore(int pixel, int width, int height) {
        int left = width;
        int top = height;
        int right = 0;
        int bottom = 0;
        int size = 1;
        queue[0] = pixel;
        remaining[pixel] = 0;
        for (int head = 0; head < size; head++) {
            int x = queue[head] % width;
            int y = queue[head] / width;
            left = Math.min(left, x);
            top = Math.min(top, y);
            right = Math.max(right, x + 1);
            bottom = Math.max(bottom, y + 1);
            for (int row = Math.max(0, y - 1); row <= Math.min(height - 1, y + 1); row++) {
                int start = row * width + Math.max(0, x - 1);
                int end = row * width + Math.min(width - 1, x + 1);
                for (int next = start; next <= end; next++) {
                    if (remaining[next] != 0) {
                        remaining[next] = 0;
                        queue[size++] = next;
                    }
                }
            }
        }
        return new Rect(left, top, right, bottom);
    }

    private static float boxScore(float[][] probability, Rect core) {
        float sum = 0f;
        for (int y = core.top; y < core.bottom; y++) {
            for (int x = core.left; x < core.right; x++) {
                sum += probability[y][x];
            }
        }
        return sum / (core.width() * core.height());
    }

    private void recoverHomeButtons(List<Line> lines, Bitmap frame, BooleanSupplier current) {
        int width = frame.getWidth(), height = frame.getHeight();
        int character = -1;
        int dress = -1;
        Line story = null;
        Line shop = null;
        Line gacha = null;
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            if (line.box.centerY() < height * 0.92f || line.box.height() > height * 0.06f) continue;
            float x = (float) line.box.centerX() / width;
            // The separator may be recognized as 1, and a tight box may clip the final ー.
            if (x > 0.36f && x < 0.42f && (line.jp.equals("キャラクタ")
                    || line.jp.equals(CHARACTER_NAVIGATION) || line.jp.equals("キャラクター1"))) character = i;
            if (x > 0.45f && x < 0.51f && (line.jp.equals("ドレスオーダ")
                    || line.jp.equals(DRESS_NAVIGATION))) dress = i;
            if (x > 0.55f && x < 0.62f && line.jp.equals(STORY_NAVIGATION)) story = line;
            if (x > 0.65f && x < 0.72f && line.jp.equals("ショップ")) shop = line;
            if (x > 0.75f && x < 0.82f && line.jp.equals("ガシャ")) gacha = line;
        }
        if (!current.getAsBoolean()) return;
        if (character >= 0 && dress >= 0) {
            lines.set(character, new Line(lines.get(character).box, CHARACTER_NAVIGATION,
                    reader.matchText(CHARACTER_NAVIGATION)));
            lines.set(dress, new Line(lines.get(dress).box, DRESS_NAVIGATION,
                    reader.matchText(DRESS_NAVIGATION)));
        } else if ((character < 0 || !CHARACTER_NAVIGATION.equals(lines.get(character).jp))
                && (dress >= 0 || (story != null && shop != null))) {
            // The neighboring buttons identify the row even when detection clipped the character label.
            Rect row = dress >= 0 ? lines.get(dress).box : story.box;
            int padding = Math.max(1, row.height() / 12);
            Rect retry = new Rect(Math.round(width * 0.338f), Math.max(0, row.top - padding),
                    Math.round(width * 0.432f), Math.min(height, row.bottom + padding));
            recoverHomeButton(lines, frame, retry, CHARACTER_NAVIGATION);
        }
        if (shop == null && gacha != null && dress >= 0 && current.getAsBoolean()) {
            shop = recoverHomeButton(lines, frame, homeButtonCrop(width, height, gacha.box.centerY(),
                    0.650f, 0.721f), "ショップ");
        }
        if (story == null && shop != null && (character >= 0 || dress >= 0) && current.getAsBoolean()) {
            // A dirty tile can leave the story button's detection clipped.
            recoverHomeButton(lines, frame, homeButtonCrop(width, height, shop.box.centerY(),
                    0.546f, 0.628f), STORY_NAVIGATION);
        }
    }

    private static Rect homeButtonCrop(int width, int height, int y, float left, float right) {
        int halfHeight = Math.max(2, Math.round(height * 0.017f));
        return new Rect(Math.round(width * left), Math.max(0, y - halfHeight),
                Math.round(width * right), Math.min(height, y + halfHeight));
    }

    private Line recoverHomeButton(List<Line> lines, Bitmap frame, Rect retry, String japanese) {
        if (!japanese.equals(readText(frame, retry))) return null;
        StoryEngine.TextMatch match = reader.matchText(japanese);
        if (match.quality != StoryEngine.MatchQuality.EXACT) return null;
        lines.removeIf(line -> sameNavigationButton(line.box, retry)
                && line.match.quality != StoryEngine.MatchQuality.EXACT);
        Line recovered = new Line(retry, japanese, match);
        lines.add(recovered);
        return recovered;
    }

    private boolean splitHomeNavigation(List<Line> lines, Bitmap frame, Rect box, String japanese,
                                        BooleanSupplier current) {
        int frameWidth = frame.getWidth();
        int frameHeight = frame.getHeight();
        // The detector can bridge the two home navigation buttons at the separator.
        if (box.centerY() < frameHeight * 0.92f || box.height() > frameHeight * 0.06f
                || box.left < frameWidth * 0.31f || box.left > frameWidth * 0.39f
                || box.right < frameWidth * 0.49f || box.right > frameWidth * 0.56f) {
            return false;
        }
        int divider = Math.round(frameWidth * 0.437f);
        Rect left = new Rect(box.left, box.top, divider, box.bottom);
        Rect right = new Rect(divider, box.top, box.right, box.bottom);
        // If the full crop misreads one label, confirm each side independently.
        if (!JOINED_HOME_NAVIGATION.matcher(japanese).matches()
                && (!current.getAsBoolean() || !CHARACTER_NAVIGATION.equals(readText(frame, left))
                || !current.getAsBoolean() || !DRESS_NAVIGATION.equals(readText(frame, right)))) {
            return false;
        }
        StoryEngine.TextMatch character = reader.matchText(CHARACTER_NAVIGATION);
        StoryEngine.TextMatch dress = reader.matchText(DRESS_NAVIGATION);
        if (character.quality != StoryEngine.MatchQuality.EXACT
                || dress.quality != StoryEngine.MatchQuality.EXACT) {
            return false;
        }
        lines.removeIf(line -> sameNavigationButton(line.box, left) || sameNavigationButton(line.box, right));
        lines.add(new Line(left, CHARACTER_NAVIGATION, character));
        lines.add(new Line(right, DRESS_NAVIGATION, dress));
        return true;
    }

    private static boolean sameNavigationButton(Rect line, Rect button) {
        return button.contains(line.centerX(), line.centerY())
                && line.width() <= button.width() * 1.25f && line.height() <= button.height() * 2;
    }

    private List<Label> translateLines(List<Line> lines) {
        List<Label> labels = new ArrayList<>();
        boolean logCoverage = Log.isLoggable(COVERAGE_TAG, Log.DEBUG);
        for (int i = 0; i < lines.size(); i++) {
            Line first = lines.get(i);
            if (first.used) {
                continue;
            }
            Rect bounds = new Rect(first.box);
            String japanese = first.jp;
            Label best = first.match.chinese.isEmpty()
                    ? null : new Label(new Rect(bounds), japanese, first.match.chinese);
            StoryEngine.MatchQuality bestQuality = first.match.quality;
            StoryEngine.MatchQuality componentQuality = first.match.quality;
            List<Line> joined = new ArrayList<>();
            int bestJoinCount = 0;
            boolean wraps = false;
            Line previous = first;
            for (int j = i + 1; !first.badge && j < lines.size()
                    && joined.size() < MAX_JOINED_LINES - 1; j++) {
                Line next = lines.get(j);
                if (next.box.top - previous.box.bottom > previous.box.height()) {
                    break;
                }
                boolean sideBySide = sameLine(previous.box, next.box);
                if (next.used || next.badge || (!sideBySide && !wrappedLine(previous.box, next.box))) {
                    continue;
                }
                joined.add(next);
                wraps |= !sideBySide;
                bounds.union(next.box);
                japanese = sideBySide && next.box.left < previous.box.left
                        ? next.jp + japanese : japanese + next.jp;
                if (next.match.quality.compareTo(componentQuality) > 0) {
                    componentQuality = next.match.quality;
                }
                StoryEngine.TextMatch match = reader.matchText(japanese);
                // Center-aligned captions can span adjacent controls. Only consume a
                // centered pair when the entire joined text has a dictionary entry.
                boolean centered = !sideBySide && Math.abs(previous.box.left - next.box.left)
                        > Math.min(previous.box.height(), next.box.height());
                if ((!centered || match.quality == StoryEngine.MatchQuality.EXACT)
                        && match.quality.compareTo(bestQuality) >= 0
                        && match.quality.compareTo(componentQuality) >= 0
                        && !(wraps && match.quality == StoryEngine.MatchQuality.TEMPLATE
                        && componentQuality == StoryEngine.MatchQuality.TEMPLATE)
                        && !match.chinese.equals(next.match.chinese)
                        && (best == null || !match.chinese.equals(best.zh))) {
                    best = new Label(new Rect(bounds), japanese, match.chinese);
                    bestQuality = match.quality;
                    bestJoinCount = joined.size();
                }
                previous = next;
            }
            if (best != null) {
                labels.add(best);
                for (int j = 0; j < bestJoinCount; j++) {
                    joined.get(j).used = true;
                }
            } else if (logCoverage && JAPANESE.matcher(first.jp).find()) {
                Log.d(COVERAGE_TAG, first.box.toShortString() + " " + first.jp);
            }
        }
        return labels;
    }

    private static boolean sameLine(Rect first, Rect second) {
        int overlap = Math.min(first.bottom, second.bottom) - Math.max(first.top, second.top);
        int gap = Math.max(first.left, second.left) - Math.min(first.right, second.right);
        int height = Math.min(first.height(), second.height());
        return overlap * 2 >= height && gap <= height && gap >= -height;
    }

    private static boolean wrappedLine(Rect first, Rect second) {
        int height = Math.min(first.height(), second.height());
        return second.centerY() - first.centerY() >= height * 0.75f
                && second.top - first.bottom <= height
                && Math.max(first.height(), second.height()) <= 2 * height
                && first.width() >= 3 * height
                && (Math.abs(first.left - second.left) <= height
                    || Math.abs(first.centerX() - second.centerX()) <= height / 2);
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            try {
                detector.close();
            } catch (OrtException e) {
                Log.w(TAG, "Could not close detector", e);
            }
        }
    }

    static final class Label {
        final Rect box;
        final String jp;
        final String zh;
        final UiLabelStyle uiStyle;

        Label(Rect box, String jp, String zh) {
            this(box, jp, zh, null);
        }

        Label(Rect box, String jp, String zh, UiLabelStyle uiStyle) {
            this.box = box;
            this.jp = jp;
            this.zh = zh;
            this.uiStyle = uiStyle;
        }
    }

    private static final class Line {
        final Rect box;
        final String jp;
        final StoryEngine.TextMatch match;
        final boolean badge;
        boolean used;

        Line(Rect box, String jp, StoryEngine.TextMatch match) {
            this.box = box;
            this.jp = jp;
            this.match = match;
            badge = Normalizer.normalize(jp, Normalizer.Form.NFKC).trim().equalsIgnoreCase("NEW");
        }
    }
}
