package app.kynthos.home;

import android.content.Context;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Which addresses the the stream engine poller may use for a computer (docs/connection-core-spec.md section 5).
 * A computer is matched to its Kynthos PC by the host uuid that PC reported (saved per PC); only that
 * PC's own endpoints are used. A computer with no matching PC gets no Kynthos addresses at all, so one
 * PC's addresses are never written into or polled for another PC's record.
 */
public final class PollTargets {
    /** The addresses of one Kynthos PC, ready for the poller. */
    public static final class Plan {
        public final String pcId;
        /** Home and hotspot addresses (private LAN), in the PC's own order. */
        public final List<String> lan;
        /** The away-from-home (tailscale) address, or null. */
        public final String tunnel;
        /** The PC's saved streaming host uuid, or "" when not known yet. */
        public final String hostUuid;

        Plan(String pcId, List<String> lan, String tunnel, String hostUuid) {
            this.pcId = pcId;
            this.lan = lan;
            this.tunnel = tunnel;
            this.hostUuid = hostUuid == null ? "" : hostUuid;
        }
    }

    /** What the lookup needs from storage; the phone's version reads the saved per-PC data. */
    interface Source {
        List<String> pcIds();

        String hostUuid(String pcId);

        List<Endpoint> endpoints(String pcId);

        /** Away address the app learned another way (pairing), or null. */
        String fallbackTunnel(String pcId);
    }

    private PollTargets() {}

    /** The PC whose saved host uuid is {@code uuid}, or null (also for a blank uuid). */
    static String pcIdForUuid(Source src, String uuid) {
        if (uuid == null || uuid.isEmpty()) return null;
        for (String id : src.pcIds()) {
            if (uuid.equals(src.hostUuid(id))) return id;
        }
        return null;
    }

    /** The plan for {@code pcId}, or null when that is not a paired PC. */
    static Plan planFor(Source src, String pcId) {
        if (pcId == null || !src.pcIds().contains(pcId)) return null;
        Set<String> lan = new LinkedHashSet<>();
        String tunnel = null;
        for (Endpoint e : src.endpoints(pcId)) {
            if (e.isTailscale()) {
                if (tunnel == null) tunnel = e.ip;
            } else if (Endpoint.LINK.equals(e.role)) {
                continue; // a cable to another PC is never offered to a phone
            } else if (AddressCandidates.isPrivateLan(e.ip)) {
                lan.add(e.ip);
            }
        }
        if (tunnel == null) tunnel = src.fallbackTunnel(pcId);
        return new Plan(pcId, new ArrayList<>(lan), tunnel, src.hostUuid(pcId));
    }

    /**
     * True when an answer from the host may be used for a record whose uuid is {@code known}. A blank
     * known uuid (a PC being added) accepts any answer unless the bound PC already saved a uuid, which
     * then must match ({@code savedForPc}).
     */
    public static boolean answerMatches(String known, String savedForPc, String answered) {
        if (answered == null || answered.isEmpty()) return false;
        if (known != null && !known.isEmpty()) return known.equals(answered);
        if (savedForPc != null && !savedForPc.isEmpty()) return savedForPc.equals(answered);
        return true;
    }

    // ---- On the phone ----

    private static Source source(final Context c) {
        return new Source() {
            @Override
            public List<String> pcIds() {
                List<String> ids = new ArrayList<>();
                for (KynthosPcs.Pc p : KynthosPcs.list(c)) ids.add(p.id);
                return ids;
            }

            @Override
            public String hostUuid(String pcId) {
                return EndpointStore.hostUuid(c, pcId);
            }

            @Override
            public List<Endpoint> endpoints(String pcId) {
                return EndpointStore.load(c, pcId);
            }

            @Override
            public String fallbackTunnel(String pcId) {
                return HomeRoute.learnedTunnelFor(c, pcId, KynthosConfig.loadForPc(c, pcId));
            }
        };
    }

    /** The Kynthos PC for a the stream engine computer uuid, or null when none matches. */
    public static String pcIdFor(Context c, String hostUuid) {
        return pcIdForUuid(source(c), hostUuid);
    }

    /** The addresses of a PC, or null when it is not paired. */
    public static Plan plan(Context c, String pcId) {
        return planFor(source(c), pcId);
    }

    /** Saves the host uuid a PC reported itself (callers check {@link #answerMatches} first when adding). */
    public static boolean bindUuid(Context c, String pcId, String hostUuid) {
        return EndpointStore.setHostUuid(c, pcId, hostUuid);
    }

    public static String savedUuid(Context c, String pcId) {
        return EndpointStore.hostUuid(c, pcId);
    }
}
