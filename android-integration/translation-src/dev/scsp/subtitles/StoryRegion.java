package dev.scsp.subtitles;

import android.graphics.Bitmap;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;

/** Matches the letterboxed ADV layout and tracks changes in its outlined dialogue. */
final class StoryRegion {
    private static final int BASE_WIDTH = 1920;
    private static final int BASE_HEIGHT = 1080;
    private static final int CROP_X = 453;
    private static final int CROP_WIDTH = 300;
    private static final int CROP_HEIGHT = 57;
    private static final int FIRST_Y = 844;
    private static final int SECOND_Y = 895;
    private static final int SPEAKER_Y = 780;
    private static final int SPEAKER_HEIGHT = 48;
    private static final int MASK_SAMPLES_PER_ROW = (CROP_WIDTH - 6) / 2;
    private static final int MASK_SAMPLES = MASK_SAMPLES_PER_ROW * ((CROP_HEIGHT - 5) / 2);
    private static final int MASK_WORDS = (2 * MASK_SAMPLES + 63) / 64;
    private static final int SPEAKER_MASK_WORDS = (MASK_SAMPLES_PER_ROW * ((SPEAKER_HEIGHT - 5) / 2)
            + 63) / 64;

    enum State {
        OUTSIDE, EMPTY, UNCHANGED, CHANGED
    }

    private final int[] first = new int[CROP_WIDTH * CROP_HEIGHT];
    private final int[] second = new int[CROP_WIDTH * CROP_HEIGHT];
    private final int[] speaker = new int[CROP_WIDTH * SPEAKER_HEIGHT];
    private final int[] bitmapPixels = new int[CROP_WIDTH * CROP_HEIGHT];
    private final int[] xOffsets = new int[CROP_WIDTH];
    private final int[] firstOffsets = new int[CROP_HEIGHT];
    private final int[] secondOffsets = new int[CROP_HEIGHT];
    private final int[] speakerOffsets = new int[SPEAKER_HEIGHT];
    private final long[] mask = new long[MASK_WORDS];
    private final long[] previousMask = new long[MASK_WORDS];
    private final long[] speakerMask = new long[SPEAKER_MASK_WORDS];
    private final long[] previousSpeakerMask = new long[SPEAKER_MASK_WORDS];
    private int[] rowPixels = new int[0];
    private int cachedWidth;
    private int cachedHeight;
    private int cachedStride;
    private int previousInk;
    private int secondLineInk;
    private int speakerInk;
    private long speakerVersion;
    private boolean confirmed;

    State sample(ByteBuffer pixels, int stride, int width, int height, StoryPanel panel) {
        if (height < 360 || Math.abs(width * 9L - height * 16L) > height / 2L
                || !darkBar(pixels, stride, width, height, 54)
                || !darkBar(pixels, stride, width, height, 1030)) {
            reset();
            return State.OUTSIDE;
        }
        if (!confirmed && !hasDivider(pixels, stride, width, height)) {
            return State.OUTSIDE;
        }
        if (panel != null && hasPlaybackControls(pixels, stride, width, height)) {
            reset();
            return State.OUTSIDE;
        }
        updateOffsets(stride, width, height);

        readCrop(pixels, firstOffsets, first, panel);
        readCrop(pixels, secondOffsets, second, panel);
        Arrays.fill(mask, 0);
        int ink = addInkMask(first, 0, mask);
        if (ink < 16) {
            previousInk = 0;
            secondLineInk = 0;
            if (confirmed && hasPlaybackControls(pixels, stride, width, height)) {
                reset();
                return State.OUTSIDE;
            }
            return confirmed ? State.EMPTY : State.OUTSIDE;
        }
        confirmed = true;
        secondLineInk = addInkMask(second, MASK_SAMPLES, mask);
        ink += secondLineInk;

        if (sameInk(mask, previousMask, ink, previousInk, 88)) {
            return State.UNCHANGED;
        }
        previousInk = ink;
        System.arraycopy(mask, 0, previousMask, 0, MASK_WORDS);
        readCrop(pixels, speakerOffsets, speaker, panel);
        Arrays.fill(speakerMask, 0);
        int newSpeakerInk = addInkMask(speaker, 0, speakerMask);
        if (newSpeakerInk < 10) {
            speakerInk = 0;
        } else if (!sameInk(speakerMask, previousSpeakerMask, newSpeakerInk, speakerInk, 80)) {
            speakerVersion++;
            speakerInk = newSpeakerInk;
            System.arraycopy(speakerMask, 0, previousSpeakerMask, 0, SPEAKER_MASK_WORDS);
        }
        return State.CHANGED;
    }

    private static boolean sameInk(long[] current, long[] previous, int ink, int oldInk, int threshold) {
        if (oldInk == 0) {
            return false;
        }
        int overlap = 0;
        for (int i = 0; i < current.length; i++) {
            overlap += Long.bitCount(current[i] & previous[i]);
        }
        return 200 * overlap >= threshold * (ink + oldInk);
    }

    void reset() {
        previousInk = 0;
        secondLineInk = 0;
        speakerInk = 0;
        confirmed = false;
    }

    boolean hasSecondLine() {
        return secondLineInk >= 16;
    }

    Bitmap firstCrop() {
        return cropBitmap(first);
    }

    Bitmap secondCrop() {
        return cropBitmap(second);
    }

    long speakerVersion() {
        return speakerInk == 0 ? 0 : speakerVersion;
    }

    Bitmap speakerCrop() {
        return cropBitmap(speaker);
    }

    private Bitmap cropBitmap(int[] pixels) {
        for (int i = 0; i < pixels.length; i++) {
            bitmapPixels[i] = 0xff000000 | (pixels[i] >>> 8);
        }
        return Bitmap.createBitmap(bitmapPixels, CROP_WIDTH, pixels.length / CROP_WIDTH,
                Bitmap.Config.ARGB_8888);
    }

    private static int scale(int coordinate, int size, int base) {
        return (coordinate * size + base / 2) / base;
    }

    private static boolean darkBar(ByteBuffer pixels, int stride, int width, int height, int baseline) {
        int row = scale(baseline, height, BASE_HEIGHT) * stride;
        int dark = 0;
        for (int x = 120; x <= 1800; x += 120) {
            if (brightness(pixels.getInt(row + scale(x, width, BASE_WIDTH) * 4)) < 60) {
                dark++;
            }
        }
        return dark >= 12;
    }

    private static boolean hasDivider(ByteBuffer pixels, int stride, int width, int height) {
        int center = scale(832, height, BASE_HEIGHT);
        int spacing = Math.max(1, scale(2, height, BASE_HEIGHT));
        for (int y = center - spacing; y <= center + spacing; y++) {
            int brighter = 0;
            for (int x = 530; x <= 1430; x += 16) {
                int offset = y * stride + scale(x, width, BASE_WIDTH) * 4;
                int light = brightness(pixels.getInt(offset));
                int background = Math.max(brightness(pixels.getInt(offset - spacing * stride)),
                        brightness(pixels.getInt(offset + spacing * stride)));
                if (light - background >= 12 && ++brighter >= 16) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasPlaybackControls(ByteBuffer pixels, int stride, int width, int height) {
        int center = scale(782, height, BASE_HEIGHT);
        int spacing = Math.max(1, scale(4, height, BASE_HEIGHT));
        for (int y = center - spacing; y <= center + spacing; y++) {
            if (sliderPoints(pixels, stride, width, y, spacing, 96, 420) >= 18
                    && sliderPoints(pixels, stride, width, y, spacing, 1580, 1865) >= 18) {
                return true;
            }
        }
        return false;
    }

    private static int sliderPoints(ByteBuffer pixels, int stride, int width, int y, int spacing,
                                    int left, int right) {
        int bright = 0;
        for (int x = left; x < right; x += 12) {
            int offset = y * stride + scale(x, width, BASE_WIDTH) * 4;
            int value = brightness(pixels.getInt(offset));
            int surround = Math.max(brightness(pixels.getInt(offset - spacing * stride)),
                    brightness(pixels.getInt(offset + spacing * stride)));
            if (value - surround >= 18) {
                bright++;
            }
        }
        return bright;
    }

    private void updateOffsets(int stride, int width, int height) {
        if (cachedWidth == width && cachedHeight == height && cachedStride == stride) {
            return;
        }
        cachedWidth = width;
        cachedHeight = height;
        cachedStride = stride;
        for (int x = 0; x < CROP_WIDTH; x++) {
            xOffsets[x] = sampleCoordinate(CROP_X + x, width, BASE_WIDTH);
        }
        for (int y = 0; y < CROP_HEIGHT; y++) {
            firstOffsets[y] = sampleCoordinate(FIRST_Y + y, height, BASE_HEIGHT) * stride;
            secondOffsets[y] = sampleCoordinate(SECOND_Y + y, height, BASE_HEIGHT) * stride;
        }
        for (int y = 0; y < SPEAKER_HEIGHT; y++) {
            speakerOffsets[y] = sampleCoordinate(SPEAKER_Y + y, height, BASE_HEIGHT) * stride;
        }
        rowPixels = new int[xOffsets[CROP_WIDTH - 1] - xOffsets[0] + 1];
    }

    private static int sampleCoordinate(int coordinate, int size, int base) {
        return (2 * coordinate + 1) * size / (2 * base);
    }

    private void readCrop(ByteBuffer pixels, int[] offsets, int[] destination, StoryPanel panel) {
        int start = xOffsets[0];
        int i = 0;
        if ((cachedStride & 3) == 0) {
            IntBuffer words = pixels.asIntBuffer();
            for (int offset : offsets) {
                words.position(offset / 4 + start);
                if (cachedWidth == BASE_WIDTH) {
                    words.get(destination, i, CROP_WIDTH);
                    i += CROP_WIDTH;
                } else {
                    words.get(rowPixels);
                    for (int x : xOffsets) {
                        destination[i++] = rowPixels[x - start];
                    }
                }
            }
        } else {
            for (int offset : offsets) {
                for (int x : xOffsets) {
                    destination[i++] = pixels.getInt(offset + x * 4);
                }
            }
        }
        if (panel != null) {
            int index = 0;
            for (int offset : offsets) {
                int y = offset / cachedStride;
                for (int x : xOffsets) {
                    destination[index] = panel.sourcePixel(destination[index], x, y);
                    index++;
                }
            }
        }
    }

    private static int addInkMask(int[] pixels, int index, long[] output) {
        int ink = 0;
        for (int y = 3; y < pixels.length / CROP_WIDTH - 3; y += 2) {
            int row = y * CROP_WIDTH;
            for (int x = 3; x < CROP_WIDTH - 3; x += 2, index++) {
                int pixel = pixels[row + x];
                if ((pixel >>> 24) < 178 || ((pixel >>> 16) & 255) < 178
                        || ((pixel >>> 8) & 255) < 178) {
                    continue;
                }
                boolean outlinedHorizontally = brightness(pixels[row + x - 3]) <= 320
                        && brightness(pixels[row + x + 3]) <= 320;
                boolean outlinedVertically = brightness(pixels[row + x - 3 * CROP_WIDTH]) <= 320
                        && brightness(pixels[row + x + 3 * CROP_WIDTH]) <= 320;
                if (outlinedHorizontally || outlinedVertically) {
                    output[index / 64] |= 1L << (index % 64);
                    ink++;
                }
            }
        }
        return ink;
    }

    private static int brightness(int rgba) {
        return (rgba >>> 24) + ((rgba >>> 16) & 255) + ((rgba >>> 8) & 255);
    }
}
