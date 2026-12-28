package app.kynthos.home;

/**
 * Which kind of address a PC is reached at, and what is allowed on it. Plain Java (no Android types)
 * so it can be unit tested.
 * <ul>
 *   <li>Home network (192.168.x.x, 10.x.x.x, 172.16-31.x.x, link-local): talk HTTPS and accept only the
 *       certificate whose fingerprint was pinned at pairing.</li>
 *   <li>Away-from-home network (100.64.0.0/10, the private network the PC shares with its devices):
 *       plain HTTP only while a VPN is up on the device. The phone's own loopback and the emulator's
 *       host address: plain HTTP.</li>
 * </ul>
 */
final class KynthosAddress {
    private KynthosAddress() {}

    /** The address the Android emulator uses for the PC it runs on. */
    private static final String EMULATOR_HOST = "10.0.2.2";

    /** The four numbers of an IPv4 literal, or null when {@code host} is anything else. */
    static int[] ipv4(String host) {
        if (host == null) return null;
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            for (int k = 0; k < p.length(); k++) {
                if (p.charAt(k) < '0' || p.charAt(k) > '9') return null;
            }
            int v = Integer.parseInt(p);
            if (v > 255) return null;
            out[i] = v;
        }
        return out;
    }

    /** 100.64.0.0/10: the away-from-home network. */
    static boolean isAwayNetwork(String host) {
        int[] ip = ipv4(host);
        return ip != null && ip[0] == 100 && ip[1] >= 64 && ip[1] <= 127;
    }

    static boolean isLoopback(String host) {
        int[] ip = ipv4(host);
        return (ip != null && ip[0] == 127) || "localhost".equalsIgnoreCase(host);
    }

    /** 10/8, 172.16/12, 192.168/16 and 169.254/16: a home network. */
    static boolean isHomeNetwork(String host) {
        int[] ip = ipv4(host);
        if (ip == null) return false;
        return ip[0] == 10
                || (ip[0] == 172 && ip[1] >= 16 && ip[1] <= 31)
                || (ip[0] == 192 && ip[1] == 168)
                || (ip[0] == 169 && ip[1] == 254);
    }

    /** True for an address a discovery result or a link may point at (home network or away network). */
    static boolean isLocalOrAway(String host) {
        return isHomeNetwork(host) || isAwayNetwork(host);
    }

    /** A home-network or away-from-home address, or the name of such a PC (".local", MagicDNS). */
    static boolean isAcceptableTarget(String host) {
        if (host == null || host.isEmpty() || host.length() > 253) return false;
        if (ipv4(host) != null) return isLocalOrAway(host);
        if (!host.matches("[A-Za-z0-9.-]+")) return false;
        String h = host.toLowerCase(java.util.Locale.US);
        return h.endsWith(".local") || h.endsWith(".ts.net") || !h.contains(".");
    }

    /**
     * An address the person typed by hand: a valid dotted-quad IPv4 (home or away network) or the name
     * of a PC (".local", MagicDNS, or a single word). Hosts that only look like numbers (134744072,
     * 0x08080808, 010.1.1.1, 1.2.3) are refused: the system resolver would read them as another
     * address. IPv6 literals are refused too. Names are reached only over the pinned HTTPS path.
     */
    static boolean isAcceptableTypedTarget(String host) {
        if (host == null || host.isEmpty() || host.length() > 253) return false;
        if (!host.matches("[A-Za-z0-9.-]+")) return false;
        int[] ip = ipv4(host);
        if (ip != null) return !hasLeadingZero(host) && isLocalOrAway(host);
        String[] labels = host.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty()) return false;
        }
        if (looksNumeric(labels[labels.length - 1])) return false;
        String h = host.toLowerCase(java.util.Locale.US);
        return h.endsWith(".local") || h.endsWith(".ts.net") || !h.contains(".");
    }

    private static boolean hasLeadingZero(String ipv4Text) {
        for (String p : ipv4Text.split("\\.", -1)) {
            if (p.length() > 1 && p.charAt(0) == '0') return true;
        }
        return false;
    }

    /** All digits, or 0x followed by hex digits: a form a resolver may read as an IPv4 number. */
    private static boolean looksNumeric(String label) {
        if (label.matches("[0-9]+")) return true;
        return label.matches("(?i)0x[0-9a-f]*");
    }

    /**
     * True when talking plain HTTP to this host is acceptable: an IPv4 literal on the away network
     * while a VPN is really up on this device (the tunnel is what encrypts it), this device itself, or
     * the emulator's host. Names never get plain HTTP (a name can resolve anywhere), and nothing else
     * on any network does: those use the pinned HTTPS connection.
     */
    static boolean plainAllowed(String host, boolean vpnUp) {
        if (host == null || host.isEmpty()) return false;
        if (isLoopback(host) || EMULATOR_HOST.equals(host)) return true;
        return vpnUp && isAwayNetwork(host);
    }

    /**
     * True when a request must leave through the tunnel's own network (so it cannot go out over
     * Wi-Fi): plain HTTP to an away-network address. Pinned TLS authenticates itself and is not bound.
     */
    /**
     * Where an API call to a home-network address should go instead when the phone is away: the PC's learned
     * away-from-home (Tailscale) address, or null to keep the paired address. Only when the call is aimed at a
     * home-network host, the device is not on a home network, the tunnel is up, and the learned address really
     * is in the away range. (2026-11-28: a phone paired at home sat 8 s on the home address away from home.)
     */
    static String awayTunnelTarget(String requestHost, boolean onHomeNetwork, boolean tunnelUp, String learnedTunnel) {
        if (onHomeNetwork || !tunnelUp || learnedTunnel == null) return null;
        if (requestHost == null || !isHomeNetwork(requestHost)) return null;
        return isAwayNetwork(learnedTunnel) ? learnedTunnel : null;
    }

    static boolean needsTunnelBinding(String host, boolean https) {
        return !https && isAwayNetwork(host);
    }

    /** As above, with the tunnel state read from the device (see {@link #setVpnProbe}). */
    static boolean plainAllowed(String host) {
        return plainAllowed(host, vpnUpNow());
    }

    /** True when the connection to this host must be HTTPS pinned to {@code fp}. */
    static boolean useTls(String host, String fp, boolean vpnUp) {
        return fp != null && !fp.isEmpty() && !plainAllowed(host, vpnUp);
    }

    static boolean useTls(String host, String fp) {
        return useTls(host, fp, vpnUpNow());
    }

    private static volatile java.util.function.BooleanSupplier vpnProbe = () -> false;

    /**
     * Installed once with the device's real check (the tunnel's own network, see
     * {@link Tailscale#tunnelUp}, not any VPN); until then nothing counts as up (the strict answer).
     */
    static void setVpnProbe(java.util.function.BooleanSupplier probe) {
        vpnProbe = probe == null ? () -> false : probe;
    }

    static boolean vpnUpNow() {
        try {
            return vpnProbe.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
