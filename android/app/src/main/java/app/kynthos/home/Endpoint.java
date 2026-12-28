package app.kynthos.home;

import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One address a PC can be reached at (docs/connection-core-spec.md section 2): ip, port, role
 * (home, hotspot, tailscale, link), subnet prefix length and whether it speaks pinned TLS.
 * Plain Java so it can be unit tested. Anything that comes from a PC or a link is validated here, so an
 * answer can never point the phone at a public address.
 */
final class Endpoint {
    static final String HOME = "home";
    static final String HOTSPOT = "hotspot";
    static final String TAILSCALE = "tailscale";
    static final String LINK = "link";

    /** The Windows Mobile Hotspot (ICS) subnet, used to name a role when a PC says nothing. */
    private static final String HOTSPOT_PREFIX = "192.168.137.";
    private static final int DEFAULT_PREFIX = 24;
    private static final Gson GSON = new Gson();

    final String ip;
    final int port;
    final String role;
    /** Subnet length; 0 for a name (no subnet). */
    final int prefix;
    final boolean tls;

    private Endpoint(String ip, int port, String role, int prefix, boolean tls) {
        this.ip = ip;
        this.port = port;
        this.role = role;
        this.prefix = prefix;
        this.tls = tls;
    }

    /** Wire shape of one endpoint in {@code endpoints} (Gson target). */
    static final class Raw {
        String ip;
        int port;
        String role;
        int prefix;
        Boolean tls;
    }

    boolean isTailscale() {
        return TAILSCALE.equals(role);
    }

    /** "ip:port", the identity of an address (used for "same address" and the last good address). */
    String key() {
        return ip + ":" + port;
    }

    boolean sameAddress(Endpoint other) {
        return other != null && ip.equalsIgnoreCase(other.ip) && port == other.port;
    }

    /** True when {@code deviceIp} (the phone's own address) lies in this endpoint's subnet. */
    boolean containsDevice(String deviceIp) {
        if (prefix < 1 || KynthosAddress.ipv4(ip) == null) return false;
        return KynthosWake.sameSubnet(ip, prefix, deviceIp);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof Endpoint)) return false;
        Endpoint e = (Endpoint) o;
        return sameAddress(e) && role.equals(e.role) && prefix == e.prefix && tls == e.tls;
    }

    @Override
    public int hashCode() {
        return key().toLowerCase(Locale.US).hashCode();
    }

    @Override
    public String toString() {
        return role + "@" + key() + (tls ? " tls" : "");
    }

    // ---- Building and validating ----

    /**
     * A checked endpoint, or null when it is not usable. {@code role} and {@code tls} may be null/empty
     * (derived from the address); an away-range address is always tailscale and never TLS, and a
     * private address can never be tailscale.
     */
    static Endpoint of(String ip, int port, String role, int prefix, Boolean tls) {
        if (ip == null) return null;
        String host = ip.trim();
        if (host.isEmpty()) return null;
        int p = port <= 0 ? PairLink.DEFAULT_PORT : port;
        if (p > 65535) return null;
        boolean literal = KynthosAddress.ipv4(host) != null;
        String r = role == null ? "" : role.trim().toLowerCase(Locale.US);
        if (literal) {
            if (KynthosAddress.isLoopback(host) || !KynthosAddress.isLocalOrAway(host)) return null;
            if (KynthosAddress.isAwayNetwork(host)) {
                r = TAILSCALE;
            } else if (r.isEmpty() || TAILSCALE.equals(r) || !knownRole(r)) {
                r = roleFor(host);
            }
        } else {
            if (!KynthosAddress.isAcceptableTarget(host)) return null;
            if (r.isEmpty() || !knownRole(r)) r = roleFor(host);
        }
        boolean secure = !TAILSCALE.equals(r) && (tls == null || tls.booleanValue());
        int pre;
        if (!literal) {
            pre = 0;
        } else if (TAILSCALE.equals(r)) {
            pre = 32;
        } else {
            pre = prefix >= 1 && prefix <= 32 ? prefix : DEFAULT_PREFIX;
        }
        return new Endpoint(host, p, r, pre, secure);
    }

    private static boolean knownRole(String r) {
        return HOME.equals(r) || HOTSPOT.equals(r) || TAILSCALE.equals(r) || LINK.equals(r);
    }

    /** The role a bare address most likely has (migration of old saved addresses, links without roles). */
    static String roleFor(String host) {
        if (host == null) return HOME;
        if (KynthosAddress.isAwayNetwork(host) || host.toLowerCase(Locale.US).endsWith(".ts.net")) return TAILSCALE;
        if (host.startsWith(HOTSPOT_PREFIX)) return HOTSPOT;
        return HOME;
    }

    static List<Endpoint> fromRaw(List<Raw> raw) {
        List<Endpoint> out = new ArrayList<>();
        if (raw == null) return out;
        for (Raw r : raw) {
            if (r == null) continue;
            Endpoint e = of(r.ip, r.port, r.role, r.prefix, r.tls);
            if (e != null && !containsAddress(out, e)) out.add(e);
        }
        return out;
    }

    static boolean containsAddress(List<Endpoint> list, Endpoint e) {
        for (Endpoint x : list) if (x.sameAddress(e)) return true;
        return false;
    }

    /**
     * The compact list in a pairing link's {@code eps=}: {@code ip:port:role} entries separated by commas
     * (semicolons, bars and spaces are accepted too). An entry may also carry {@code /prefix} after the ip.
     */
    static List<Endpoint> parseCompact(String eps) {
        List<Endpoint> out = new ArrayList<>();
        if (eps == null) return out;
        for (String item : eps.split("[,;|\\s]+")) {
            if (item.isEmpty()) continue;
            String[] f = item.split(":", -1);
            if (f.length < 1 || f.length > 3) continue;
            String ip = f[0];
            int prefix = 0;
            int slash = ip.indexOf('/');
            if (slash > 0) {
                try {
                    prefix = Integer.parseInt(ip.substring(slash + 1));
                } catch (NumberFormatException e) {
                    continue;
                }
                ip = ip.substring(0, slash);
            }
            int port = 0;
            if (f.length >= 2 && !f[1].isEmpty()) {
                try {
                    port = Integer.parseInt(f[1]);
                } catch (NumberFormatException e) {
                    continue;
                }
            }
            String role = f.length == 3 ? f[2] : "";
            Endpoint e = of(ip, port, role, prefix, null);
            if (e != null && !containsAddress(out, e)) out.add(e);
        }
        return out;
    }

    // ---- Saving ----

    static String toJson(List<Endpoint> list) {
        List<Raw> raw = new ArrayList<>();
        for (Endpoint e : list) {
            Raw r = new Raw();
            r.ip = e.ip;
            r.port = e.port;
            r.role = e.role;
            r.prefix = e.prefix;
            r.tls = e.tls;
            raw.add(r);
        }
        return GSON.toJson(raw);
    }

    static List<Endpoint> fromJson(String json) {
        if (json == null || json.isEmpty()) return new ArrayList<>();
        try {
            // An array type, not TypeToken<List<Raw>>: R8 strips generic signatures in the APK.
            Raw[] arr = GSON.fromJson(json, Raw[].class);
            return fromRaw(arr == null ? null : java.util.Arrays.asList(arr));
        } catch (RuntimeException e) {
            return new ArrayList<>(); // damaged value: start empty rather than crash
        }
    }
}
