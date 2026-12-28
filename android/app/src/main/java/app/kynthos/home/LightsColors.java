package app.kynthos.home;

import java.util.Locale;

/**
 * Pure colour maths helpers for Lights Plus (no Android dependencies so they are unit tested).
 */
final class LightsColors {
    static final int FALLBACK_BLUE = 0xFF3B82F6;
    static final String FALLBACK_HEX = "#3B82F6";

    private LightsColors() {}

    /**
     * Returns the colour-wheel opposite (HSL hue + 180 degrees, keeping saturation and lightness)
     * of {@code argb}, or {@code #3B82F6} when the input is near grey, white, or black
     * ({@code S < 0.15}, {@code L < 0.1}, or {@code L > 0.9}).
     */
    static int opposite(int argb) {
        float r = ((argb >> 16) & 0xFF) / 255f;
        float g = ((argb >> 8) & 0xFF) / 255f;
        float b = (argb & 0xFF) / 255f;

        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float l = (max + min) / 2f;
        float d = max - min;

        if (d == 0f || l < 0.1f || l > 0.9f) {
            return FALLBACK_BLUE;
        }

        float s = l > 0.5f ? d / (2f - max - min) : d / (max + min);
        if (s < 0.15f) {
            return FALLBACK_BLUE;
        }

        float h;
        if (max == r) {
            h = (g - b) / d + (g < b ? 6f : 0f);
        } else if (max == g) {
            h = (b - r) / d + 2f;
        } else {
            h = (r - g) / d + 4f;
        }
        h /= 6f;

        float hOpp = (h + 0.5f) % 1f;
        float q = l < 0.5f ? l * (1f + s) : l + s - l * s;
        float p = 2f * l - q;

        int r8 = clampByte(Math.round(hueToRgb(p, q, hOpp + 1f / 3f) * 255f));
        int g8 = clampByte(Math.round(hueToRgb(p, q, hOpp) * 255f));
        int b8 = clampByte(Math.round(hueToRgb(p, q, hOpp - 1f / 3f) * 255f));
        return 0xFF000000 | (r8 << 16) | (g8 << 8) | b8;
    }

    /** Convenience wrapper for {@code #RRGGBB} strings, returning uppercase {@code #RRGGBB}. */
    static String oppositeHex(String hex) {
        String norm = LightsPlusLogic.normalizeHex(hex, null);
        if (norm == null) return FALLBACK_HEX;
        int argb = 0xFF000000 | Integer.parseInt(norm.substring(1), 16);
        return toHex(opposite(argb));
    }

    static String toHex(int argb) {
        return String.format(Locale.US, "#%06X", argb & 0x00FFFFFF);
    }

    private static float hueToRgb(float p, float q, float t) {
        if (t < 0f) t += 1f;
        if (t > 1f) t -= 1f;
        if (t < 1f / 6f) return p + (q - p) * 6f * t;
        if (t < 1f / 2f) return q;
        if (t < 2f / 3f) return p + (q - p) * (2f / 3f - t) * 6f;
        return p;
    }

    private static int clampByte(int v) {
        return Math.max(0, Math.min(255, v));
    }
}
