package app.kynthos.home;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A Kynthos PC found on the network. Plain Java (no Android types) so the TXT parsing and the
 * merge and dedupe of discovery results can be unit tested.
 */
public final class KynthosPcInfo {
    /** The DNS-SD service the PC advertises. */
    public static final String SERVICE_TYPE = "_kynthos._tcp";

    /** The PC's stable id; empty when the advertisement did not carry one. */
    public final String hostId;
    public final String name;
    public final String ip;
    public final int port;
    /** True while the PC has a pairing window open. */
    public final boolean pairOpen;
    /** SHA-256 of the PC's home-network certificate (64 hex digits), or "" when it did not announce one. */
    public final String fp;

    private static final int MAX_NAME = 60;
    private static final int MAX_FIELD = 128;

    public KynthosPcInfo(String hostId, String name, String ip, int port, boolean pairOpen) {
        this(hostId, name, ip, port, pairOpen, "");
    }

    public KynthosPcInfo(String hostId, String name, String ip, int port, boolean pairOpen, String fp) {
        this.hostId = hostId == null ? "" : hostId;
        this.name = name == null || name.isEmpty() ? ip : name;
        this.ip = ip;
        this.port = port;
        this.pairOpen = pairOpen;
        this.fp = KynthosPin.normalize(fp);
    }

    /**
     * What a PC announces is untrusted input (anyone on the Wi-Fi can announce anything). A name is
     * cut to 60 characters with control characters, markup characters and invisible text direction
     * marks removed; the PC's id must be 16 hex digits; an address must be a home-network or
     * away-from-home address.
     */
    static String cleanName(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (int i = 0; i < raw.length() && count < MAX_NAME; ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            boolean bad = type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                    || type == Character.UNASSIGNED || type == Character.PRIVATE_USE
                    || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
                    || cp == '<' || cp == '>' || cp == '&' || cp == '"' || cp == '\'' || cp == '`';
            if (bad) continue;
            sb.appendCodePoint(cp);
            count++;
        }
        return sb.toString().trim();
    }

    /** The id when it is 16 hex digits, else null. */
    static String cleanId(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return raw.matches("[0-9a-fA-F]{16}") ? raw.toLowerCase(java.util.Locale.US) : null;
    }

    /**
     * Builds a PC from a resolved DNS-SD service: TXT keys {@code v, id, name, pair, api}.
     * Returns null when there is no address or the port is not usable. The TXT {@code name}
     * wins over the instance name (instance names can get a " (2)" suffix).
     */
    public static KynthosPcInfo fromTxt(String instanceName, String ip, int port, Map<String, String> txt) {
        if (!acceptableAddress(ip, port)) {
            return null;
        }
        Map<String, String> t = txt == null ? java.util.Collections.<String, String>emptyMap() : txt;
        String name = limit(t.get("name"));
        if (name == null || name.isEmpty()) {
            name = limit(instanceName);
        }
        String id = cleanId(limit(t.get("id")));
        if (id == null) {
            return null;
        }
        return new KynthosPcInfo(id, cleanName(name), ip, port, "1".equals(t.get("pair")), limit(t.get("fp")));
    }

    /** A discovered address must be a home-network or away-from-home IPv4 address with a usable port. */
    static boolean acceptableAddress(String ip, int port) {
        return ip != null && port > 0 && port <= 65535 && KynthosAddress.isLocalOrAway(ip);
    }

    private static String limit(String s) {
        return s == null ? null : (s.length() > MAX_FIELD ? s.substring(0, MAX_FIELD) : s);
    }

    /** The key two sightings of the same PC share: its id and address, else its address. */
    String key() {
        return hostId.isEmpty() ? ip + ":" + port : "id:" + hostId + "@" + ip + ":" + port;
    }

    /**
     * The list with {@code found} added. A PC already listed (same id at the same address, or same
     * address when there is no id) is replaced in place, so the list never shows a PC twice and keeps
     * its order. The same id at a different address is listed as its own row (never silently
     * replaced: that is how a look-alike would take a real PC's place). The list passed in is not
     * changed.
     */
    public static List<KynthosPcInfo> merge(List<KynthosPcInfo> current, KynthosPcInfo found) {
        List<KynthosPcInfo> out = new ArrayList<>(current);
        if (found == null) {
            return out;
        }
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i).key().equals(found.key())) {
                out.set(i, found);
                return out;
            }
        }
        // A sighting with no id at an address we know under an id is the same PC.
        for (int i = 0; i < out.size(); i++) {
            KynthosPcInfo have = out.get(i);
            if (have.ip.equals(found.ip) && have.port == found.port) {
                out.set(i, found.hostId.isEmpty() ? have : found);
                return out;
            }
        }
        out.add(found);
        return out;
    }
}
