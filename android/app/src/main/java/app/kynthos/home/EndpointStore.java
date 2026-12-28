package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.List;

/**
 * What one PC told the phone about how to reach it (docs/connection-core-spec.md section 5), kept in
 * {@code kynthos_ep_<id>} per PC: its endpoints, kind, one entry per network adapter (MAC and role) and the
 * last address that worked on each phone network. Nothing here is shared between PCs.
 */
final class EndpointStore {
    private static final String PREFIX = "kynthos_ep_";
    private static final String KEY_ENDPOINTS = "endpoints";
    private static final String KEY_KIND = "kind";
    private static final String KEY_ADAPTERS = "adapters";
    private static final String KEY_MIGRATED = "migrated";
    private static final String KEY_GOOD = "good_";
    private static final String KEY_HOST_UUID = "host_uuid";
    private static final Gson GSON = new Gson();

    private EndpointStore() {}

    /** One network adapter of the PC, as listed by {@code /pc/info}. */
    static final class Adapter {
        String mac;
        String role;
        String broadcast;
        boolean wake_armed;

        boolean isHome() {
            return Endpoint.HOME.equals(role);
        }
    }

    static String prefsName(String pcId) {
        return PREFIX + pcId;
    }

    private static SharedPreferences prefs(Context c, String pcId) {
        return c.getSharedPreferences(prefsName(pcId), Context.MODE_PRIVATE);
    }

    /** Forgets everything saved for the PC (a forget or a fresh pairing). */
    static void clear(Context c, String pcId) {
        if (pcId == null || pcId.isEmpty()) return;
        prefs(c, pcId).edit().clear().apply();
    }

    // ---- Endpoints ----

    /** The PC's saved endpoints; seeded once from the older saved addresses (see {@link #migrate}). */
    static List<Endpoint> load(Context c, String pcId) {
        if (pcId == null || pcId.isEmpty()) return new ArrayList<>();
        SharedPreferences p = prefs(c, pcId);
        if (!p.getBoolean(KEY_MIGRATED, false)) migrate(c, pcId);
        return Endpoint.fromJson(p.getString(KEY_ENDPOINTS, ""));
    }

    static void save(Context c, String pcId, List<Endpoint> list) {
        if (pcId == null || pcId.isEmpty()) return;
        prefs(c, pcId).edit().putBoolean(KEY_MIGRATED, true)
                .putString(KEY_ENDPOINTS, Endpoint.toJson(list)).apply();
    }

    static String kind(Context c, String pcId) {
        return pcId == null || pcId.isEmpty() ? "" : prefs(c, pcId).getString(KEY_KIND, "");
    }

    /** The streaming host uuid this PC reported (links it to its the stream engine computer), or "". */
    static String hostUuid(Context c, String pcId) {
        return pcId == null || pcId.isEmpty() ? "" : prefs(c, pcId).getString(KEY_HOST_UUID, "");
    }

    /** Saves the host uuid the PC itself reported. Returns false for a blank uuid or PC id. */
    static boolean setHostUuid(Context c, String pcId, String uuid) {
        if (pcId == null || pcId.isEmpty() || uuid == null || uuid.trim().isEmpty()) return false;
        prefs(c, pcId).edit().putString(KEY_HOST_UUID, uuid.trim()).apply();
        return true;
    }

    /**
     * Seeds the endpoint list once from what older versions saved: the paired host, the alternative
     * host, the home addresses learned from /status and the tunnel address. Runs only while the list
     * has never been written, so it never overwrites what a PC said.
     */
    static void migrate(Context c, String pcId) {
        SharedPreferences ep = prefs(c, pcId);
        SharedPreferences remote = c.getSharedPreferences(KynthosPcs.remotePrefsName(pcId), Context.MODE_PRIVATE);
        SharedPreferences wake = c.getSharedPreferences(KynthosPcs.wakePrefsName(pcId), Context.MODE_PRIVATE);
        int port = remote.getInt(KynthosConfig.KEY_PORT, PairLink.DEFAULT_PORT);
        List<String> hosts = new ArrayList<>();
        hosts.add(remote.getString(KynthosConfig.KEY_HOST, ""));
        hosts.add(remote.getString(KynthosConfig.KEY_ALT, ""));
        for (String lan : splitList(wake.getString("lan_ips", ""))) hosts.add(lan);
        hosts.add(wake.getString("tunnel_ip", ""));
        List<Endpoint> out = new ArrayList<>();
        for (String h : hosts) {
            if (h == null || h.isEmpty()) continue;
            Endpoint e = Endpoint.of(h, port, null, 0, null);
            if (e != null && !Endpoint.containsAddress(out, e)) out.add(e);
        }
        ep.edit().putBoolean(KEY_MIGRATED, true).putString(KEY_ENDPOINTS, Endpoint.toJson(out)).apply();
    }

    private static List<String> splitList(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        for (String p : s.split(",")) if (!p.trim().isEmpty()) out.add(p.trim());
        return out;
    }

    /**
     * Keeps what the PC said about itself. Ignored completely when the answer names another PC than
     * {@code pcId} expects ({@code expectedHostId} is the id the pairing was made with, "" when unknown).
     * A new list replaces the old one, except that a saved tailscale address stays when the answer has
     * none (the PC's Tailscale may be down for a moment). Returns false when the answer was ignored.
     */
    static boolean remember(Context c, String pcId, String expectedHostId, String answeredPcId,
                            List<Endpoint> eps, String kind, List<Adapter> adapters) {
        if (pcId == null || pcId.isEmpty()) return false;
        if (!KynthosRoute.idMatches(expectedHostId, answeredPcId)) return false;
        List<Endpoint> old = load(c, pcId);
        SharedPreferences.Editor e = prefs(c, pcId).edit();
        if (eps != null && !eps.isEmpty()) {
            e.putString(KEY_ENDPOINTS, Endpoint.toJson(mergeKeepingTailscale(old, eps)));
        }
        if (kind != null && !kind.isEmpty()) e.putString(KEY_KIND, kind);
        if (adapters != null && !adapters.isEmpty()) e.putString(KEY_ADAPTERS, GSON.toJson(adapters));
        e.putBoolean(KEY_MIGRATED, true).apply();
        return true;
    }

    static List<Endpoint> mergeKeepingTailscale(List<Endpoint> old, List<Endpoint> fresh) {
        List<Endpoint> out = new ArrayList<>(fresh);
        boolean hasTailscale = false;
        for (Endpoint e : fresh) if (e.isTailscale()) hasTailscale = true;
        if (!hasTailscale) {
            for (Endpoint e : old) if (e.isTailscale() && !Endpoint.containsAddress(out, e)) out.add(e);
        }
        return out;
    }

    /** Adds one address the app just found for this PC (discovery), without touching the others. */
    static void addDiscovered(Context c, String pcId, Endpoint found) {
        if (found == null) return;
        List<Endpoint> list = load(c, pcId);
        if (Endpoint.containsAddress(list, found)) return;
        list.add(found);
        save(c, pcId, list);
    }

    // ---- Adapters ----

    static List<Adapter> adapters(Context c, String pcId) {
        if (pcId == null || pcId.isEmpty()) return new ArrayList<>();
        try {
            // An array type, not TypeToken<List<Adapter>>: R8 strips generic signatures, which turned
            // this into a list of maps and crashed KynthosWake.homeMacs (Note20, 2026-12-11).
            Adapter[] arr = GSON.fromJson(prefs(c, pcId).getString(KEY_ADAPTERS, ""), Adapter[].class);
            return arr == null ? new ArrayList<>() : new ArrayList<>(java.util.Arrays.asList(arr));
        } catch (RuntimeException e) {
            return new ArrayList<>();
        }
    }

    // ---- Last good address per phone network ----

    static String lastGood(Context c, String pcId, String networkKey) {
        if (pcId == null || pcId.isEmpty() || networkKey == null) return "";
        return prefs(c, pcId).getString(KEY_GOOD + networkKey, "");
    }

    static void setLastGood(Context c, String pcId, String networkKey, String endpointKey) {
        if (pcId == null || pcId.isEmpty() || networkKey == null || endpointKey == null) return;
        prefs(c, pcId).edit().putString(KEY_GOOD + networkKey, endpointKey).apply();
    }
}
