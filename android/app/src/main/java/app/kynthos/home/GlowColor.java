package app.kynthos.home;

/**
 * The glow colour of the glass focus slab (round 19, screen 1): taken from the focused game's art, so
 * Elden Ring glows gold and Black Myth glows ember. The art is shrunk to a handful of pixels first;
 * this class turns those pixels into one vivid, TV-safe colour (design system section 5: "the game's
 * own colour, clamped to a vivid range"). Pure maths, no Android classes, so it is unit tested.
 */
final class GlowColor {
    /** Saturation and brightness are pulled into this range so a dull or near-black cover still glows. */
    static final float MIN_SATURATION = 0.55f;
    static final float MIN_VALUE = 0.78f;
    /** Art with less average colour than this is treated as grey: the theme's accent is used instead. */
    private static final float GREY_LIMIT = 0.12f;

    private GlowColor() {}

    /**
     * The glow for these ARGB pixels, or {@code fallback} when the art has no real colour (or there are no
     * pixels). Each pixel counts by its own saturation, so the colourful part of a cover wins over its dark
     * or white background.
     */
    static int fromPixels(int[] argb, int fallback) {
        if (argb == null || argb.length == 0) return fallback;
        double x = 0, y = 0, weightSum = 0, satSum = 0;
        for (int p : argb) {
            float[] hsv = hsv((p >> 16) & 0xFF, (p >> 8) & 0xFF, p & 0xFF);
            double w = hsv[1] * hsv[2];
            double rad = Math.toRadians(hsv[0]);
            x += Math.cos(rad) * w;
            y += Math.sin(rad) * w;
            weightSum += w;
            satSum += hsv[1];
        }
        if (weightSum <= 0 || satSum / argb.length < GREY_LIMIT) return fallback;
        double hue = Math.toDegrees(Math.atan2(y, x));
        if (hue < 0) hue += 360;
        float s = (float) Math.max(MIN_SATURATION, Math.min(1.0, satSum / argb.length * 1.4));
        return rgb((float) hue, s, Math.max(MIN_VALUE, 0.9f));
    }

    /** Hue 0-360, saturation 0-1, value 0-1 of an RGB colour. */
    static float[] hsv(int r, int g, int b) {
        float rf = r / 255f, gf = g / 255f, bf = b / 255f;
        float max = Math.max(rf, Math.max(gf, bf));
        float min = Math.min(rf, Math.min(gf, bf));
        float d = max - min;
        float h;
        if (d == 0) h = 0;
        else if (max == rf) h = 60f * (((gf - bf) / d) % 6f);
        else if (max == gf) h = 60f * (((bf - rf) / d) + 2f);
        else h = 60f * (((rf - gf) / d) + 4f);
        if (h < 0) h += 360f;
        return new float[]{h, max == 0 ? 0 : d / max, max};
    }

    /** An opaque ARGB colour from hue 0-360, saturation and value. */
    static int rgb(float h, float s, float v) {
        float c = v * s;
        float hp = (h % 360f) / 60f;
        float xx = c * (1f - Math.abs(hp % 2f - 1f));
        float r1 = 0, g1 = 0, b1 = 0;
        if (hp < 1) { r1 = c; g1 = xx; }
        else if (hp < 2) { r1 = xx; g1 = c; }
        else if (hp < 3) { g1 = c; b1 = xx; }
        else if (hp < 4) { g1 = xx; b1 = c; }
        else if (hp < 5) { r1 = xx; b1 = c; }
        else { r1 = c; b1 = xx; }
        float m = v - c;
        int r = Math.round((r1 + m) * 255), g = Math.round((g1 + m) * 255), b = Math.round((b1 + m) * 255);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
