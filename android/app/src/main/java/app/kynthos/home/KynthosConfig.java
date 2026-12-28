package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Where Kynthos's remote API lives and the token this phone was paired with.
 * {@code hostId}, {@code name} and {@code altHost} come from the family-edition pairing
 * (empty for an install paired the old way, which keeps working unchanged).
 */
public final class KynthosConfig {
    static final String LEGACY_PREFS = "kynthos_remote";
    static final String KEY_HOST = "host";
    static final String KEY_PORT = "port";
    static final String KEY_TOKEN = "token";
    static final String KEY_HOST_ID = "host_id";
    static final String KEY_NAME = "pc_name";
    static final String KEY_ALT = "alt_host";
    static final String KEY_FP = "pin_fp";
    static final String KEY_LAN_FP = "lan_fp";
    /** Hub settings saved by earlier versions: ignored, and cleared by {@link #clearLegacyHub}. */
    static final String[] LEGACY_HUB_KEYS = {"hub_host", "hub_alt_host", "hub_port", "hub_fp", "hub_relay_url"};
    static final String KEY_SETUP_DONE = "setup_done";
    /** Set when first run was continued without connecting the PC's screen sharing. */
    static final String KEY_HOST_PAIR_MISSING = "host_pair_missing";

    /** The tunnel network's socket factory, kept so calls over it reuse connections. */
    private static final SocketCache TUNNEL_SOCKETS = new SocketCache();

    public final String host;
    public final int port;
    public final String token;
    public final String hostId;
    public final String name;
    public final String altHost;
    /** SHA-256 of the PC's home-network certificate (64 hex digits); empty when none was given. */
    public final String fp;
    /** False between saving the pairing and finishing the screen-sharing step of first run. */
    public final boolean setupDone;
    /**
     * SHA-256 of the certificate the PC's home address serves, learned from /status over the tunnel
     * (see {@link LanRoute#learn}); empty until then. Never set from a pairing link.
     */
    public final String lanFp;
    public KynthosConfig(String host, int port, String token) {
        this(host, port, token, "", "", "");
    }

    public KynthosConfig(String host, int port, String token, String hostId, String name, String altHost) {
        this(host, port, token, hostId, name, altHost, "", true);
    }

    public KynthosConfig(String host, int port, String token, String hostId, String name, String altHost,
                     String fp, boolean setupDone) {
        this(host, port, token, hostId, name, altHost, fp, setupDone, "");
    }

    public KynthosConfig(String host, int port, String token, String hostId, String name, String altHost,
                     String fp, boolean setupDone, String lanFp) {
        this.lanFp = KynthosPin.normalize(lanFp);
        this.host = host;
        this.port = port;
        this.token = token;
        this.hostId = hostId == null ? "" : hostId;
        this.name = name == null ? "" : name;
        this.altHost = altHost == null ? "" : altHost;
        this.fp = KynthosPin.normalize(fp);
        this.setupDone = setupDone;
    }

    /** True when the connection to {@link #host} is HTTPS pinned to {@link #fp} (home network). */
    public boolean usesTls() {
        return KynthosAddress.useTls(host, fp);
    }

    /** {@code http(s)://host:port}, HTTPS only on the home network with a pinned certificate. */
    public String origin() {
        return (usesTls() ? "https://" : "http://") + host + ":" + port;
    }

    public String baseUrl() {
        return origin() + "/api/v1";
    }

    /** The same PC with the first-run screen-sharing step marked as finished. */
    public KynthosConfig withSetupDone() {
        return new KynthosConfig(host, port, token, hostId, name, altHost, fp, true, lanFp);
    }

    /**
     * Lets the address rules ask the device whether a VPN is up (plain HTTP on the away network needs
     * one). Called from the Application and again from {@link #load}; safe to repeat.
     */
    public static void installNetworkCheck(Context context) {
        final Context app = context.getApplicationContext() == null ? context : context.getApplicationContext();
        // Every security decision asks for the tunnel's own network, not for "any VPN".
        KynthosAddress.setVpnProbe(() -> Tailscale.tunnelUp(app));
        KynthosApi.setLanFpSink((config, fp) -> saveLanFp(app, config, fp));
        KynthosRoute.setHost(new RouteHost(app));
        KynthosApi.setTunnelSocketFactory(() -> {
            android.net.Network n = Tailscale.tunnelNetwork(app);
            if (n == null) {
                TUNNEL_SOCKETS.clear();
                return null;
            }
            return TUNNEL_SOCKETS.forNetwork(n.getNetworkHandle(), n::getSocketFactory);
        });
    }

    /** True when the stored pairing is the one described by {@code hostId} and {@code token}. */
    static boolean samePairing(String storedHostId, String storedToken, String hostId, String token) {
        if (storedToken == null || token == null || !storedToken.equals(token)) return false;
        return (storedHostId == null ? "" : storedHostId).equals(hostId == null ? "" : hostId);
    }

    private static SharedPreferences inUsePrefs(Context context) {
        String name = KynthosPcs.inUseRemotePrefsName(context);
        return name == null ? null : context.getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    /**
     * Keeps a learned home certificate, but only for the pairing it was learned for: not after a forget,
     * and not from a client of a pairing that has since been replaced (it would pin the old PC's key).
     */
    static void saveLanFp(Context context, KynthosConfig learnedFor, String lanFp) {
        String name = KynthosPcs.remotePrefsNameFor(context, learnedFor);
        if (name == null) return;
        SharedPreferences p = context.getSharedPreferences(name, Context.MODE_PRIVATE);
        if (!samePairing(p.getString(KEY_HOST_ID, ""), p.getString(KEY_TOKEN, null),
                learnedFor.hostId, learnedFor.token)) {
            return;
        }
        p.edit().putString(KEY_LAN_FP, KynthosPin.normalize(lanFp)).apply();
    }

    /** The paired PC's main address, or null; a plain read with none of {@link #load}'s side effects. */
    static String savedHost(Context context) {
        SharedPreferences p = inUsePrefs(context);
        return p == null ? null : p.getString(KEY_HOST, null);
    }

    /** The paired PC's alternative address ("" when none); a plain read like {@link #savedHost}. */
    static String savedAltHost(Context context) {
        SharedPreferences p = inUsePrefs(context);
        return p == null ? "" : p.getString(KEY_ALT, "");
    }

    /** The saved pairing for one PC id, or null when absent. */
    static KynthosConfig loadForPc(Context context, String pcId) {
        if (pcId == null || pcId.isEmpty()) return null;
        installNetworkCheck(context);
        KynthosApi.setAppVersion(KynthosUpdate.installedVersionName(context));
        SharedPreferences p = context.getSharedPreferences(KynthosPcs.remotePrefsName(pcId), Context.MODE_PRIVATE);
        return readFrom(p);
    }

    static String savedHostFor(Context context, String pcId) {
        if (pcId == null || pcId.isEmpty()) return null;
        return context.getSharedPreferences(KynthosPcs.remotePrefsName(pcId), Context.MODE_PRIVATE).getString(KEY_HOST, null);
    }

    static String savedAltHostFor(Context context, String pcId) {
        if (pcId == null || pcId.isEmpty()) return "";
        return context.getSharedPreferences(KynthosPcs.remotePrefsName(pcId), Context.MODE_PRIVATE).getString(KEY_ALT, "");
    }

    static void setHostPairMissingFor(Context context, String pcId, boolean missing) {
        if (pcId == null || pcId.isEmpty()) return;
        context.getSharedPreferences(KynthosPcs.remotePrefsName(pcId), Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_HOST_PAIR_MISSING, missing).apply();
    }

    /** The saved pairing, or null when this phone is not paired with Kynthos. */
    public static KynthosConfig load(Context context) {
        installNetworkCheck(context);
        KynthosApi.setAppVersion(KynthosUpdate.installedVersionName(context));
        SharedPreferences p = inUsePrefs(context);
        return p == null ? null : readFrom(p);
    }

    static KynthosConfig readFrom(SharedPreferences p) {
        clearLegacyHub(p);
        String host = p.getString(KEY_HOST, null);
        String token = p.getString(KEY_TOKEN, null);
        if (host == null || token == null) {
            return null;
        }
        return new KynthosConfig(host, p.getInt(KEY_PORT, PairLink.DEFAULT_PORT), token,
                p.getString(KEY_HOST_ID, ""), p.getString(KEY_NAME, ""), p.getString(KEY_ALT, ""),
                p.getString(KEY_FP, ""), p.getBoolean(KEY_SETUP_DONE, true), p.getString(KEY_LAN_FP, ""));
    }

    /**
     * Saves the pairing. The learned home certificate ({@code lan_fp}) is written only by
     * {@link #saveLanFp}, so a config loaded before a learn cannot revert it; it is dropped here only
     * when this save replaces the stored pairing with a different one.
     */
    public void save(Context context) {
        KynthosApi.setAppVersion(KynthosUpdate.installedVersionName(context));
        String inUseId = KynthosPcs.inUseId(context);
        if (inUseId == null) {
            KynthosPcs.add(context, this);
            return;
        }
        SharedPreferences p = context.getSharedPreferences(KynthosPcs.remotePrefsName(inUseId), Context.MODE_PRIVATE);
        String storedHostId = p.getString(KEY_HOST_ID, "");
        if (!hostId.isEmpty() && !hostId.equalsIgnoreCase(storedHostId) && !KynthosPcs.localIdFor(this).equals(inUseId)) {
            KynthosPcs.add(context, this);
            return;
        }
        writeTo(p, false);
    }

    void writeTo(SharedPreferences p, boolean replaceAll) {
        boolean samePairing = !replaceAll && samePairing(p.getString(KEY_HOST_ID, ""), p.getString(KEY_TOKEN, null), hostId, token);
        SharedPreferences.Editor e = p.edit();
        if (replaceAll) {
            e.clear();
        }
        if (!samePairing) {
            if (replaceAll && !lanFp.isEmpty()) {
                e.putString(KEY_LAN_FP, lanFp);
            } else {
                e.remove(KEY_LAN_FP);
            }
            KynthosRoute.reset(KynthosPcs.localIdFor(this)); // a pause set for the old pairing must not hold back the new one
        }
        e.putString(KEY_HOST, host)
                .putInt(KEY_PORT, port)
                .putString(KEY_TOKEN, token)
                .putString(KEY_HOST_ID, hostId)
                .putString(KEY_NAME, name)
                .putString(KEY_ALT, altHost)
                .putString(KEY_FP, fp)
                .putBoolean(KEY_SETUP_DONE, setupDone)
                .apply();
    }

    /**
     * True when "Continue anyway" skipped the screen-sharing step of first run, so the Streaming page
     * can offer it again. {@code setupDone} still ends the first-run flow either way.
     */
    public static boolean hostPairMissing(Context context) {
        SharedPreferences p = inUsePrefs(context);
        return p != null && p.getBoolean(KEY_HOST_PAIR_MISSING, false);
    }

    public static void setHostPairMissing(Context context, boolean missing) {
        SharedPreferences p = inUsePrefs(context);
        if (p != null) {
            p.edit().putBoolean(KEY_HOST_PAIR_MISSING, missing).apply();
        }
    }

    public static void forget(Context context) {
        String inUseId = KynthosPcs.inUseId(context);
        if (inUseId != null) {
            KynthosPcs.forget(context, inUseId);
        }
    }

    /**
     * Migration: the Kynthos hub is gone, so any hub address an earlier version saved is dropped. The pairing with
     * the PC itself is untouched. Returns true when something was removed.
     */
    static boolean clearLegacyHub(SharedPreferences p) {
        SharedPreferences.Editor e = p.edit();
        boolean found = false;
        for (String key : LEGACY_HUB_KEYS) {
            if (p.contains(key)) {
                e.remove(key);
                found = true;
            }
        }
        if (found) e.apply();
        return found;
    }
}
