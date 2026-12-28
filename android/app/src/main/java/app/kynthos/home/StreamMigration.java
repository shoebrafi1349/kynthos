package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import app.kynthos.home.StreamPlan.Network;
import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One-time migrations for stream preferences:
 * 1) Legacy TV bitrate pins ("kynthos_stream_quality") -> GOOD/OK/POOR presets.
 * 2) Pre-profile presets ("kynthos_stream_choice": AUTO/SHARP/BALANCED/SMOOTH/CUSTOM) -> GOOD/OK/POOR/VERY_POOR,
 *    copying any saved Custom step into the detected screen type's Good profile, and dropping
 *    the old adjustable battery-saver threshold key.
 * 3) Removed "halo" network keys ("quality_net_halo", "preset_halo", per network+screen, etc.) -> "home"
 *    only when "home" has no saved value, then deletes the "halo" key.
 */
final class StreamMigration {
    private static final String PREFS = "kynthos_stream_quality";
    private static final String FLAG = "plan_migrated";
    private static final String KEY_PIN = "pin_";
    private static final String KEY_CAP = "cap_";
    private static final String KEY_AUTO = "auto";
    /** The profile name the old code kept the TV's pin under. */
    private static final String OLD_TV_NAME = "TV";

    static final String KEY_PROFILES_MIGRATED = "profiles_migrated_v1";
    static final String KEY_HALO_MIGRATED = "halo_migrated_v1";

    private StreamMigration() {}

    /** The TV preset whose bitrate is nearest an old pin; the leaner one when it is exactly between two. */
    static Preset presetForOldPin(int pinKbps) {
        Preset best = Preset.POOR;
        long bestGap = Long.MAX_VALUE;
        for (Preset p : new Preset[]{Preset.POOR, Preset.OK, Preset.GOOD}) {
            long gap = Math.abs((long) StreamPlan.presetStep(p, true, null).kbps - pinKbps);
            if (gap < bestGap) {
                best = p;
                bestGap = gap;
            }
        }
        return best;
    }

    /**
     * Pure preset string mapping for one-time migration:
     * SHARP or AUTO (at home) -> GOOD, AUTO (away) -> OK, BALANCED -> OK, SMOOTH -> POOR, CUSTOM -> GOOD.
     * Already-migrated GOOD/OK/POOR/VERY_POOR values are preserved. Unknown values return null.
     */
    static Preset migratePreset(String raw, boolean isHome) {
        if (raw == null) return null;
        String norm = raw.trim().toUpperCase(Locale.US);
        switch (norm) {
            case "VERY_GOOD":
                return Preset.VERY_GOOD;
            case "GOOD":
            case "SHARP":
            case "CUSTOM":
                return Preset.GOOD;
            case "AUTO":
                return isHome ? Preset.GOOD : Preset.OK;
            case "OK":
            case "BALANCED":
                return Preset.OK;
            case "POOR":
            case "SMOOTH":
                return Preset.POOR;
            case "VERY_POOR":
                return Preset.VERY_POOR;
            default:
                return null;
        }
    }

    /** Lowercase quality string version of {@link #migratePreset(String, boolean)}, preserving "net" for games. */
    static String migrateQualityValue(String raw, boolean isHome, boolean allowNet) {
        if (raw == null) return null;
        String norm = raw.trim().toLowerCase(Locale.US);
        if (allowNet && "net".equals(norm)) return "net";
        Preset mapped = migratePreset(norm, isHome);
        return mapped != null ? mapped.name().toLowerCase(Locale.US) : null;
    }

    /** Runs legacy TV pin migration once per install. */
    static void run(Context c) {
        SharedPreferences q = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!q.getBoolean(FLAG, false)) {
            int tvPin = Math.max(q.getInt(KEY_PIN + OLD_TV_NAME, 0), q.getInt(KEY_PIN + Network.TV.key, 0));
            SharedPreferences.Editor e = q.edit().putBoolean(FLAG, true);
            for (String k : q.getAll().keySet()) {
                if (k.startsWith(KEY_PIN) || k.startsWith(KEY_CAP)) e.remove(k);
            }
            if (tvPin > 0 && KynthosTv.isTv(c)) {
                StreamChoice.setPreset(c, Network.TV, presetForOldPin(tvPin));
                e.putBoolean(KEY_AUTO, true);
            }
            e.apply();
        }
        migrateHaloToHome(c);
        migrateProfiles(c);
    }

    /**
     * Maps any stored "halo" choice key (per network and per network+screen) to its "home" equivalent,
     * or null when {@code key} is not a halo choice key.
     */
    static String haloTargetKey(String key) {
        if (key == null) return null;
        String[] exactOrPrefixed = {
                StreamChoice.KEY_QUALITY_NET_PREFIX,
                "preset_",
                StreamChoice.KEY_PROFILE_PREFIX,
                "custom_",
                "locked_",
                StreamChoice.KEY_LEARNED,
                StreamChoice.KEY_FIX_UNDO,
                StreamChoice.KEY_FIX_SESSION
        };
        for (String prefix : exactOrPrefixed) {
            String halo = prefix + "halo";
            if (key.equals(halo)) return prefix + "home";
            if (key.startsWith(halo + "_") || key.startsWith(halo + "-")) {
                return prefix + "home" + key.substring(halo.length());
            }
        }
        return null;
    }

    /**
     * Pure idempotent halo->home migration on a preference map: moves each "halo" choice key to its
     * "home" key ONLY when "home" has no saved value, then removes the halo key.
     */
    static Map<String, Object> migrateHaloMap(Map<String, ?> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (source == null) return out;
        if (Boolean.TRUE.equals(source.get(KEY_HALO_MIGRATED))) {
            out.putAll(source);
            return out;
        }
        for (Map.Entry<String, ?> entry : source.entrySet()) {
            if (haloTargetKey(entry.getKey()) == null) {
                out.put(entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<String, ?> entry : source.entrySet()) {
            String target = haloTargetKey(entry.getKey());
            if (target != null && !out.containsKey(target) && entry.getValue() != null) {
                out.put(target, entry.getValue());
            }
        }
        out.put(KEY_HALO_MIGRATED, Boolean.TRUE);
        return out;
    }

    /**
     * One-time, idempotent migration moving any stored "halo" choice (per network and per
     * network+screen) to "home" only when "home" has no saved value, then deleting the halo key.
     */
    static void migrateHaloToHome(Context c) {
        SharedPreferences prefs = StreamChoice.prefs(c);
        if (prefs.getBoolean(KEY_HALO_MIGRATED, false)) return;

        Map<String, ?> all = prefs.getAll();
        SharedPreferences.Editor e = prefs.edit().putBoolean(KEY_HALO_MIGRATED, true);
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            String haloKey = entry.getKey();
            String targetKey = haloTargetKey(haloKey);
            if (targetKey == null) continue;
            if (!prefs.contains(targetKey)) {
                Object val = entry.getValue();
                if (val instanceof String) e.putString(targetKey, (String) val);
                else if (val instanceof Boolean) e.putBoolean(targetKey, (Boolean) val);
                else if (val instanceof Integer) e.putInt(targetKey, (Integer) val);
                else if (val instanceof Long) e.putLong(targetKey, (Long) val);
                else if (val instanceof Float) e.putFloat(targetKey, (Float) val);
            }
            e.remove(haloKey);
        }
        e.apply();
    }

    /**
     * One-time migration from legacy presets (AUTO/SHARP/BALANCED/SMOOTH/CUSTOM) to GOOD/OK/POOR/VERY_POOR
     * stream profiles. Copies any custom step into the detected screen type's Good profile.
     */
    static void migrateProfiles(Context c) {
        SharedPreferences prefs = StreamChoice.prefs(c);
        if (prefs.getBoolean(KEY_PROFILES_MIGRATED, false)) return;

        SharedPreferences.Editor e = prefs.edit().putBoolean(KEY_PROFILES_MIGRATED, true);
        boolean hadCustomChoice = false;
        Step copiedCustom = null;

        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("preset_")) {
                String netPart = key.substring("preset_".length());
                boolean isHome = "home".equals(netPart) || "tv".equals(netPart);
                String raw = prefs.getString(key, null);
                if ("CUSTOM".equalsIgnoreCase(raw)) hadCustomChoice = true;
                Preset mapped = migratePreset(raw, isHome);
                if (mapped != null) e.putString(key, mapped.name());
            } else if (StreamChoice.KEY_QUALITY_GLOBAL.equals(key)) {
                String raw = prefs.getString(key, null);
                if ("custom".equalsIgnoreCase(raw)) hadCustomChoice = true;
                String mapped = migrateQualityValue(raw, true, false);
                if (mapped != null) e.putString(key, mapped);
            } else if (key.startsWith(StreamChoice.KEY_QUALITY_NET_PREFIX)) {
                String netPart = key.substring(StreamChoice.KEY_QUALITY_NET_PREFIX.length());
                boolean isHome = "home".equals(netPart) || "tv".equals(netPart);
                String raw = prefs.getString(key, null);
                if ("custom".equalsIgnoreCase(raw)) hadCustomChoice = true;
                String mapped = migrateQualityValue(raw, isHome, false);
                if (mapped != null) e.putString(key, mapped);
            } else if (key.startsWith(StreamChoice.KEY_QUALITY_GAME_PREFIX)) {
                String raw = prefs.getString(key, null);
                if ("custom".equalsIgnoreCase(raw)) hadCustomChoice = true;
                String mapped = migrateQualityValue(raw, true, true);
                if (mapped != null) e.putString(key, mapped);
            }
        }

        if (hadCustomChoice) {
            ScreenType.Type screen = ScreenType.detect(c);
            Network[] order = screen == ScreenType.Type.TV
                    ? new Network[]{Network.TV, Network.HOME, Network.OTHER_WIFI, Network.MOBILE}
                    : new Network[]{Network.HOME, Network.OTHER_WIFI, Network.MOBILE, Network.TV};
            for (Network n : order) {
                String rawStep = prefs.getString("custom_" + n.key, null);
                Step parsed = Step.parse(rawStep, screen.shape);
                if (parsed != null) {
                    copiedCustom = new Step(parsed.height, parsed.fps, parsed.kbps, screen.shape);
                    break;
                }
            }
            if (copiedCustom != null) {
                String profileKey = StreamChoice.profilePrefKey(screen, Preset.GOOD);
                if (!prefs.contains(profileKey)) {
                    e.putString(profileKey, copiedCustom.serialize());
                }
            }
        }

        e.remove(StreamChoice.KEY_BATTERY_SAVER_THRESHOLD);
        e.apply();
    }
}
