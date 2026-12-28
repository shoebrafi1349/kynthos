package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.Locale;

/**
 * Pure logic for wallpaper settings (round 45, section 2): parameter clamping,
 * palette validation, 16:9 crop geometry, and event payload formatting.
 */
final class WallpaperLogic {
    static final float DEFAULT_DIM = 0.45f;
    static final float DEFAULT_BLUR = 0.30f;
    /** The palette name for "Hour lamp" (round 52): the glows follow the time of day. Not one of the eight palettes. */
    static final String HOUR_LAMP = "hour";
    static final float TARGET_ASPECT = 16f / 9f;

    private static final Gson GSON = new Gson();

    private WallpaperLogic() {}

    /** Clamps dim value to 0.0 .. 1.0; falls back to default 0.45 on NaN. */
    static float clampDim(float dim) {
        if (Float.isNaN(dim)) return DEFAULT_DIM;
        return Math.max(0f, Math.min(1f, dim));
    }

    /** Clamps blur value to 0.0 .. 1.0; falls back to default 0.30 on NaN. */
    static float clampBlur(float blur) {
        if (Float.isNaN(blur)) return DEFAULT_BLUR;
        return Math.max(0f, Math.min(1f, blur));
    }

    /** Normalizes wallpaper type ("wash", "photo", "game", "mountain"); defaults to "wash". */
    static String normalizeType(String type) {
        if (type == null) return "wash";
        String t = type.trim().toLowerCase(Locale.US);
        if ("photo".equals(t)) return "photo";
        if ("mountain".equals(t)) return "mountain";
        if ("game".equals(t) || "game_art".equals(t)) return "game";
        return "wash";
    }

    /** Normalizes palette name to lowercase; null or "random" yields null (random wash); "hour" is the Hour lamp. */
    static String normalizePalette(String palette) {
        if (palette == null) return null;
        String p = palette.trim().toLowerCase(Locale.US);
        if (p.isEmpty() || "random".equals(p)) return null;
        if (HOUR_LAMP.equals(p)) return HOUR_LAMP;
        return isValidPalette(p) ? p : null;
    }

    /** Checks whether the name matches one of the eight approved palettes. */
    static boolean isValidPalette(String name) {
        if (name == null) return false;
        String lower = name.trim().toLowerCase(Locale.US);
        for (String valid : WashLogic.PALETTE_NAMES) {
            if (valid.equals(lower)) return true;
        }
        return false;
    }

    /** Formats slider summary, e.g. "Dim 45 percent · Blur 30 percent". */
    static String formatDimBlurLabel(float dim, float blur) {
        int dimPct = Math.round(clampDim(dim) * 100f);
        int blurPct = Math.round(clampBlur(blur) * 100f);
        return String.format(Locale.US, "Dim %d percent · Blur %d percent", dimPct, blurPct);
    }

    /**
     * Calculates the center-crop rectangle for a 16:9 frame from source dimensions.
     * Returns an int array [left, top, width, height].
     */
    static int[] calculateCenterCrop(int srcW, int srcH, float targetAspect) {
        if (srcW <= 0 || srcH <= 0) return new int[]{0, 0, 0, 0};
        float aspect = targetAspect > 0f ? targetAspect : TARGET_ASPECT;
        float srcAspect = (float) srcW / (float) srcH;

        int cropW;
        int cropH;
        if (srcAspect > aspect) {
            // Source is wider than target aspect ratio: crop sides
            cropH = srcH;
            cropW = Math.max(1, Math.round(srcH * aspect));
        } else {
            // Source is taller than target aspect ratio: crop top/bottom
            cropW = srcW;
            cropH = Math.max(1, Math.round(srcW / aspect));
        }

        int left = Math.max(0, (srcW - cropW) / 2);
        int top = Math.max(0, (srcH - cropH) / 2);
        return new int[]{left, top, cropW, cropH};
    }

    /** Largest power-of-two sample size that covers max target dimensions. */
    static int calculateSampleSize(int srcW, int srcH, int maxW, int maxH) {
        int sample = 1;
        if (srcW <= 0 || srcH <= 0 || maxW <= 0 || maxH <= 0) return sample;
        while ((srcW / (sample * 2)) >= maxW && (srcH / (sample * 2)) >= maxH) {
            sample *= 2;
        }
        return sample;
    }

    /** Serializes a Choice object into a JSON string. */
    static String choiceToJson(WallpaperStore.Choice choice) {
        JsonObject o = new JsonObject();
        if (choice != null) {
            o.addProperty("type", choice.type);
            if (choice.palette != null) o.addProperty("palette", choice.palette);
            o.addProperty("dim", choice.dim);
            o.addProperty("blur", choice.blur);
        } else {
            o.addProperty("type", "wash");
            o.addProperty("dim", DEFAULT_DIM);
            o.addProperty("blur", DEFAULT_BLUR);
        }
        return GSON.toJson(o);
    }

    /** Deserializes a JSON string into a Choice object. */
    static WallpaperStore.Choice choiceFromJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new WallpaperStore.Choice("wash", null, DEFAULT_DIM, DEFAULT_BLUR);
        }
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            String type = o.has("type") && o.get("type").isJsonPrimitive()
                    ? o.get("type").getAsString() : "wash";
            String palette = o.has("palette") && o.get("palette").isJsonPrimitive()
                    ? o.get("palette").getAsString() : null;
            float dim = o.has("dim") && o.get("dim").isJsonPrimitive()
                    ? o.get("dim").getAsFloat() : DEFAULT_DIM;
            float blur = o.has("blur") && o.get("blur").isJsonPrimitive()
                    ? o.get("blur").getAsFloat() : DEFAULT_BLUR;
            return new WallpaperStore.Choice(type, palette, dim, blur);
        } catch (Exception e) {
            return new WallpaperStore.Choice("wash", null, DEFAULT_DIM, DEFAULT_BLUR);
        }
    }
}
