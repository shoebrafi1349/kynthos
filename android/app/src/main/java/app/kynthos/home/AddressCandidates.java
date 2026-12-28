package app.kynthos.home;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Which addresses the poller should try for a saved computer. A computer added by discovery or by hand
 * can be left with only a stale address; the PC's own /status answer (read over the tunnel or pinned
 * TLS) tells the app where the PC really is. Those learned addresses go first, the saved ones after, so
 * a stale saved address never blocks them. Plain Java (no Android types) so it can be unit tested.
 */
public final class AddressCandidates {
    private AddressCandidates() {}

    /**
     * The PC's home-network addresses worth trying, in the order the PC gave them. Nothing is accepted
     * from an answer that did not come over an authenticated path; only private IPv4 addresses count
     * (loopback, link-local, the tunnel range and public addresses never do).
     */
    static List<String> lan(List<String> pcLanIps, boolean authenticated) {
        Set<String> out = new LinkedHashSet<>();
        if (authenticated) addPrivateLan(out, pcLanIps);
        return new ArrayList<>(out);
    }

    /**
     * The PC's away-from-home address (100.64.0.0/10): the host the app just reached it at, kept only
     * when that answer was authenticated. Null for anything else.
     */
    static String tunnel(String reachedHost, boolean authenticated) {
        if (!authenticated || reachedHost == null) return null;
        String ip = reachedHost.trim();
        return KynthosAddress.ipv4(ip) != null && KynthosAddress.isAwayNetwork(ip) ? ip : null;
    }

    /**
     * The PC's away-from-home address saved with the pairing (the main or the alternative address, the
     * first in the tunnel range), or null. A device paired on the home Wi-Fi keeps the home address as the
     * main one, so without this its stream never learned a way to the PC away from home (2026-11-22).
     * Trusted like the pairing itself; the poll still checks the PC's id and certificate.
     */
    static String pairedTunnel(String host, String altHost) {
        String main = tunnel(host, true);
        return main != null ? main : tunnel(altHost, true);
    }

    /**
     * Whether a learned address is polled over pinned HTTPS only. A learned home (LAN) address is a guess
     * about the network, so while the certificate and HTTPS port are known it must answer pinned: an
     * unpinned plain-HTTP answer from any host that returns the right id could otherwise win the race
     * against the pinned home address. The tunnel address is not on the LAN and keeps its own path.
     */
    public static boolean pinLearned(boolean pinnedPollPossible, boolean isTunnel) {
        return pinnedPollPossible && !isTunnel;
    }

    /** Index of the first true entry (the first candidate that answered), or -1 when none has. */
    public static int firstAnswered(boolean[] answered) {
        for (int i = 0; i < answered.length; i++) {
            if (answered[i]) return i;
        }
        return -1;
    }

    /**
     * Index of the candidate that answered earliest (smallest finish time), or -1 when none has. On an exact tie the
     * listed order wins. Two answers that land inside one polling tick are told apart by their finish times, so the
     * faster path wins even when it is listed last.
     */
    public static int earliestAnswered(boolean[] answered, long[] finishedAtNanos) {
        int best = -1;
        for (int i = 0; i < answered.length; i++) {
            if (!answered[i]) continue;
            if (best < 0 || finishedAtNanos[i] < finishedAtNanos[best]) best = i;
        }
        return best;
    }

    /** True when every entry is true (every candidate has finished). An empty list counts as finished. */
    public static boolean allTrue(boolean[] flags) {
        for (boolean f : flags) {
            if (!f) return false;
        }
        return true;
    }

    /**
     * Appends private-LAN {@code gateways} after {@code lan}, skipping duplicates and null, blank,
     * or non-private entries while keeping order.
     */
    static List<String> withGateways(List<String> lan, List<String> gateways) {
        Set<String> out = new LinkedHashSet<>();
        addAll(out, lan);
        addPrivateLan(out, gateways);
        return new ArrayList<>(out);
    }

    /** Learned home addresses, then the learned tunnel address, then the saved ones; no repeats, no nulls. */
    static List<String> ordered(List<String> learnedLan, String learnedTunnel, List<String> saved) {
        Set<String> out = new LinkedHashSet<>();
        addAll(out, learnedLan);
        if (learnedTunnel != null) out.add(learnedTunnel);
        addAll(out, saved);
        return new ArrayList<>(out);
    }

    private static void addAll(Set<String> out, List<String> list) {
        if (list == null) return;
        for (String s : list) if (s != null && !s.trim().isEmpty()) out.add(s.trim());
    }

    private static void addPrivateLan(Set<String> out, List<String> list) {
        if (list == null) return;
        for (String raw : list) {
            String ip = raw == null ? null : raw.trim();
            if (isPrivateLan(ip)) out.add(ip);
        }
    }

    static boolean isPrivateLan(String ip) {
        if (ip == null || KynthosAddress.ipv4(ip) == null) return false;
        if (KynthosAddress.isAwayNetwork(ip) || KynthosAddress.isLoopback(ip)) return false;
        return KynthosAddress.isHomeNetwork(ip) && !ip.startsWith("169.254.");
    }
}
