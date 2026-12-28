package app.kynthos.home;

import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.DisplayMetrics;

import app.kynthos.stream.preferences.PreferenceConfiguration;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Stream settings per device, decided by the stream plan (StreamPlan, docs/stream-plan.md): the
 * person's preset for the network (home Wi-Fi, other Wi-Fi, mobile data, or the TV) is the cap, and
 * Auto quality, a locked step and the link's downlink figure can only make the start leaner. The
 * step sets height, frame rate and bitrate together. A phone's width follows its own screen shape
 * (2340x1080 on the S24); the TV is 16:9 (1920x1080). the stream engine's resolution scale is off for these
 * streams, so the stream is exactly that size; a game's own Resolution boost on
 * the PC still applies. "At home" means on Wi-Fi or Ethernet with an address in the same /24 as one
 * of the PC's home-network addresses (the PC app's /status lan_ips, remembered here).
 */
public final class StreamProfile {
    private static final String PREFS = "kynthos_profile";
    private static final String KEY_LAN = "pc_lan_prefixes";

    /**
     * The tallest 120 fps stream (test 1440p at 120 on the PC hotspot). 120 fps follows the step's
     * height up to this; it was fixed at 1080 before. Provisional until measured.
     */
    static final int HIGH_FPS_MAX_HEIGHT = 1440;

    private StreamProfile() {}

    /** Whether the phone is on a PC's home network: yes, no, or not known yet (nothing saved for that PC). */
    enum Home { HOME, AWAY, UNKNOWN }

    private static String prefixKey(String pcId) {
        return KEY_LAN + "_" + pcId;
    }

    /**
     * Keeps the PC's home-network prefixes ("192.168.1.") from a status answer, for that PC only, and only when
     * the answer arrived over a path that proves the sender (see {@link KynthosApi.Status#trustedLanIps}) and is
     * from that PC (its pc_id matches the pairing's).
     */
    static void remember(Context c, KynthosConfig config, KynthosApi.Status s) {
        if (config == null || s == null || !KynthosRoute.idMatches(config.hostId, s.pc_id)) return;
        List<String> lanIps = s.trustedLanIps();
        List<Endpoint> eps = s.trustedEndpoints();
        if (eps != null) {
            lanIps = lanIps == null ? new ArrayList<String>() : new ArrayList<>(lanIps);
            for (Endpoint e : eps) {
                if (Endpoint.HOME.equals(e.role) || Endpoint.HOTSPOT.equals(e.role)) lanIps.add(e.ip);
            }
        }
        if (lanIps == null) return;
        Set<String> prefixes = new HashSet<>();
        for (String ip : lanIps) {
            int cut = ip.lastIndexOf('.');
            if (cut > 0) prefixes.add(ip.substring(0, cut + 1));
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putStringSet(prefixKey(KynthosPcs.localIdFor(config)), prefixes).apply();
    }

    /** Home / away / not known for the PC in use (the screens that show "at home" are about the PC in use). */
    static boolean atHome(Context c) {
        return homeState(c, KynthosPcs.inUseId(c)) == Home.HOME;
    }

    /**
     * Pure rule: on one of the PC's networks is home; with none of its networks known, a Wi-Fi gives UNKNOWN
     * (callers treat that as away: the lean defaults) and no Wi-Fi gives AWAY.
     */
    static Home decide(boolean networksKnown, boolean onKnownNetwork, boolean anyWifi) {
        if (onKnownNetwork) return Home.HOME;
        if (networksKnown) return Home.AWAY;
        return anyWifi ? Home.UNKNOWN : Home.AWAY;
    }

    /**
     * Home state for one PC. Every Wi-Fi or Ethernet network is checked, not only the active one: with a VPN on
     * the active network is the VPN, whose address is never the home /24. The PC's networks are its saved home
     * and hotspot endpoints plus the /24 prefixes its status answers named.
     */
    static Home homeState(Context c, String pcId) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (cm == null || pcId == null) return Home.AWAY;
        Set<String> pc = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(prefixKey(pcId), null);
        List<Endpoint> eps = EndpointStore.load(c, pcId);
        List<Endpoint> homeEps = new ArrayList<>();
        for (Endpoint e : eps) {
            if (Endpoint.HOME.equals(e.role) || Endpoint.HOTSPOT.equals(e.role)) homeEps.add(e);
        }
        boolean known = (pc != null && !pc.isEmpty()) || !homeEps.isEmpty();
        boolean anyWifi = false;
        boolean onKnown = false;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                continue;
            }
            anyWifi = true;
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp == null) continue;
            List<String> ips = new ArrayList<>();
            for (LinkAddress a : lp.getLinkAddresses()) {
                if (a.getAddress() instanceof Inet4Address) ips.add(a.getAddress().getHostAddress());
            }
            if (inSameNetwork(pc, ips) || onEndpointSubnet(homeEps, ips)) onKnown = true;
        }
        return decide(known, onKnown, anyWifi);
    }

    /** Returns the /24 IPv4 prefix ("192.168.1.") of the active or home Wi-Fi/Ethernet link, or "". */
    static String activeHomePrefix(Context c) {
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            if (cm == null) return "";
            String pcId = KynthosPcs.inUseId(c);
            Set<String> pc = pcId == null ? null : c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(prefixKey(pcId), null);
            List<Endpoint> eps = pcId == null ? java.util.Collections.emptyList() : EndpointStore.load(c, pcId);
            List<Endpoint> homeEps = new ArrayList<>();
            for (Endpoint e : eps) {
                if (Endpoint.HOME.equals(e.role) || Endpoint.HOTSPOT.equals(e.role)) homeEps.add(e);
            }
            String fallbackPrefix = "";
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                    continue;
                }
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                for (LinkAddress a : lp.getLinkAddresses()) {
                    if (!(a.getAddress() instanceof Inet4Address)) continue;
                    String ip = a.getAddress().getHostAddress();
                    int cut = ip == null ? -1 : ip.lastIndexOf('.');
                    if (cut <= 0) continue;
                    String prefix = ip.substring(0, cut + 1);
                    if (fallbackPrefix.isEmpty()) fallbackPrefix = prefix;
                    List<String> single = java.util.Collections.singletonList(ip);
                    if (inSameNetwork(pc, single) || onEndpointSubnet(homeEps, single)) {
                        return prefix;
                    }
                }
            }
            return fallbackPrefix;
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    static boolean onEndpointSubnet(List<Endpoint> eps, List<String> ips) {
        for (Endpoint e : eps) {
            for (String ip : ips) if (e.containsDevice(ip)) return true;
        }
        return false;
    }

    /** True when one of {@code ips} shares a /24 prefix ("192.168.1.") with the PC's addresses. */
    static boolean inSameNetwork(Set<String> pcPrefixes, List<String> ips) {
        if (pcPrefixes == null || pcPrefixes.isEmpty()) return false;
        for (String ip : ips) {
            int cut = ip == null ? -1 : ip.lastIndexOf('.');
            if (cut > 0 && pcPrefixes.contains(ip.substring(0, cut + 1))) return true;
        }
        return false;
    }

    /**
     * The most a stream may ask for here: the preset of this network (the 120 fps stream is capped at
     * the best rung of the phone ladder, as Sharp always was).
     */
    static StreamPlan.Step cap(Context c) {
        // 120 fps: 1080p at 1.5 x the Sharp bitrate is accepted as it is. A Smooth or Balanced home
        // preset with 120 on therefore gets 22.5 Mb/s (opt-in, behaviour unchanged by the plan).
        if (StreamFps.isActiveInStream(c)) return StreamPlan.ladder(false).get(0);
        // The same cap the stream itself starts from (StreamResolver: home steps, per game, per network).
        return StreamResolver.resolve(c, null).capStep;
    }

    /** The step a stream started now would use: the cap made leaner by Auto quality, the lock, the link. */
    static StreamPlan.Step startStep(Context c) {
        // What apply() really starts with, so "new picture from the next start" only shows after a real change.
        StreamResolver.Result r = StreamResolver.resolve(c, null);
        StreamPlan.Step cap = StreamFps.isActiveInStream(c) ? StreamPlan.ladder(false).get(0) : r.capStep;
        StreamPlan.Step start = r.step;
        logStart(c, cap, start);
        return start;
    }

    /** One line that says why a stream starts where it does (found 2026-11-28: an S24 started at 720p 60 on the home Wi-Fi). */
    private static void logStart(Context c, StreamPlan.Step cap, StreamPlan.Step start) {
        try {
            StreamPlan.Network net = StreamChoice.network(c);
            android.util.Log.i("StreamProfile", "start step: network=" + net.key
                    + " preset=" + StreamChoice.preset(c, net)
                    + " cap=" + cap.height + "p" + cap.fps + "@" + cap.kbps
                    + " start=" + start.height + "p" + start.fps + "@" + start.kbps
                    + " downlinkKbps=" + StreamChoice.downlinkKbps(c));
        } catch (RuntimeException ignored) {
            // A log line must never break a stream (or a unit test without the Android framework).
        }
    }

    /** The bitrate a step is sent at: 120 fps carries one and a half times as much. */
    private static int kbpsOf(Context c, StreamPlan.Step step) {
        boolean raised = StreamFps.isActiveInStream(c) && step.fps < StreamFps.HIGH_FPS;
        return raised ? StreamFps.scaleKbps(step.kbps) : step.kbps;
    }

    /**
     * The key learned steps are kept under: the network key ("home", "other",
     * "mobile", "tv"), with the 120 fps stream apart ("home-120") so a step learned at 60 fps never
     * throttles 120.
     */
    static String qualityKey(Context c) {
        if (Hotspot.onPcHotspot(c)) return Hotspot.KEY; // what the router Wi-Fi taught does not count here
        String key = StreamChoice.network(c).key;
        return StreamPlan.Network.HOME.key.equals(key) && StreamFps.isActiveInStream(c) ? key + "-120" : key;
    }

    /**
     * Sets resolution, frame rate and bitrate for a stream started from
     * Kynthos. Sizes are landscape; Game turns them for portrait streams.
     */
    public static void apply(Context c, PreferenceConfiguration p) {
        apply(c, p, null);
    }

    /** As above; a game's own quality choice (hold OK on the home screen) starts that game's bitrate. */
    public static void apply(Context c, PreferenceConfiguration p, String appUuid) {
        applyAndReturnPreset(c, p, appUuid);
    }

    /** Applies the stream profile to {@code p} and returns the resolved preset (or null if unpaired). */
    public static StreamPlan.Preset applyAndReturnPreset(Context c, PreferenceConfiguration p, String appUuid) {
        if (KynthosConfig.load(c) == null) { // not paired: the stream engine's own settings
            StreamFps.markStream(false);
            LiveBitrate.clearPlan();
            return null;
        }
        // 120 fps is opt-in (More screen) and only on a 120 Hz phone at home; up to 1440 tall.
        StreamFps.markStream(StreamFps.isActive(c));
        boolean high = StreamFps.isActiveInStream(c);

        LiveBitrate.forgetOldTrouble(c, qualityKey(c));
        StreamResolver.Result res = StreamResolver.resolve(c, appUuid);
        StreamPlan.Step capStep = res.capStep;
        StreamPlan.Step step = res.step;

        if (res.batterySaverActive || res.preset == StreamPlan.Preset.VERY_POOR) {
            high = false;
        }

        // The 120 fps stream is in the phone's own shape, at most HIGH_FPS_MAX_HEIGHT tall.
        int height = high ? Math.min(step.height, HIGH_FPS_MAX_HEIGHT) : step.height;
        StreamPlan.Shape shape = high ? StreamPlan.Shape.NATIVE : step.shape;
        int width = shape == StreamPlan.Shape.STANDARD ? StreamPlan.wideWidth(height) : phoneWidth(c, height);
        int fps = high ? StreamFps.HIGH_FPS : step.fps;
        int kbps = res.batterySaverActive ? step.kbps : startKbps(c, step, appUuid);

        // The plan's rate stays the ceiling; away from home the stream may start lower and climb.
        set(p, width, height, fps, LiveBitrate.planStart(c, kbps, res.batterySaverActive ? kbps : startKbps(c, capStep, appUuid)));
        p.resolutionScaleFactor = 100;
        if (StreamOverrides.forceStereo(res.preset)) {
            p.audioConfiguration = app.kynthos.stream.nvstream.jni.MoonBridge.AUDIO_CONFIGURATION_STEREO;
        }
        p.videoFormat = StreamOverrides.videoFormatOption(res.preset, p.videoFormat);

        try {
            android.util.Log.i("StreamProfile", "startStep height=" + height
                    + " fps=" + (int) fps + " kbps=" + kbps
                    + " (battery_saver=" + (res.batterySaverActive ? "active" : "inactive") + ")");
            Intent intent = new Intent("app.kynthos.home.STREAM_PLAN_RESOLVED");
            intent.putExtra("height", height);
            intent.putExtra("width", width);
            intent.putExtra("fps", fps);
            intent.putExtra("kbps", kbps);
            intent.putExtra("battery_saver", res.batterySaverActive);
            intent.putExtra("preset", res.preset.name());
            intent.putExtra("source", res.source);
            c.sendBroadcast(intent);
        } catch (Throwable ignored) {
        }

        // What was really asked for (a game's ceiling and 120 fps change it) is what the pill and the
        // ladder show as running. Game.java overwrites width, height and fps once more when the stream is
        // shown on an external display, and reports that size back through
        // StreamQuality.rememberActualSize, so those two screens name the real size too.
        int normalFps = high ? StreamFps.HIGH_FPS : res.normalStep.fps;
        StreamQuality.remember(step, capStep, new StreamPlan.Step(height, fps, kbps, shape),
                res.batterySaverActive, normalFps);
        return res.preset;
    }

    /**
     * The plan's bitrate; a game's own quality (hold OK on the home screen) is only a ceiling inside
     * that.
     */
    private static int startKbps(Context c, StreamPlan.Step step, String appUuid) {
        return GameQuality.start(kbpsOf(c, step), GameQuality.get(c, GameQuality.keyForGame(appUuid)));
    }

    /**
     * The landscape width that matches the phone's whole screen (not the app
     * window, which leaves out the system bars) at this height, even.
     */
    static int phoneWidth(Context c, int height) {
        DisplayMetrics m = realMetrics(c);
        return StreamScreen.nativeWidth(height, m.widthPixels, m.heightPixels);
    }

    /** The whole screen's size as it is set now, so a display-size override counts. */
    private static DisplayMetrics realMetrics(Context c) {
        DisplayMetrics m = new DisplayMetrics();
        android.view.WindowManager wm = c.getSystemService(android.view.WindowManager.class);
        if (wm != null) {
            wm.getDefaultDisplay().getRealMetrics(m);
        } else {
            m = c.getResources().getDisplayMetrics();
        }
        return m;
    }

    /**
     * The panel's own short edge, whatever size the screen is set to now: Samsung phones run a 1440p panel at 1080p
     * by default, and 1440p that was asked for must not quietly become 1080p. 0 on the TV.
     */
    static int panelShortEdge(Context c) {
        if (KynthosTv.isTv(c)) return 0;
        int best = shortEdge(c);
        android.view.WindowManager wm = c.getSystemService(android.view.WindowManager.class);
        if (wm == null) return best;
        for (android.view.Display.Mode m : wm.getDefaultDisplay().getSupportedModes()) {
            best = Math.max(best, Math.min(m.getPhysicalWidth(), m.getPhysicalHeight()));
        }
        return best;
    }

    /** The screen's short edge in pixels, or 0 on the TV (16:9, never limited). */
    static int shortEdge(Context c) {
        if (KynthosTv.isTv(c)) return 0;
        DisplayMetrics m = realMetrics(c);
        return Math.max(1, Math.min(m.widthPixels, m.heightPixels));
    }

    /**
     * The ladder for this device: the phone's without the heights taller than its screen, or the TV's.
     */
    static List<StreamPlan.Step> ladder(Context c) {
        boolean tv = KynthosTv.isTv(c);
        List<StreamPlan.Step> base = StreamScreen.clampLadder(StreamPlan.ladder(tv), shortEdge(c));
        // At home a phone also gets the higher steps that fit its screen (1440p on the S24).
        return !tv && atHome(c) ? StreamPlan.withHomeSteps(base, shortEdge(c), Hotspot.offers120(c)) : base;
    }

    private static void set(PreferenceConfiguration p, int w, int h, float fps, int kbps) {
        p.width = w;
        p.height = h;
        if (fps > 0) p.fps = fps;
        // Also on metered networks (mobile data), where the stream engine would otherwise use its own lower rate.
        p.bitrate = kbps;
        p.meteredBitrate = kbps;
    }
}
