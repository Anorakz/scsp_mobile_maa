package dev.scsp.subtitles;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.text.Layout;

import java.util.ArrayList;
import java.util.List;

/** Prepares local replacement surfaces from an overlay-free capture. */
final class UiLabelStyle {
    private static final int MAX_PATCH_PIXELS = 96_000;
    private final int fontPixels;
    private final int fontWeight;
    final int ink;
    final int shadow;
    final Layout.Alignment alignment;
    final Bitmap backdrop;
    final Rect bounds;

    private UiLabelStyle(int fontPixels, int fontWeight, int ink, int shadow,
                         Layout.Alignment alignment, Bitmap backdrop, Rect bounds) {
        this.fontPixels = fontPixels;
        this.fontWeight = fontWeight;
        this.ink = ink;
        this.shadow = shadow;
        this.alignment = alignment;
        this.backdrop = backdrop;
        this.bounds = bounds;
    }

    int fontPixels() {
        return fontPixels;
    }

    int fontWeight() {
        return fontWeight;
    }

    static List<ScreenTranslator.Label> apply(Bitmap frame, List<ScreenTranslator.Label> labels,
                                             boolean home, float windowOpacity) {
        boolean storyMenu = labels.stream().anyMatch(label -> label.zh.equals("第零集")
                && label.box.left < frame.getWidth() * 0.14f
                && label.box.bottom < frame.getHeight() * 0.21f);
        boolean download = labels.stream().anyMatch(label -> label.zh.equals("最新数据下载"));
        List<ScreenTranslator.Label> styled = new ArrayList<>(labels.size());
        for (ScreenTranslator.Label label : labels) {
            UiLabelStyle style = sample(frame, label, home, storyMenu, download, windowOpacity);
            styled.add(style == null ? label : new ScreenTranslator.Label(label.box, label.jp, label.zh, style));
        }
        return styled;
    }

    private static UiLabelStyle sample(Bitmap frame, ScreenTranslator.Label label, boolean home,
                                       boolean storyMenu, boolean download, float windowOpacity) {
        Rect originalBox = label.box;
        int screenHeight = frame.getHeight();
        boolean nav = home && originalBox.centerY() >= screenHeight * 0.93f && isNavigation(label.jp);
        boolean sidebar = storyMenu && originalBox.right < frame.getWidth() * 0.22f;
        Rect box = new Rect(originalBox);
        int margin = Math.max(2, screenHeight / 360);
        if (nav) expandNavigation(box, label.jp, frame.getWidth());
        box.inset(-margin, -margin);
        int width = box.width(), height = box.height();
        if (height < 8 || width < 8 || (long) width * height > MAX_PATCH_PIXELS
                || box.left < 0 || box.top < 3 || box.right > frame.getWidth()
                || box.bottom + 3 > frame.getHeight()) {
            return null;
        }

        boolean paragraph = label.zh.indexOf('\n') >= 0
                || (height > screenHeight * 0.050f && width > height * 4 && label.zh.length() >= 15);
        boolean downloadOption = download && originalBox.left < frame.getWidth() * 0.35f
                && originalBox.centerY() > screenHeight * 0.33f
                && originalBox.centerY() < screenHeight * 0.69f;
        Layout.Alignment alignment = sidebar || paragraph || downloadOption ? Layout.Alignment.ALIGN_NORMAL
                : Layout.Alignment.ALIGN_CENTER;

        int[] above = sampleRows(frame, box.left, box.top - 3, width);
        int[] below = sampleRows(frame, box.left, box.bottom, width);
        if (!nav && !sidebar && noisy(above, below)) {
            return null;
        }

        int center = width / 2;
        int tone = brightness(above[center]) + brightness(below[center]);
        boolean bluePanel = bluePanel(above[center]) && bluePanel(below[center]);
        boolean light = tone >= 260 && !bluePanel;
        int ink = nav ? 0xff005775 : light ? 0xff253640 : 0xfff8fbff;
        int shadow = nav ? 0xfff8fdff : bluePanel ? 0xff175679 : Color.TRANSPARENT;
        int size = nav ? Math.round(screenHeight * 0.026f)
                : Math.round(originalBox.height() * (paragraph ? 0.42f : 0.82f));
        int weight = nav ? 600 : sidebar || label.zh.length() <= 8 ? 500 : 400;
        Bitmap patch = patch(frame, box, above, below, windowOpacity, nav);
        return new UiLabelStyle(size, weight, ink, shadow, alignment, patch, box);
    }

    private static boolean isNavigation(String japanese) {
        switch (japanese) {
            case "キャラクター": case "ドレスオーダー": case "ストーリー":
            case "ショップ": case "ガシャ": case "ライブ":
                return true;
            default:
                return false;
        }
    }

    private static void expandNavigation(Rect box, String title, int width) {
        int left, right;
        switch (title) {
            case "キャラクター": left = 342; right = 424; break;
            case "ドレスオーダー": left = 436; right = 533; break;
            case "ストーリー": left = 548; right = 623; break;
            case "ショップ": left = 653; right = 718; break;
            case "ガシャ": left = 753; right = 822; break;
            case "ライブ": left = 882; right = 941; break;
            default: return;
        }
        box.left = Math.min(box.left, width * left / 1000);
        box.right = Math.max(box.right, width * right / 1000);
    }

    private static boolean bluePanel(int color) {
        return Color.blue(color) - Color.red(color) >= 60 && Color.green(color) - Color.red(color) >= 40;
    }

    private static int[] sampleRows(Bitmap frame, int left, int top, int width) {
        int[] samples = new int[width * 3];
        frame.getPixels(samples, 0, width, left, top, width, 3);
        for (int x = 0; x < width; x++) {
            int a = samples[x], b = samples[x + width], c = samples[x + 2 * width];
            int ya = brightness(a), yb = brightness(b), yc = brightness(c);
            if ((ya <= yb && yb <= yc) || (yc <= yb && yb <= ya)) samples[x] = b;
            else if ((ya <= yc && yc <= yb) || (yb <= yc && yc <= ya)) samples[x] = c;
        }
        return samples;
    }

    private static boolean noisy(int[] above, int[] below) {
        int width = above.length / 3;
        int changes = 0;
        int prior = 0;
        int step = Math.max(1, width / 12);
        for (int x = 0; x < width; x += step) {
            int top = brightness(above[x]), bottom = brightness(below[x]);
            int average = (top + bottom) / 2;
            if (Math.abs(top - bottom) > 58 || (x > 0 && Math.abs(average - prior) > 32)) {
                changes++;
            }
            prior = average;
        }
        return changes >= 5;
    }

    private static Bitmap patch(Bitmap frame, Rect box, int[] above, int[] below,
                                float opacity, boolean navigation) {
        int width = box.width(), height = box.height();
        int[] pixels = new int[width * height];
        frame.getPixels(pixels, 0, width, box.left, box.top, width, height);
        float originalWeight = 1f - opacity;
        // Pick one reachable range per label. A coherent surface prevents
        // the contrast correction from tracing the shape of the source glyphs.
        int darkest = 255;
        int brightest = 0;
        for (int y = 2; y < height - 2; y += 2) {
            for (int x = 2; x < width - 2; x += 2) {
                int value = brightness(pixels[y * width + x]);
                darkest = Math.min(darkest, value);
                brightest = Math.max(brightest, value);
            }
        }
        int lightLimit = Math.min(255, Math.round(255 * opacity + darkest * originalWeight) + 6);
        int darkLimit = Math.max(0, Math.round(brightest * originalWeight) - 4);
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int original = pixels[row + x];
                int a = topSample(above[x], below[x], navigation), b = below[x];
                int targetR = interpolate(Color.red(a), Color.red(b), y, height);
                int targetG = interpolate(Color.green(a), Color.green(b), y, height);
                int targetB = interpolate(Color.blue(a), Color.blue(b), y, height);
                int edge = Math.min(Math.min(x + 1, width - x), Math.min(y + 1, height - y));
                float core = Math.min(1f, edge / 6f);
                core = core * core * (3f - 2f * core);
                int r = channel(featherTone(targetR, darkLimit, lightLimit, core), Color.red(original), opacity, originalWeight);
                int g = channel(featherTone(targetG, darkLimit, lightLimit, core), Color.green(original), opacity, originalWeight);
                int blue = channel(featherTone(targetB, darkLimit, lightLimit, core), Color.blue(original), opacity, originalWeight);
                pixels[row + x] = Color.argb(Math.round(255 * core), r, g, blue);
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
    }

    private static int topSample(int above, int below, boolean navigation) {
        return navigation && brightness(below) - brightness(above) > 45 ? below : above;
    }

    private static float featherTone(int value, int darkLimit, int lightLimit, float amount) {
        return value + (Math.max(darkLimit, Math.min(lightLimit, value)) - value) * amount;
    }

    private static int interpolate(int a, int b, int y, int height) {
        return a + (b - a) * y / (height - 1);
    }

    private static int channel(float target, int original, float opacity, float originalWeight) {
        return Math.max(0, Math.min(255, Math.round((target - originalWeight * original) / opacity)));
    }

    private static int brightness(int rgb) {
        return (Color.red(rgb) * 54 + Color.green(rgb) * 183 + Color.blue(rgb) * 19) / 256;
    }
}
