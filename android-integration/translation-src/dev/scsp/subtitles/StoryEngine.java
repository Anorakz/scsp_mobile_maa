package dev.scsp.subtitles;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.util.Log;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import org.json.JSONException;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class StoryEngine implements AutoCloseable {
    private static final String TAG = "StoryEngine";
    private static final int HEIGHT = 48;
    private static final int MAX_WIDTH = 640;
    private static final int FAST_WIDTH = 160;
    private static final int SHORT_SECOND_WIDTH = 220;
    private static final int LOOK_AHEAD = 6;
    private static final int NO_MATCH = -1;
    private static final int AMBIGUOUS = -2;
    private static final float CONFIDENT = 0.80f;
    private static final float REANCHOR_CONFIDENT = 0.90f;
    private static final float CHANNEL_SCALE = 2f / 255f;

    private List<Corpus.Dialogue> rows = Collections.emptyList();
    private final List<String> alphabet = new ArrayList<>();
    private final OrtEnvironment environment;
    private final OrtSession session;
    private final String inputName;
    private final Corpus corpus;
    private final TemplateLookup templates;
    private final FloatBuffer input = ByteBuffer.allocateDirect(3 * HEIGHT * MAX_WIDTH * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final int[] pixels = new int[HEIGHT * MAX_WIDTH];
    private int[] sourcePixels = new int[0];
    private boolean closed;
    private int position = NO_MATCH;

    StoryEngine(Context context) throws IOException, JSONException, OrtException {
        AssetManager assets = context.getAssets();
        alphabet.add("");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                assets.open("japan_dict.txt"), StandardCharsets.UTF_8))) {
            String character;
            while ((character = reader.readLine()) != null) {
                alphabet.add(character);
            }
        }
        alphabet.add(" ");
        templates = new TemplateLookup(context);
        environment = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            session = environment.createSession(readAsset(assets, "japan_rec.onnx"), options);
        }
        try {
            corpus = new Corpus(context);
        } catch (Exception error) {
            try {
                session.close();
            } catch (OrtException closeError) {
                error.addSuppressed(closeError);
            }
            throw error;
        }
        inputName = session.getInputNames().iterator().next();
    }

    synchronized String readText(Bitmap crop) {
        if (closed || crop == null || crop.getWidth() < 2 || crop.getHeight() < 2) {
            return "";
        }
        try {
            Reading reading = recognize(crop, crop.getWidth());
            return reading.score >= CONFIDENT ? reading.raw : "";
        } catch (OrtException e) {
            Log.w(TAG, "Text recognition failed", e);
            return "";
        }
    }

    synchronized String lookup(String japanese) {
        return matchText(japanese).chinese;
    }

    synchronized String lookupSpeaker(String japanese) {
        return closed ? "" : corpus.lookupSpeaker(japanese);
    }

    synchronized TextMatch matchText(String japanese) {
        if (closed || japanese == null || japanese.trim().isEmpty() || TemplateLookup.malformedDeadline(japanese)) {
            return TextMatch.NONE;
        }
        String exact = corpus.lookupExact(japanese);
        if (!exact.isEmpty() && !Corpus.hasPlaceholder(exact)) {
            return new TextMatch(exact, MatchQuality.EXACT);
        }
        String template = templates.lookup(japanese);
        if (!template.isEmpty() && !Corpus.hasPlaceholder(template)) {
            return new TextMatch(template, MatchQuality.TEMPLATE);
        }
        String fuzzy = corpus.lookupFuzzy(japanese);
        return fuzzy.isEmpty() || Corpus.hasPlaceholder(fuzzy)
                ? TextMatch.NONE : new TextMatch(fuzzy, MatchQuality.FUZZY);
    }

    enum MatchQuality {
        NONE, FUZZY, TEMPLATE, EXACT
    }

    static final class TextMatch {
        static final TextMatch NONE = new TextMatch("", MatchQuality.NONE);
        final String chinese;
        final MatchQuality quality;

        TextMatch(String chinese, MatchQuality quality) {
            this.chinese = chinese;
            this.quality = quality;
        }
    }

    synchronized String translate(Bitmap first, Bitmap second) {
        if (closed) {
            return "";
        }
        try {
            return translateFrame(first, second);
        } catch (OrtException e) {
            Log.w(TAG, "Subtitle recognition failed", e);
            return "";
        }
    }

    private String translateFrame(Bitmap first, Bitmap second) throws OrtException {
        int firstRight = rightmostWhitePixel(first);
        Reading full = Reading.EMPTY;
        if (firstRight > 50) {
            if (position >= 0) {
                Reading fast = recognize(first, Math.min(FAST_WIDTH, first.getWidth()));
                int match = findLocal(fast, Reading.EMPTY);
                if (match >= 0) {
                    return accept(match);
                }
            }

            full = recognize(first, first.getWidth());
            int match = findLocal(full, Reading.EMPTY);
            if (match >= 0) {
                return accept(match);
            }
        }

        Reading tail = Reading.EMPTY;
        int match = NO_MATCH;
        int secondRight = rightmostWhitePixel(second);
        boolean hasSecond = secondRight >= 0;
        if (hasSecond) {
            tail = recognize(second, second.getWidth());
            match = findLocal(full, tail);
            if (match >= 0) {
                return accept(match);
            }
            int shortWidth = Math.min(SHORT_SECOND_WIDTH, second.getWidth());
            // A different cut can recover a prefix when a clipped glyph corrupts the OCR.
            if (position >= 0 && match == NO_MATCH && shortWidth < second.getWidth()) {
                match = findLocal(full, recognize(second, shortWidth));
            }
        }

        if (match >= 0) {
            return accept(match);
        }
        String recovered = recover(full, tail, hasSecond);
        int fastWidth = hasSecond ? Math.min(FAST_WIDTH, second.getWidth()) : 0;
        if (recovered.isEmpty() && fastWidth > 0 && fastWidth < second.getWidth()
                && full.score >= CONFIDENT && full.key.length() >= 3) {
            // A different cut can remove a misread glyph at the right edge.
            Reading shortTail = recognize(second, fastWidth);
            if (shortTail.key.length() >= 3 && tail.key.startsWith(shortTail.key)) {
                recovered = recover(full, shortTail, true);
            }
        }
        if (!recovered.isEmpty() || match == AMBIGUOUS) {
            return recovered;
        }
        if (!hasSecond) {
            String shortLine = recoverShortNextLine(first, firstRight, full);
            if (!shortLine.isEmpty()) return shortLine;
        }
        if (firstRight > 50 && firstRight < first.getWidth() - 25
                && full.score >= REANCHOR_CONFIDENT && full.key.length() >= 5
                && (!hasSecond || (secondRight < second.getWidth() - 25
                && tail.score >= CONFIDENT && tail.key.length() >= 3))) {
            String exact = corpus.lookupExact(full.raw + (hasSecond ? "\n" + tail.raw : ""));
            return Corpus.hasPlaceholder(exact) ? "" : exact;
        }
        return "";
    }

    private String recoverShortNextLine(Bitmap first, int firstRight, Reading original) throws OrtException {
        int next = position + 1;
        if (position < 0 || next >= rows.size() || firstRight <= 50
                || firstRight >= first.getWidth() - 25) return "";

        Corpus.Dialogue row = rows.get(next);
        if (row.hasSecond || row.first.length() < 3 || row.first.length() > 4
                || !original.key.startsWith(row.first)
                || uniquePrefix(row.first, false, localStart(), localEnd()) != next) return "";

        // Short dialogue surrounded by punctuation can gain spurious glyphs
        // in the full-height read. Keep all visible text and trim vertical padding.
        int inset = Math.max(1, first.getHeight() / 9);
        if (first.getHeight() <= 2 * inset) return "";
        Bitmap crop = Bitmap.createBitmap(first, 0, inset, first.getWidth(), first.getHeight() - 2 * inset);
        try {
            int tightWidth = Math.min(crop.getWidth(), firstRight + 1 + first.getHeight() / 4);
            Reading tight = recognize(crop, tightWidth);
            if (tight.score < CONFIDENT || !row.first.equals(tight.key)) return "";
            Reading wide = recognize(crop, crop.getWidth());
            return wide.score >= CONFIDENT && row.first.equals(wide.key) ? accept(next) : "";
        } finally {
            crop.recycle();
        }
    }

    private int localStart() {
        return Math.max(0, position);
    }

    private int localEnd() {
        return position < 0 ? rows.size() : Math.min(rows.size(), position + LOOK_AHEAD + 1);
    }

    private int findLocal(Reading first, Reading second) {
        return position < 0 ? NO_MATCH
                : findUnique(first, second, localStart(), localEnd(), 3, CONFIDENT);
    }

    private String recover(Reading first, Reading second, boolean hasSecond) {
        boolean strongFirst = first.score >= REANCHOR_CONFIDENT && first.key.length() >= 5;
        boolean strongSecond = second.score >= REANCHOR_CONFIDENT && second.key.length() >= 5;
        boolean bothShortAndStrong = first.score >= REANCHOR_CONFIDENT && first.key.length() >= 4
                && second.score >= REANCHOR_CONFIDENT && second.key.length() >= 4;
        if (!strongFirst && !strongSecond && !bothShortAndStrong) {
            return "";
        }
        if (first.score < CONFIDENT || first.key.length() < 3
                || (hasSecond && (second.score < CONFIDENT || second.key.length() < 3))) {
            return "";
        }

        List<Corpus.Dialogue> candidates = corpus.dialogue(first.key, second.key, hasSecond);
        Corpus.Dialogue match = null;
        boolean duplicate = false;
        for (Corpus.Dialogue row : candidates) {
            if (!hasSecond && first.key.length() < 7 && !row.first.equals(first.key)) {
                continue;
            }
            if (match == null) {
                match = row;
            } else if (!row.chinese.equals(match.chinese)) {
                return "";
            } else {
                duplicate = true;
            }
        }
        if (match == null || candidates.size() > Corpus.CANDIDATE_LIMIT
                || Corpus.hasPlaceholder(match.chinese)) {
            return "";
        }
        // Repeated dialogue can identify the translation while leaving its position open.
        if (duplicate) {
            return match.chinese;
        }
        if (position < 0 || !match.chapter.equals(rows.get(position).chapter)) {
            rows = corpus.chapter(match.chapter);
        }
        return accept(match.ordinal);
    }

    private int findUnique(Reading first, Reading second, int start, int end,
                           int minLength, float threshold) {
        boolean useFirst = first.key.length() >= minLength && first.score >= threshold;
        boolean useSecond = second.key.length() >= minLength && second.score >= threshold;
        int firstMatch = useFirst ? uniquePrefix(first.key, false, start, end) : NO_MATCH;
        int secondMatch = useSecond ? uniquePrefix(second.key, true, start, end) : NO_MATCH;
        if (firstMatch == NO_MATCH) {
            return secondMatch;
        }
        if (secondMatch == NO_MATCH) {
            return firstMatch;
        }
        int match = NO_MATCH;
        for (int i = start; i < end; i++) {
            Corpus.Dialogue row = rows.get(i);
            if (row.first.startsWith(first.key) && row.second.startsWith(second.key)) {
                if (match >= 0) {
                    return AMBIGUOUS;
                }
                match = i;
            }
        }
        return match == NO_MATCH ? AMBIGUOUS : match;
    }

    private int uniquePrefix(String key, boolean second, int start, int end) {
        int match = NO_MATCH;
        for (int i = start; i < end; i++) {
            Corpus.Dialogue row = rows.get(i);
            if ((second ? row.second : row.first).startsWith(key)) {
                if (match >= 0) {
                    return AMBIGUOUS;
                }
                match = i;
            }
        }
        return match;
    }

    private String accept(int match) {
        String chinese = rows.get(match).chinese;
        if (Corpus.hasPlaceholder(chinese)) {
            return "";
        }
        position = match;
        return chinese;
    }

    private int rightmostWhitePixel(Bitmap bitmap) {
        if (bitmap == null) {
            return -1;
        }
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (sourcePixels.length < width * height) {
            sourcePixels = new int[width * height];
        }
        bitmap.getPixels(sourcePixels, 0, width, 0, 0, width, height);
        int right = -1;
        int left = width;
        for (int y = height / 6; y < height * 5 / 6; y++) {
            for (int x = 0; x < width; x++) {
                int color = sourcePixels[y * width + x];
                if (((color >> 16) & 255) >= 253 && ((color >> 8) & 255) >= 253
                        && (color & 255) >= 253) {
                    right = Math.max(right, x);
                    left = Math.min(left, x);
                }
            }
        }
        // Dialogue uses solid-white glyphs and starts near the left edge of each crop.
        return left < width / 4 ? right : -1;
    }

    private Reading recognize(Bitmap bitmap, int width) throws OrtException {
        int resizedWidth = Math.max(8, Math.min(MAX_WIDTH,
                Math.round((float) HEIGHT * width / bitmap.getHeight())));
        Bitmap region = Bitmap.createBitmap(bitmap, 0, 0, width, bitmap.getHeight());
        Bitmap resized = Bitmap.createScaledBitmap(region, resizedWidth, HEIGHT, true);
        try {
            resized.getPixels(pixels, 0, resizedWidth, 0, 0, resizedWidth, HEIGHT);
        } finally {
            if (resized != region) {
                resized.recycle();
            }
            if (region != bitmap) {
                region.recycle();
            }
        }

        int plane = HEIGHT * resizedWidth;
        input.clear();
        input.limit(3 * plane);
        for (int i = 0; i < plane; i++) {
            int color = pixels[i];
            input.put(i, (color & 255) * CHANNEL_SCALE - 1f);
            input.put(i + plane, ((color >> 8) & 255) * CHANNEL_SCALE - 1f);
            input.put(i + 2 * plane, ((color >> 16) & 255) * CHANNEL_SCALE - 1f);
        }
        try (OnnxTensor tensor = OnnxTensor.createTensor(environment, input,
                new long[] {1, 3, HEIGHT, resizedWidth});
             OrtSession.Result result = session.run(Collections.singletonMap(inputName, tensor))) {
            float[][] values = ((float[][][]) result.get(0).getValue())[0];
            return decode(values);
        }
    }

    private Reading decode(float[][] values) {
        StringBuilder text = new StringBuilder();
        float confidence = 0f;
        int count = 0;
        int previous = -1;
        for (float[] frame : values) {
            int best = 0;
            for (int i = 1; i < frame.length; i++) {
                if (frame[i] > frame[best]) {
                    best = i;
                }
            }
            if (best > 0 && best != previous && best < alphabet.size()) {
                text.append(alphabet.get(best));
                confidence += frame[best];
                count++;
            }
            previous = best;
        }
        return count == 0 ? Reading.EMPTY : new Reading(text.toString().trim(), confidence / count);
    }

    private static byte[] readAsset(AssetManager assets, String name) throws IOException {
        try (InputStream data = assets.open(name);
             ByteArrayOutputStream bytes = new ByteArrayOutputStream(data.available())) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = data.read(buffer)) != -1) {
                bytes.write(buffer, 0, read);
            }
            return bytes.toByteArray();
        }
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            corpus.close();
            try {
                session.close();
            } catch (OrtException e) {
                Log.w(TAG, "Could not close recognizer", e);
            }
        }
    }

    private static final class Reading {
        static final Reading EMPTY = new Reading("", 0f);
        final String raw;
        final String key;
        final float score;

        Reading(String raw, float score) {
            this.raw = raw;
            this.key = Corpus.dialogueKey(raw);
            this.score = score;
        }
    }
}
