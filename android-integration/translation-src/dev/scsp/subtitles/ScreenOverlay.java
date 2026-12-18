package dev.scsp.subtitles;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.View;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Draws translated text in the original screen-space rectangles. */
final class ScreenOverlay extends View {
    private static final int MARKER_SIZE = 2;
    private final Paint backdrop = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Typeface MEDIUM = Build.VERSION.SDK_INT >= 28
            ? Typeface.create(Typeface.DEFAULT, 500, false) : Typeface.DEFAULT;
    private static final Typeface SEMIBOLD = Build.VERSION.SDK_INT >= 28
            ? Typeface.create(Typeface.DEFAULT, 600, false) : MEDIUM;
    private final Paint marker = new Paint();
    private final List<Placement> placements = new ArrayList<>();
    private StoryPanel storyPanel;
    private boolean captureBlank;
    private int captureToken;

    ScreenOverlay(Context context) {
        super(context);
        backdrop.setColor(0xf0111318);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setLabels(List<ScreenTranslator.Label> labels, Rect viewport) {
        storyPanel = null;
        placements.clear();
        for (ScreenTranslator.Label label : labels) {
            UiLabelStyle style = label.uiStyle;
            Rect box = new Rect(style == null ? label.box : style.bounds);
            if (!box.intersect(viewport) || box.width() < 3 || box.height() < 3
                    || label.zh.isEmpty()) {
                continue;
            }
            box.offset(-viewport.left, -viewport.top);
            float pad = Math.min(box.height() * 0.12f, box.width() * 0.08f);
            int contentWidth = Math.max(1, box.width() - Math.round(2 * pad));
            TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            if (style == null) {
                paint.setColor(Color.WHITE);
                paint.setTypeface(Typeface.DEFAULT_BOLD);
                paint.setShadowLayer(1f, 0f, 1f, Color.BLACK);
            } else {
                paint.setTextLocale(Locale.SIMPLIFIED_CHINESE);
                paint.setColor(style.ink);
                paint.setTypeface(style.fontWeight() == 600 ? SEMIBOLD
                        : style.fontWeight() == 500 ? MEDIUM : Typeface.DEFAULT);
                if (style.shadow != Color.TRANSPARENT) {
                    paint.setShadowLayer(Math.max(0.65f, style.fontPixels() / 22f), 0f, 0f, style.shadow);
                }
            }
            float size = style == null ? Math.max(4f, box.height() * 0.84f) : style.fontPixels();
            Layout.Alignment alignment = style == null ? Layout.Alignment.ALIGN_CENTER : style.alignment;
            StaticLayout text;
            do {
                paint.setTextSize(size);
                text = StaticLayout.Builder.obtain(label.zh, 0, label.zh.length(), paint, contentWidth)
                        .setAlignment(alignment)
                        .setIncludePad(false)
                        .build();
                if (text.getHeight() <= box.height()) {
                    break;
                }
                size *= style == null ? 0.84f : 0.90f;
            } while (size >= (style == null ? 3f : 4f));
            placements.add(new Placement(box, text, (box.width() - contentWidth) * 0.5f, pad,
                    style == null ? null : style.backdrop));
        }
        invalidate();
    }

    void setStoryPanel(StoryPanel panel) {
        placements.clear();
        storyPanel = panel;
        invalidate();
    }

    Point setCaptureMarker(int token) {
        captureBlank = true;
        captureToken = token;
        invalidate();
        int[] location = new int[2];
        getLocationOnScreen(location);
        return new Point(location[0] + markerX(getWidth()), location[1] + markerY(getHeight()));
    }

    void clearCaptureMarker() {
        if (captureBlank) {
            captureBlank = false;
            invalidate();
        }
    }

    static boolean hasCaptureMarker(ByteBuffer pixels, int stride, int width, int height, int token, Point location) {
        if (location == null || location.x < 0 || location.x + 2 * MARKER_SIZE >= width
                || location.y < 0 || location.y + MARKER_SIZE > height) return false;
        int offset = location.y * stride + location.x * 4;
        int left = pixels.getInt(offset);
        int right = pixels.getInt(offset + MARKER_SIZE * 4);
        int magenta = token % 2 == 0 ? left : right;
        int green = token % 2 == 0 ? right : left;
        return (magenta >>> 24) - (green >>> 24) > 100
                && ((magenta >>> 8) & 255) - ((green >>> 8) & 255) > 100
                && ((green >>> 16) & 255) - ((magenta >>> 16) & 255) > 100;
    }

    static void removeCaptureMarker(Bitmap frame, Point location) {
        int left = location.x;
        int top = location.y;
        int end = left + 2 * MARKER_SIZE;
        for (int y = top; y < top + MARKER_SIZE; y++) {
            int base = frame.getPixel(end, y);
            for (int x = left; x < end; x++) {
                frame.setPixel(x, y, base);
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (captureBlank) {
            // The capture worker waits for this token in the projected pixels.
            // A timestamp alone can still point to a frame with the old labels.
            boolean even = captureToken % 2 == 0;
            int x = markerX(getWidth());
            int y = markerY(getHeight());
            drawMarker(canvas, x, y, even ? Color.MAGENTA : Color.GREEN);
            drawMarker(canvas, x + MARKER_SIZE, y, even ? Color.GREEN : Color.MAGENTA);
            return;
        }
        if (storyPanel != null) {
            canvas.drawBitmap(storyPanel.bitmap, 0, 0, null);
            return;
        }
        for (Placement placement : placements) {
            RectF box = placement.box;
            if (placement.surface != null) {
                canvas.drawBitmap(placement.surface, null, box, null);
            } else {
                canvas.drawRoundRect(box, placement.radius, placement.radius, backdrop);
            }
            canvas.save();
            canvas.clipRect(box);
            canvas.translate(box.left + placement.inset,
                    box.top + (box.height() - placement.text.getHeight()) * 0.5f);
            placement.text.draw(canvas);
            canvas.restore();
        }
    }

    private static int markerX(int width) {
        return width / 2 - MARKER_SIZE;
    }

    private static int markerY(int height) {
        return height / 64;
    }

    private void drawMarker(Canvas canvas, int x, int y, int color) {
        marker.setColor(color);
        canvas.drawRect(x, y, x + MARKER_SIZE, y + MARKER_SIZE, marker);
    }

    private static final class Placement {
        final RectF box;
        final StaticLayout text;
        final float inset;
        final float radius;

        final Bitmap surface;

        Placement(Rect bounds, StaticLayout text, float inset, float radius, Bitmap surface) {
            box = new RectF(bounds);
            this.text = text;
            this.inset = inset;
            this.radius = radius;
            this.surface = surface;
        }
    }
}
