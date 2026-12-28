package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;

/**
 * What the person chose for the stream plan, and what Auto quality learned, kept per network key
 * ("home", "other", "mobile", "tv"): the preset, a custom step, a step locked from the quick panel
 * and the learned step. The decisions live in {@link StreamPlan}; this only reads and writes them.
 */
final class StreamChoice {
    private static final String PREFS = "kynthos_stream_choice";
    private static final String KEY_PRESET = "preset_";
    private static final String KEY_CUSTOM = "custom_";
    private static final String KEY_LOCKED = "locked_";
    /** The learned steps are forgotten with the version (see StreamQuality), so the prefix is shared. */
    static final String KEY_LEARNED = "learned_";
    static final String KEY_FIX_UNDO = "fix_undo_";
    static final String KEY_FIX_SESSION = "fix_session_";

    // Stream profile & Round 81 preference keys
    static final String KEY_PROFILE_PREFIX = "profile_";
    static final String KEY_LAST_LAUNCH_NET = "last_launch_net";
    static final String KEY_LAST_PROBE_RTT = "last_probe_rtt";
    static final String KEY_LAST_PROBE_LOSS = "last_probe_loss";
    static final String KEY_LAST_PROBE_TIER = "last_probe_tier";
    static final String KEY_QUALITY_GLOBAL = "quality_global";
    static final String KEY_REMEMBER_PER_NETWORK = "remember_per_network";
    static final String KEY_REMEMBER_PER_GAME = "remember_per_game";
    static final String KEY_QUALITY_NET_PREFIX = "quality_net_";
    static final String KEY_QUALITY_GAME_PREFIX = "quality_game_";
    static final String KEY_SERVER_PROFILE_PREFIX = "server_profile_";
    static final String KEY_BATTERY_SAVER_ENABLED = "battery_saver_enabled";
    static final String KEY_BATTERY_SAVER_THRESHOLD = "battery_saver_threshold";
    static final String KEY_BATTERY_SAVER_HEAT = "battery_saver_heat";
    static final String KEY_AUTO_CEILING_MBPS = "auto_ceiling_mbps";
    static final String KEY_NVENC_PRESET = "nvenc_preset";

    private StreamChoice() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------ network

    /** The TV is always "tv"; a phone is home, other Wi-Fi or Ethernet, or mobile data (everything else). */
    static StreamPlan.Network network(Context c) {
        if (KynthosTv.isTv(c)) return StreamPlan.Network.TV;
        if (StreamProfile.atHome(c)) return StreamPlan.Network.HOME;
        return isWifiOrEthernet(c) ? StreamPlan.Network.OTHER_WIFI : StreamPlan.Network.MOBILE;
    }

    /** Any Wi-Fi or Ethernet network, not only the active one (a VPN is the active network when it is on). */
    private static boolean isWifiOrEthernet(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (cm == null) return false;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The system's estimate of the active network's downlink in kbps; 0 when unknown. On Wi-Fi and Ethernet the
     * estimate is a fixed guess, not a measurement (a Note 20 on an 866 Mbps link reports 6,460 kbps, which capped
     * every stream at 720p 45 fps 4 Mb/s, 2026-11-28), so on the home network it counts as unknown: the loss-based
     * Auto Quality still steps a weak link down. It is kept on other Wi-Fi and on mobile data.
     */
    static int downlinkKbps(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network n = cm == null ? null : cm.getActiveNetwork();
        NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
        if (caps == null) return 0;
        // The trusted home network (and the TV on it) is judged by the stream's own loss, not by the guess. Other
        // Wi-Fi (a hotel, a cafe) and mobile data keep the system figure. A VPN being the active network does not
        // matter: the home test looks at the real networks.
        StreamPlan.Network net = network(c);
        boolean trustedLan = net == StreamPlan.Network.HOME || net == StreamPlan.Network.TV;
        return usableDownlinkKbps(trustedLan, caps.getLinkDownstreamBandwidthKbps());
    }

    /** The downlink to cap the start with: unknown (0) on the trusted home network, the system figure otherwise. */
    static int usableDownlinkKbps(boolean trustedLan, int systemKbps) {
        return trustedLan ? 0 : Math.max(0, systemKbps);
    }

    // ------------------------------------------------------------ preset and custom

    static Preset preset(Context c, StreamPlan.Network n) {
        StreamMigration.run(c);
        // The network the phone is on now answers with what the stream will really use (per game, per network or
        // the one choice, see StreamResolver), so every screen agrees with the stream.
        if (n == network(c) && !RESOLVING.get()) {
            RESOLVING.set(true);
            try {
                return StreamResolver.resolve(c, null).preset;
            } finally {
                RESOLVING.set(false);
            }
        }
        String saved = prefs(c).getString(KEY_PRESET + n.key, null);
        if (saved != null) {
            Preset parsed = StreamResolver.parsePreset(saved);
            if (parsed != null) return parsed;
        }
        return StreamPlan.defaultPreset(n);
    }

    static void setPreset(Context c, StreamPlan.Network n, Preset preset) {
        prefs(c).edit().putString(KEY_PRESET + n.key, preset.name()).apply();
    }

    /**
     * A plain choice on a screen: saves the preset and drops what the last choice left behind (a
     * locked step and what Auto quality learned, also the 120 fps one), so the next start is the
     * new preset's step and Auto quality starts over from it.
     */
    static void choose(Context c, StreamPlan.Network n, Preset preset) {
        setPreset(c, n, preset);
        if (n == network(c)) {
            // The store the stream reads (StreamResolver): this network's choice, or the one choice for all.
            String q = preset.name().toLowerCase(java.util.Locale.US);
            if (rememberPerNetwork(c)) setQualityForNetwork(c, qualityNetKey(c), q);
            else setQualityGlobal(c, q);
        }
        setLocked(c, n, null);
        setLearned(c, n.key, null);
        setLearned(c, n.key + "-120", null);
        if (n == StreamPlan.Network.HOME) setLearned(c, Hotspot.KEY, null);
    }

    /**
     * Back to the person's own choice: drops the lock and what Auto quality learned, so the next
     * start is the preset's step again. The quick panel's "cap" row does this.
     */
    static void returnToChoice(Context c, StreamPlan.Network n) {
        choose(c, n, preset(c, n));
    }

    static String profilePrefKey(ScreenType.Type screen, Preset preset) {
        ScreenType.Type s = screen == null ? ScreenType.Type.PHONE : screen;
        Preset p = preset == null ? Preset.OK : preset;
        return KEY_PROFILE_PREFIX + s.key + "_" + p.name().toLowerCase(java.util.Locale.US);
    }

    /** Saved editable step for a screen type and profile preset, or that profile's default. */
    static Step profileStep(Context c, ScreenType.Type screen, Preset preset) {
        StreamMigration.run(c);
        ScreenType.Type s = screen == null ? ScreenType.Type.PHONE : screen;
        Preset p = preset == null ? Preset.OK : preset;
        Step saved = Step.parse(prefs(c).getString(profilePrefKey(s, p), null), s.shape);
        return saved != null ? saved : StreamPlan.defaultStep(s, p);
    }

    /** Saves an edited step for a screen type and profile preset, clearing Auto learned/locked on active network. */
    static void setProfileStep(Context c, ScreenType.Type screen, Preset preset, Step step) {
        ScreenType.Type s = screen == null ? ScreenType.Type.PHONE : screen;
        Preset p = preset == null ? Preset.OK : preset;
        if (step == null) {
            prefs(c).edit().remove(profilePrefKey(s, p)).apply();
            return;
        }
        Step normalized = new Step(step.height, step.fps, step.kbps, s.shape);
        put(c, profilePrefKey(s, p), normalized);
        if (s == ScreenType.detect(c)) {
            StreamPlan.Network active = network(c);
            setLocked(c, active, null);
            setLearned(c, active.key, null);
            setLearned(c, active.key + "-120", null);
            if (active == StreamPlan.Network.HOME) setLearned(c, Hotspot.KEY, null);
        }
    }

    static void resetProfile(Context c, ScreenType.Type screen, Preset preset) {
        setProfileStep(c, screen, preset, null);
    }

    /** What a step saved without a shape meant: the TV's steps are 16:9, a phone's are its own shape. */
    private static StreamPlan.Shape legacyShape(boolean isTv) {
        return isTv ? StreamPlan.Shape.STANDARD : StreamPlan.Shape.NATIVE;
    }

    /** Legacy helper for TV custom panel: returns saved step or active TV profile step. */
    static Step custom(Context c, StreamPlan.Network n) {
        StreamMigration.run(c);
        Step legacy = Step.parse(prefs(c).getString(KEY_CUSTOM + n.key, null), legacyShape(n == StreamPlan.Network.TV));
        if (legacy != null) return legacy;
        ScreenType.Type screen = n == StreamPlan.Network.TV ? ScreenType.Type.TV : ScreenType.detect(c);
        return profileStep(c, screen, preset(c, n));
    }

    /** Saves a step into legacy custom slot (null forgets it). */
    static void setCustom(Context c, StreamPlan.Network n, Step step) {
        put(c, KEY_CUSTOM + n.key, step);
    }

    /** Updates the current profile for this network from the TV panel's custom editor. */
    static void saveCustom(Context c, StreamPlan.Network n, Step step) {
        ScreenType.Type screen = n == StreamPlan.Network.TV ? ScreenType.Type.TV : ScreenType.detect(c);
        Preset active = preset(c, n);
        setProfileStep(c, screen, active, step);
        setCustom(c, n, step);
    }

    /** True while preset() is resolving, so a nested call reads the saved preset. */
    private static final ThreadLocal<Boolean> RESOLVING = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return false;
        }
    };

    static Step cap(Context c, StreamPlan.Network n) {
        return cap(c, n, preset(c, n));
    }

    /** The cap for a preset already known (clamped to screen short edge when applicable). */
    static Step cap(Context c, StreamPlan.Network n, Preset preset) {
        boolean tv = n == StreamPlan.Network.TV;
        ScreenType.Type screen = tv ? ScreenType.Type.TV : ScreenType.detect(c);
        Step raw = profileStep(c, screen, preset);
        int shortEdge = tv ? 0 : StreamProfile.shortEdge(c);
        return StreamScreen.fit(raw, StreamScreen.clampLadder(StreamPlan.ladder(tv), shortEdge), shortEdge);
    }

    // ------------------------------------------------------------ locked and learned

    /** The step locked from the quick panel for this network, or null. */
    static Step locked(Context c, StreamPlan.Network n) {
        return Step.parse(prefs(c).getString(KEY_LOCKED + n.key, null), legacyShape(n == StreamPlan.Network.TV));
    }

    /** Locks a step (null unlocks). A lock can be leaner than the cap but never better. */
    static void setLocked(Context c, StreamPlan.Network n, Step step) {
        put(c, KEY_LOCKED + n.key, step);
    }

    /** What Auto quality learned under this key (a network key, or "home-120"), or null. */
    static Step learned(Context c, String key) {
        StreamQuality.syncVersion(c);
        boolean tv = key.startsWith(StreamPlan.Network.TV.key);
        return Step.parse(prefs(c).getString(KEY_LEARNED + key, null), legacyShape(tv));
    }

    static void setLearned(Context c, String key, Step step) {
        StreamQuality.syncVersion(c); // a write must not survive a version change it has not seen yet
        put(c, KEY_LEARNED + key, step);
    }

    /** The step saved for undo before Fix my stream stepped down, or null. */
    static Step fixUndo(Context c, StreamPlan.Network n) {
        return Step.parse(prefs(c).getString(KEY_FIX_UNDO + n.key, null), legacyShape(n == StreamPlan.Network.TV));
    }

    /** Saves or clears the Fix my stream undo step. */
    static void setFixUndo(Context c, StreamPlan.Network n, Step s) {
        put(c, KEY_FIX_UNDO + n.key, s);
    }

    /** True if the active locked step was set by Fix my stream. */
    static boolean isFixSession(Context c, StreamPlan.Network n) {
        return prefs(c).getBoolean(KEY_FIX_SESSION + n.key, false);
    }

    /** Sets or clears the Fix my stream session lock flag. */
    static void setFixSession(Context c, StreamPlan.Network n, boolean active) {
        prefs(c).edit().putBoolean(KEY_FIX_SESSION + n.key, active).apply();
    }

    private static void put(Context c, String key, Step step) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (step == null) e.remove(key);
        else e.putString(key, step.serialize());
        e.apply();
    }

    // ------------------------------------------------------------ Round 81 additions

    static String defaultNetQuality(String netKey) {
        if (Hotspot.KEY.equals(netKey)) return "very_good";
        if ("home".equals(netKey) || "halo".equals(netKey) || "tv".equals(netKey)) return "good";
        if ("away".equals(netKey)) return "ok";
        return "poor";
    }

    static String qualityGlobal(Context c) {
        StreamMigration.run(c);
        return prefs(c).getString(KEY_QUALITY_GLOBAL, "good");
    }

    static void setQualityGlobal(Context c, String quality) {
        prefs(c).edit().putString(KEY_QUALITY_GLOBAL, quality).apply();
    }

    static boolean rememberPerNetwork(Context c) {
        return prefs(c).getBoolean(KEY_REMEMBER_PER_NETWORK, true);
    }

    static void setRememberPerNetwork(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_REMEMBER_PER_NETWORK, on).apply();
    }

    static boolean rememberPerGame(Context c) {
        return prefs(c).getBoolean(KEY_REMEMBER_PER_GAME, true);
    }

    static void setRememberPerGame(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_REMEMBER_PER_GAME, on).apply();
    }

    static String qualityForNetwork(Context c, String netKey) {
        StreamMigration.run(c);
        return prefs(c).getString(KEY_QUALITY_NET_PREFIX + netKey, defaultNetQuality(netKey));
    }

    static void setQualityForNetwork(Context c, String netKey, String quality) {
        prefs(c).edit().putString(KEY_QUALITY_NET_PREFIX + netKey, quality).apply();
    }

    static String qualityForGame(Context c, String appUuid) {
        StreamMigration.run(c);
        if (appUuid == null || appUuid.isEmpty()) return "net";
        return prefs(c).getString(KEY_QUALITY_GAME_PREFIX + appUuid, "net");
    }

    static void setQualityForGame(Context c, String appUuid, String quality) {
        if (appUuid == null || appUuid.isEmpty()) return;
        prefs(c).edit().putString(KEY_QUALITY_GAME_PREFIX + appUuid, quality).apply();
    }

    static String serverProfileForGame(Context c, String appUuid) {
        if (c == null || appUuid == null || appUuid.isEmpty()) return null;
        return prefs(c).getString(KEY_SERVER_PROFILE_PREFIX + appUuid, null);
    }

    static void setServerProfileForGame(Context c, String appUuid, String profile) {
        if (c == null || appUuid == null || appUuid.isEmpty()) return;
        StreamPlan.Preset parsed = StreamResolver.parsePreset(profile);
        SharedPreferences.Editor e = prefs(c).edit();
        if (parsed == null) {
            e.remove(KEY_SERVER_PROFILE_PREFIX + appUuid);
        } else {
            e.putString(KEY_SERVER_PROFILE_PREFIX + appUuid, parsed.name().toLowerCase(java.util.Locale.US));
        }
        e.apply();
    }

    /** Replaces cached PC per-game stream_profile overrides from the latest library list. */
    static void syncServerProfiles(Context c, java.util.List<KynthosApi.LibraryEntry> games) {
        if (c == null || games == null) return;
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet()) {
            if (k.startsWith(KEY_SERVER_PROFILE_PREFIX)) {
                e.remove(k);
            }
        }
        for (KynthosApi.LibraryEntry g : games) {
            if (g == null || g.apollo_uuid == null || g.apollo_uuid.isEmpty()) continue;
            StreamPlan.Preset parsed = StreamResolver.parsePreset(g.stream_profile);
            if (parsed != null) {
                e.putString(KEY_SERVER_PROFILE_PREFIX + g.apollo_uuid, parsed.name().toLowerCase(java.util.Locale.US));
            }
        }
        e.apply();
    }

    static boolean batterySaverEnabled(Context c) {
        return prefs(c).getBoolean(KEY_BATTERY_SAVER_ENABLED, true);
    }

    static void setBatterySaverEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_BATTERY_SAVER_ENABLED, on).apply();
    }

    /** Fixed 15% threshold per battery-saver rule (kept for legacy callers). */
    static int batterySaverThreshold(Context c) {
        StreamMigration.run(c);
        return BatterySaver.THRESHOLD_PERCENT;
    }

    static boolean batterySaverHeat(Context c) {
        return prefs(c).getBoolean(KEY_BATTERY_SAVER_HEAT, true);
    }

    static void setBatterySaverHeat(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_BATTERY_SAVER_HEAT, on).apply();
    }

    static int autoCeilingMbps(Context c) {
        return prefs(c).getInt(KEY_AUTO_CEILING_MBPS, 50);
    }

    static void setAutoCeilingMbps(Context c, int mbps) {
        prefs(c).edit().putInt(KEY_AUTO_CEILING_MBPS, mbps).apply();
    }

    static int nvencPreset(Context c) {
        return prefs(c).getInt(KEY_NVENC_PRESET, 1);
    }

    static void setNvencPreset(Context c, int preset) {
        prefs(c).edit().putInt(KEY_NVENC_PRESET, preset).apply();
    }

    /** The key a quality choice is kept under: the network, with the PC's own hotspot apart from the home Wi-Fi. */
    static String qualityNetKey(Context c) {
        return Hotspot.onPcHotspot(c) ? Hotspot.KEY : currentNetKey(c);
    }

    static String currentNetKey(Context c) {
        if (KynthosTv.isTv(c)) return "home";
        if (StreamProfile.atHome(c)) return "home";
        return isWifiOrEthernet(c) ? "away" : "mobile";
    }

    /**
     * Pure network-change key: combines netKey with the /24 IPv4 prefix on home networks
     * so switching between router Wi-Fi and PC hotspot is detected without SSID permissions.
     */
    static String formatNetChangeKey(String netKey, String homePrefix) {
        if (netKey == null || netKey.isEmpty()) return "away";
        if ("home".equals(netKey) && homePrefix != null && !homePrefix.isEmpty()) {
            return netKey + ":" + homePrefix;
        }
        return netKey;
    }

    /** Current full network-change key for this device. */
    static String currentNetChangeKey(Context c) {
        String netKey = currentNetKey(c);
        String prefix = "home".equals(netKey) ? StreamProfile.activeHomePrefix(c) : null;
        return formatNetChangeKey(netKey, prefix);
    }

    /** Pure check: picker opens on Play only when a previous launch key exists and differs from now. */
    static boolean hasNetworkChangedForLaunch(String lastKey, String nowKey) {
        return lastKey != null && !lastKey.isEmpty() && nowKey != null && !lastKey.equals(nowKey);
    }

    /** Human label for a net-change key in "Network changed (<last> -> <now>)". */
    static String netChangeLabel(String changeKey) {
        if (changeKey == null || changeKey.isEmpty()) return "Unknown";
        int colon = changeKey.indexOf(':');
        if (colon > 0) {
            String prefix = changeKey.substring(colon + 1);
            return "Home (" + prefix + "x)";
        }
        return StreamResolver.networkDisplayName(changeKey);
    }

    static String lastLaunchNetKey(Context c) {
        return prefs(c).getString(KEY_LAST_LAUNCH_NET, null);
    }

    static void setLastLaunchNetKey(Context c, String key) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (key == null) e.remove(KEY_LAST_LAUNCH_NET);
        else e.putString(KEY_LAST_LAUNCH_NET, key);
        e.apply();
    }

    static void saveLastProbe(Context c, int rttMs, int lossPercent, Preset tier) {
        prefs(c).edit()
                .putInt(KEY_LAST_PROBE_RTT, rttMs)
                .putInt(KEY_LAST_PROBE_LOSS, lossPercent)
                .putString(KEY_LAST_PROBE_TIER, tier != null ? tier.name() : Preset.OK.name())
                .apply();
    }

    static int lastProbeRttMs(Context c) {
        return prefs(c).getInt(KEY_LAST_PROBE_RTT, -1);
    }

    static int lastProbeLossPercent(Context c) {
        return prefs(c).getInt(KEY_LAST_PROBE_LOSS, -1);
    }

    static Preset lastProbeTier(Context c) {
        String raw = prefs(c).getString(KEY_LAST_PROBE_TIER, null);
        return raw == null ? null : StreamResolver.parsePreset(raw);
    }

    static void resetAuto(Context c) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String k : prefs(c).getAll().keySet()) {
            if (k.startsWith(KEY_LEARNED) || k.startsWith(KEY_LOCKED)) {
                e.remove(k);
            }
        }
        e.apply();
    }

    static void resetAll(Context c) {
        prefs(c).edit().clear().apply();
    }
}
