package app.kynthos.home;

import android.content.Context;
import android.util.Log;

import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;

/**
 * Resolves stream quality preset according to lookup precedence:
 * Game choice -> Network choice -> Global preference / Network default.
 * Applies battery saver transformation when triggered.
 */
public final class StreamResolver {
    private static final String TAG = "StreamResolver";

    public static final class Result {
        public final Preset preset;
        public final String source;
        public final Step capStep;
        public final Step step;
        public final boolean batterySaverActive;
        public final Step normalStep;

        public Result(Preset preset, String source, Step capStep, Step step, boolean batterySaverActive) {
            this(preset, source, capStep, step, batterySaverActive, step);
        }

        public Result(Preset preset, String source, Step capStep, Step step, boolean batterySaverActive, Step normalStep) {
            this.preset = preset;
            this.source = source;
            this.capStep = capStep;
            this.step = step;
            this.batterySaverActive = batterySaverActive;
            this.normalStep = normalStep != null ? normalStep : step;
        }
    }

    private StreamResolver() {}

    /** Parses preset string safely, or null if unknown. */
    public static Preset parsePreset(String text) {
        if (text == null) return null;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return null;
        try {
            return Preset.valueOf(trimmed.toUpperCase(java.util.Locale.US));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Formats a preset as the wire/storage lowercase string (e.g. "very_poor"), or null if null. */
    public static String formatPreset(Preset preset) {
        return preset == null ? null : preset.name().toLowerCase(java.util.Locale.US);
    }

    /** Display name for network key. */
    public static String networkDisplayName(String netKey) {
        if ("home".equals(netKey)) return "Home Wi-Fi";
        if (Hotspot.KEY.equals(netKey)) return "PC hotspot";
        if ("away".equals(netKey)) return "Away (Tailscale)";
        if ("mobile".equals(netKey)) return "Mobile data";
        if ("tv".equals(netKey)) return "this TV";
        return netKey != null ? netKey : "Unknown";
    }

    /**
     * Pure lookup hierarchy evaluation:
     * 1. PC per-game stream_profile (if valid VERY_GOOD/GOOD/OK/POOR/VERY_POOR)
     * 2. Game (if remGame on and not "net")
     * 3. Network (if remNet on)
     * 4. Global preference
     * 5. Default for network (hotspot -> VERY_GOOD, home/tv -> GOOD, away -> OK, mobile -> POOR)
     */
    public static Preset resolvePreset(boolean remGame, String gameQuality,
                                      boolean remNet, String netQuality,
                                      String globalQuality, String netKey) {
        return resolvePreset(null, remGame, gameQuality, remNet, netQuality, globalQuality, netKey);
    }

    public static Preset resolvePreset(String serverProfile,
                                      boolean remGame, String gameQuality,
                                      boolean remNet, String netQuality,
                                      String globalQuality, String netKey) {
        Preset server = parsePreset(serverProfile);
        if (server != null) {
            return server;
        }
        if (remGame && gameQuality != null && !gameQuality.isEmpty() && !"net".equalsIgnoreCase(gameQuality)) {
            Preset p = parsePreset(gameQuality);
            if (p != null) return p;
        }
        if (remNet && netQuality != null && !netQuality.isEmpty()) {
            Preset p = parsePreset(netQuality);
            if (p != null) return p;
        }
        if (globalQuality != null && !globalQuality.isEmpty()) {
            Preset p = parsePreset(globalQuality);
            if (p != null) return p;
        }
        if (Hotspot.KEY.equals(netKey)) {
            return Preset.VERY_GOOD;
        }
        if ("home".equals(netKey) || "tv".equals(netKey)) {
            return Preset.GOOD;
        }
        if ("away".equals(netKey)) {
            return Preset.OK;
        }
        return Preset.POOR;
    }

    /** Resolves stream configuration for launch given context and app UUID. */
    public static Result resolve(Context context, String appUuid) {
        StreamMigration.run(context);
        String serverProfile = (appUuid != null && !appUuid.isEmpty())
                ? StreamChoice.serverProfileForGame(context, appUuid) : null;
        return resolve(context, appUuid, serverProfile);
    }

    /** Resolves stream configuration with an explicit PC stream_profile override (nullable). */
    public static Result resolve(Context context, String appUuid, String serverProfile) {
        StreamMigration.run(context);
        Preset serverPreset = parsePreset(serverProfile);
        boolean remGame = StreamChoice.rememberPerGame(context);
        String gameQuality = (appUuid != null && !appUuid.isEmpty())
                ? StreamChoice.qualityForGame(context, appUuid) : null;
        boolean remNet = StreamChoice.rememberPerNetwork(context);
        String netKey = StreamChoice.qualityNetKey(context);
        String netQuality = StreamChoice.qualityForNetwork(context, netKey);
        String globalQuality = StreamChoice.qualityGlobal(context);

        Preset preset;
        String source;

        if (serverPreset != null) {
            preset = serverPreset;
            source = "pc_game_" + (appUuid == null ? "" : appUuid);
        } else if (remGame && gameQuality != null && !gameQuality.isEmpty() && !"net".equalsIgnoreCase(gameQuality)
                && parsePreset(gameQuality) != null) {
            preset = parsePreset(gameQuality);
            source = "game_" + appUuid;
        } else if (remNet && netQuality != null && parsePreset(netQuality) != null) {
            preset = parsePreset(netQuality);
            source = "net_" + networkDisplayName(netKey);
        } else if (globalQuality != null && parsePreset(globalQuality) != null) {
            preset = parsePreset(globalQuality);
            source = "global";
        } else {
            preset = resolvePreset(false, null, false, null, null, netKey);
            source = "default";
        }

        try {
            Log.i(TAG, "chosen=" + preset.name() + " by=" + source);
        } catch (Throwable ignored) {
        }

        return build(context, preset, source);
    }

    /**
     * The step a stream would start with for a preset, worked out exactly as {@link #resolve} does it (caps,
     * Auto's learned start, battery saver). The quick panel and picker use it to say what each choice sends.
     */
    public static Step startStepFor(Context context, Preset preset) {
        return build(context, preset, "preview").step;
    }

    private static Result build(Context context, Preset preset, String source) {
        boolean isTv = KynthosTv.isTv(context);
        ScreenType.Type screen = ScreenType.detect(context);
        Step rawProfile = StreamChoice.profileStep(context, screen, preset);
        int shortEdge = isTv ? 0 : StreamProfile.shortEdge(context);
        // 1440p is only ever asked for on purpose, so the panel decides, not the size the screen is set to.
        int limit = !isTv && rawProfile.height >= Hotspot.QHD_SHORT_EDGE ? StreamProfile.panelShortEdge(context) : shortEdge;
        Step capStep;
        if (preset == Preset.VERY_GOOD && !isTv) {
            boolean shows120 = Math.min(rawProfile.height, limit) >= Hotspot.QHD_SHORT_EDGE
                    ? Hotspot.screenSupports120At1440(context) : StreamFps.maxDisplayHz(context) >= StreamFps.MIN_HIGH_HZ;
            capStep = StreamPlan.fitVeryGood(rawProfile, limit, shows120);
        } else {
            capStep = StreamScreen.fit(rawProfile, StreamScreen.clampLadder(StreamPlan.ladder(isTv), limit), limit);
        }

        // Auto learning stays inside the chosen profile: starts at capStep and steps down/up under capStep.
        Step normalStep = StreamQuality.start(context, StreamProfile.qualityKey(context), isTv, capStep);
        if (!StreamPlan.isNoBetter(normalStep, capStep)) {
            normalStep = capStep;
        }

        Step step = normalStep;
        boolean batterySaverActive = false;
        if (BatterySaver.isTriggered(context)) {
            step = StreamPlan.applyBatterySaver(normalStep);
            batterySaverActive = true;
        }

        return new Result(preset, source, capStep, step, batterySaverActive, normalStep);
    }
}
