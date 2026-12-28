package app.kynthos.home;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Parses the {@code fitremote://pair?...} link Kynthos shows as a QR code.
 * <p>
 * v1: {@code host, port, code}. v2 adds {@code v=2, alt} (a second address to try,
 * such as the away-from-home one), {@code id} (the PC's stable id, checked against
 * {@code /hello}) and {@code name} (the PC's name). Plain Java (no Android types)
 * so it can be unit tested.
 */
public final class PairLink {
    public static final int DEFAULT_PORT = 47110;

    public final int version;
    public final String host;
    /** A second address to try when {@link #host} does not answer; empty when none. */
    public final String alt;
    public final int port;
    /** The port of {@link #alt}; the same as {@link #port} when the link has no {@code altport}. */
    public final int altPort;
    public final String code;
    /** The PC's id from the link; empty for a v1 link. */
    public final String id;
    /** The PC's name from the link; empty for a v1 link. */
    public final String name;
    /** SHA-256 of the PC's home-network certificate (64 hex digits); empty when the link has none. */
    public final String fp;
    /** Every address the PC listed in {@code eps=} (connection core spec); empty for an older link. */
    final java.util.List<Endpoint> endpoints;

    private PairLink(int version, String host, String alt, int port, int altPort, String code, String id, String name,
                     String fp, java.util.List<Endpoint> endpoints) {
        this.endpoints = endpoints;
        this.version = version;
        this.host = host;
        this.alt = alt;
        this.port = port;
        this.altPort = altPort;
        this.code = code;
        this.id = id;
        this.name = name;
        this.fp = fp;
    }

    /** Returns null for anything that is not a well-formed pairing link. */
    public static PairLink parse(String link) {
        if (link == null) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(link.trim());
        } catch (Exception e) {
            return null;
        }
        if (!("kynthosremote".equalsIgnoreCase(uri.getScheme()) || "fitremote".equalsIgnoreCase(uri.getScheme())) || !"pair".equalsIgnoreCase(uri.getHost())) {
            return null;
        }
        String host = null;
        String code = null;
        String alt = "";
        String id = "";
        String name = "";
        String fp = "";
        boolean hasFp = false;
        java.util.List<Endpoint> endpoints = new java.util.ArrayList<>();
        int version = 1;
        int port = DEFAULT_PORT;
        int altPort = -1;
        String query = uri.getRawQuery();
        if (query == null) {
            return null;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = pair.substring(0, eq);
            String value;
            try {
                value = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name());
            } catch (Exception e) {
                return null;
            }
            switch (key) {
                case "host":
                    host = value;
                    break;
                case "alt":
                    alt = value;
                    break;
                case "id":
                    id = value;
                    break;
                case "name":
                    name = value;
                    break;
                case "fp":
                    hasFp = true;
                    fp = KynthosPin.normalize(value);
                    break;
                case "eps":
                    endpoints = Endpoint.parseCompact(value);
                    break;
                case "code":
                    code = value;
                    break;
                case "v":
                    try {
                        version = Integer.parseInt(value);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                    break;
                case "altport":
                    try {
                        altPort = Integer.parseInt(value);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                    break;
                case "port":
                    try {
                        port = Integer.parseInt(value);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                    break;
                default:
                    break;
            }
        }
        if (host == null || host.isEmpty() || code == null || !code.matches("\\d{6}") || port <= 0 || port > 65535
                || (altPort != -1 && (altPort <= 0 || altPort > 65535))) {
            return null;
        }
        if (version < 1 || (hasFp && fp.isEmpty())) {
            return null;
        }
        return new PairLink(version, host, alt, port, altPort == -1 ? port : altPort, code, id, name, fp, endpoints);
    }

    /**
     * True when the link is safe to offer to the person: its addresses are on a home network or the
     * away-from-home network (or are such a PC's name), and an id, when present, is 16 hex digits.
     * Anyone can make a link, so everything in it is checked before it is shown.
     */
    public boolean isAcceptable() {
        if (!KynthosAddress.isAcceptableTarget(host)) return false;
        if (!alt.isEmpty() && !KynthosAddress.isAcceptableTarget(alt)) return false;
        return id.isEmpty() || KynthosPcInfo.cleanId(id) != null;
    }

    /** The name to show: cut to 60 characters, markup and control characters removed. */
    public String displayName() {
        return KynthosPcInfo.cleanName(name);
    }

    /**
     * Every address to try for pairing, best first (see {@link PairTargets}): the PC's {@code eps=} list ranked
     * for this phone's networks, then the plain host and alt of an older link.
     */
    PairTargets targets(KynthosRoute.Net net) {
        return PairTargets.of(this, net);
    }

    /** The hosts to try, in order: the main one, then the alternative when there is one. */
    public String[] hostsToTry() {
        return alt.isEmpty() || alt.equals(host) ? new String[]{host} : new String[]{host, alt};
    }

    /** The ports for {@link #hostsToTry()}, in the same order. */
    public int[] portsToTry() {
        return hostsToTry().length == 1 ? new int[]{port} : new int[]{port, altPort};
    }
}
