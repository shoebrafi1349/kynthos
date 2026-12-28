package app.kynthos.home;

import java.util.ArrayList;
import java.util.List;

/**
 * The addresses a pairing tries, in order, with one port each. A link with {@code eps=} is ranked by the same
 * rules as every later call ({@link KynthosRoute#rank}); the plain host and alt follow, so an older link behaves as
 * before. A link endpoint (a cable to another PC) is only tried on a matching subnet. Plain Java.
 */
final class PairTargets {
    final String[] hosts;
    final int[] ports;

    private PairTargets(List<String> hosts, List<Integer> ports) {
        this.hosts = hosts.toArray(new String[0]);
        this.ports = new int[ports.size()];
        for (int i = 0; i < this.ports.length; i++) this.ports[i] = ports.get(i);
    }

    static PairTargets of(PairLink link, KynthosRoute.Net net) {
        List<String> hosts = new ArrayList<>();
        List<Integer> ports = new ArrayList<>();
        // The pin is known from the link (fp) or not needed (tailscale), so TLS endpoints stay usable.
        List<Endpoint> ranked = KynthosRoute.rank(link.endpoints, net == null ? new KynthosRoute.Net(null, true, "") : net,
                true, null);
        for (Endpoint e : ranked) add(hosts, ports, e.ip, e.port);
        String[] plain = link.hostsToTry();
        int[] plainPorts = link.portsToTry();
        for (int i = 0; i < plain.length; i++) add(hosts, ports, plain[i], plainPorts[i]);
        return new PairTargets(hosts, ports);
    }

    private static void add(List<String> hosts, List<Integer> ports, String host, int port) {
        for (int i = 0; i < hosts.size(); i++) {
            if (hosts.get(i).equalsIgnoreCase(host) && ports.get(i) == port) return;
        }
        hosts.add(host);
        ports.add(port);
    }
}
