package dev.scsp.subtitles;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.nio.ByteBuffer;
import java.util.Locale;

/** A dialogue surface with a known color contribution to the captured game pixels. */
final class StoryPanel {
    private static final int BLUE_MARKER = 0xff54cfe9;
    private static final int GOLD_MARKER = 0xffedcc64;
    private static final int BLUE = 0xffb4e3ef;
    private static final Typeface NAME_FONT = Build.VERSION.SDK_INT >= 28
            ? Typeface.create(Typeface.DEFAULT, 600, false) : Typeface.DEFAULT_BOLD;
    final Rect bounds;
    final Bitmap bitmap;
    final float opacity;
    private final int[] colors;
    private final int opacityByte;
    private final boolean even;

    private StoryPanel(Rect bounds, Bitmap bitmap, int[] colors, int opacityByte, boolean even) {
        this.bounds = bounds;
        this.bitmap = bitmap;
        this.colors = colors;
        this.opacityByte = opacityByte;
        this.opacity = opacityByte / 255f;
        this.even = even;
    }

    static Rect bounds(int width, int height) {
        return new Rect(width * 425 / 1920, height * 768 / 1080,
                width * 1491 / 1920, height * 965 / 1080);
    }

    static int[] readSource(ByteBuffer pixels, int stride, Rect region, StoryPanel visible) {
        int width = region.width();
        int[] result = new int[width * region.height()];
        int index = 0;
        for (int y = region.top; y < region.bottom; y++) {
            int offset = y * stride + region.left * 4;
            for (int x = region.left; x < region.right; x++, offset += 4) {
                int rgba = pixels.getInt(offset);
                if (visible != null) rgba = visible.sourcePixel(rgba, x, y);
                result[index++] = 0xff000000 | (rgba >>> 8);
            }
        }
        return result;
    }

    static StoryPanel draw(Rect bounds, int[] source, String dialogue, String speaker,
                           float allowedOpacity, int token) {
        int width = bounds.width(), height = bounds.height();
        float scale = height / 197f;
        int opacityByte = Math.max(1, (int) (255 * Math.min(0.8f, allowedOpacity)));
        int remaining = 255 - opacityByte;
        boolean even = (token & 1) == 0;
        Bitmap layer = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        layer.setDensity(Bitmap.DENSITY_NONE);
        Canvas canvas = new Canvas(layer);
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(0xff728c9a);
        canvas.drawRoundRect(0, 0, width, height, 14 * scale, 14 * scale, fill);
        fill.setColor(0xff39474f);
        float rim = Math.max(1f, 2 * scale);
        canvas.drawRoundRect(rim, rim, width - rim, height - rim, 12 * scale, 12 * scale, fill);
        fill.setColor(0xff435461);
        canvas.drawRoundRect(14 * scale, 13 * scale, width - 14 * scale, 60 * scale,
                7 * scale, 7 * scale, fill);
        fill.setColor(0xff688392);
        canvas.drawRect(32 * scale, 63 * scale, width - 32 * scale, 64 * scale, fill);
        fill.setColor(0xff7dcae0);
        if (!speaker.isEmpty()) {
            canvas.drawRoundRect(31 * scale, 25 * scale, 35 * scale, 48 * scale,
                    2 * scale, 2 * scale, fill);
        }
        drawText(canvas, speaker, 47 * scale, 15 * scale, 48 * scale,
                width - (int) (83 * scale), 30 * scale, 21 * scale, BLUE, NAME_FONT);
        drawText(canvas, dialogue, 35 * scale, 71 * scale, height - 79 * scale,
                width - (int) (70 * scale), 37 * scale, 21 * scale, 0xfff7fafb, Typeface.DEFAULT);

        int[] colors = new int[width * height];
        layer.getPixels(colors, 0, width, 0, 0, width, height);
        for (int i = 0; i < colors.length; i++) {
            int intended = colors[i];
            if (Color.alpha(intended) == 255) {
                int original = source[i];
                colors[i] = Color.rgb(
                        layerChannel(Color.red(intended), Color.red(original), opacityByte, remaining),
                        layerChannel(Color.green(intended), Color.green(original), opacityByte, remaining),
                        layerChannel(Color.blue(intended), Color.blue(original), opacityByte, remaining));
            }
        }
        // Two paired pixels inside the border identify which rendered panel is in a frame.
        writeMarkers(colors, width, height, even);
        layer.setPixels(colors, 0, width, 0, 0, width, height);
        return new StoryPanel(bounds, layer, colors, opacityByte, even);
    }

    private static void drawText(Canvas canvas, String value, float x, float y, float availableHeight,
                                 int width, float size, float minSize, int color, Typeface face) {
        if (value.isEmpty() || width <= 0) return;
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextLocale(Locale.SIMPLIFIED_CHINESE);
        paint.setColor(color);
        paint.setTypeface(face);
        StaticLayout layout;
        do {
            paint.setTextSize(size);
            layout = StaticLayout.Builder.obtain(value, 0, value.length(), paint, width)
                    .setIncludePad(false)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .build();
            if (layout.getHeight() <= availableHeight) break;
            size *= 0.90f;
        } while (size >= minSize);
        canvas.save();
        canvas.clipRect(x, y, x + width, y + availableHeight);
        canvas.translate(x, y);
        layout.draw(canvas);
        canvas.restore();
    }

    private static int layerChannel(int desired, int original, int opacity, int remaining) {
        return clamp((255 * desired - remaining * original + opacity / 2) / opacity);
    }

    private static int markerX(int width) {
        return width - 17;
    }

    private static int markerY(int height) {
        return Math.max(3, height / 8);
    }

    private static void writeMarkers(int[] pixels, int width, int height, boolean even) {
        int start = markerY(height) * width + markerX(width);
        for (int y = 0; y < 2; y++) {
            int row = start + y * width;
            for (int x = 0; x < 4; x++) {
                pixels[row + x] = ((x < 2) == even) ? BLUE_MARKER : GOLD_MARKER;
            }
        }
    }

    boolean isInFrame(ByteBuffer frame, int stride, int width, int height) {
        if (bounds.right > width || bounds.bottom > height) return false;
        int x = bounds.left + markerX(bounds.width());
        int y = bounds.top + markerY(bounds.height());
        for (int row = 0; row < 2; row++) {
            int base = (y + row) * stride + x * 4;
            int first = frame.getInt(base);
            int second = frame.getInt(base + 8);
            int blue = even ? first : second;
            int gold = even ? second : first;
            if ((gold >>> 24) - (blue >>> 24) < 62
                    || ((blue >>> 8) & 255) - ((gold >>> 8) & 255) < 40) return false;
        }
        return true;
    }

    int sourcePixel(int rgba, int x, int y) {
        if (!bounds.contains(x, y)) return rgba;
        int layer = colors[(y - bounds.top) * bounds.width() + x - bounds.left];
        int effective = (opacityByte * Color.alpha(layer) + 127) / 255;
        int remaining = 255 - effective;
        int red = undo(rgba >>> 24, Color.red(layer), effective, remaining);
        int green = undo((rgba >>> 16) & 255, Color.green(layer), effective, remaining);
        int blue = undo((rgba >>> 8) & 255, Color.blue(layer), effective, remaining);
        return (red << 24) | (green << 16) | (blue << 8) | 255;
    }

    private static int undo(int rendered, int layer, int alpha, int remaining) {
        int value = clamp((255 * rendered - alpha * layer + remaining / 2) / remaining);
        return value >= 251 ? 255 : value;
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }
}
