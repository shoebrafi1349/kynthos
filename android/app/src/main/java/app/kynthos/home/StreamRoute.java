package app.kynthos.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The route drawn in Connection details, Route tab (round 80): the hops from this phone to the PC, which link
 * is the slowest, and one plain sentence. The hops follow the network the phone is on (the same keys as
 * StreamChoice.currentNetKey: home, away, mobile). Generic by default: phone, Wi-Fi, PC (and the internet
 * when away). Pure logic, no Android types.
 */
final class StreamRoute {
    /** How the stream is doing, as the verdict and the stall check say it. */
    enum State { GREAT, OKAY, POOR, LOST }

    /** The picture a hop is drawn with. */
    enum Kind { PHONE, ACCESS_POINT, INTERNET, LAPTOP }

    static final class Node {
        final Kind kind;
        final String name;

        Node(Kind kind, String name) {
            this.kind = kind;
            this.name = name;
        }
    }

    /** One link between two hops: wired is drawn solid, wireless dashed. */
    static final class Link {
        final String label;
        final boolean wired;

        Link(String label, boolean wired) {
            this.label = label;
            this.wired = wired;
        }
    }

    final List<Node> nodes;
    /** One fewer than the nodes. */
    final List<Link> links;
    /** The link that is the slowest part of this route, or -1 when none stands out. */
    final int slowLink;
    private final String say;
    private final String pcWord;

    private StreamRoute(List<Node> nodes, List<Link> links, int slowLink, String say) {
        this.nodes = Collections.unmodifiableList(nodes);
        this.links = Collections.unmodifiableList(links);
        this.slowLink = slowLink;
        this.say = say;
        String last = nodes.get(nodes.size() - 1).name;
        this.pcWord = "Laptop".equals(last) ? "laptop" : last;
    }

    /** The route for a network key; {@code wifi} is the Wi-Fi link's label (see {@link #wifiLabel}). */
    static StreamRoute of(String netKey, String wifi) {
        return of(netKey, wifi, PrivateExtras.enabled());
    }

    /** {@code laptopNames}: draws "Laptop" instead of "PC". */
    static StreamRoute of(String netKey, String wifi, boolean laptopNames) {
        List<Node> nodes = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        nodes.add(new Node(Kind.PHONE, "This phone"));
        String pc = laptopNames ? "Laptop" : "PC";
        if ("home".equals(netKey)) {
            nodes.add(new Node(Kind.LAPTOP, pc));
            links.add(new Link(wifi, false));
            return new StreamRoute(nodes, links, -1, "Straight to your PC over your home network.");
        }
        nodes.add(new Node(Kind.INTERNET, "Internet"));
        nodes.add(new Node(Kind.LAPTOP, pc));
        if ("mobile".equals(netKey)) {
            links.add(new Link("Mobile data", false));
            links.add(new Link("Private tunnel", false));
            return new StreamRoute(nodes, links, 0,
                    "Mobile data goes up and down. Auto follows it so the game keeps going.");
        }
        links.add(new Link(wifi, false));
        links.add(new Link("Private tunnel", false));
        return new StreamRoute(nodes, links, -1,
                "Away from home, through the private tunnel to the " + ("Laptop".equals(pc) ? "laptop" : pc)
                        + ". The picture is a little softer so it stays smooth.");
    }

    /** True when the slow link is worth tagging: the stream is not great and the route has one that stands out. */
    boolean tagsSlowest(State state) {
        return slowLink >= 0 && (state == State.OKAY || state == State.POOR);
    }

    /** The one sentence under the drawing. */
    String sentence(State state) {
        if (state == State.LOST) return "No link at the moment. The game keeps running on your " + pcWord + ".";
        if (tagsSlowest(state)) return "The slowest part is the " + links.get(slowLink).label.toLowerCase(Locale.US) + ". " + say;
        return say;
    }

    /** "Wi-Fi 5 GHz", "Wi-Fi 2.4 GHz" or just "Wi-Fi" when the band is not known (frequency in MHz, 0 = unknown). */
    static String wifiLabel(int mhz) {
        if (mhz >= 5925) return "Wi-Fi 6 GHz";
        if (mhz >= 4900) return "Wi-Fi 5 GHz";
        if (mhz >= 2400) return "Wi-Fi 2.4 GHz";
        return "Wi-Fi";
    }

    /** The stream's state: lost when no frames arrive, else the verdict (waiting counts as great: nothing to blame yet). */
    static State state(StreamStats.Snapshot s) {
        if (s == null) return State.GREAT;
        if (StreamStats.stalled(s)) return State.LOST;
        switch (StreamVerdict.of(s.rttMs, s.lossPercent).word) {
            case POOR: return State.POOR;
            case OKAY: return State.OKAY;
            default: return State.GREAT;
        }
    }
}
