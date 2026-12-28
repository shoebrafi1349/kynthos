package app.kynthos.home;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The shortest way to the PC: its home-network address, when this device is on the same network.
 * The stream used to be aimed only at the address the device was paired with, which is the away-from-home
 * one (100.64.0.0/10) for a device paired that way, so even on the PC's own Wi-Fi the video went through
 * the tunnel (and its relay while the tunnel had not found the direct path). The poll now tries this
 * address first and keeps the tunnel as the fallback, so it works at home with or without the tunnel and
 * away from home through it. The PC's home addresses come from its /status answer (KynthosWake keeps them);
 * the PC behind an address is still checked by its id, so a different PC at the same number is refused.
 */
public final class HomeRoute {
    private HomeRoute() {}

    /** One of this device's own IPv4 addresses and the length of its network prefix. */
    static final class Link {
        final String ip;
        final int prefix;

        Link(String ip, int prefix) {
            this.ip = ip;
            this.prefix = prefix;
        }
    }

    /**
     * The PC address (of {@code pcLanIps}, in the order the PC gave them) that lies on a network this
     * device is on, or null. The away network, loopback and link-local addresses never count.
     */
    static String choose(List<String> pcLanIps, List<Link> deviceLinks) {
        if (pcLanIps == null || deviceLinks == null) return null;
        for (String pc : pcLanIps) {
            if (!usable(pc)) continue;
            for (Link link : deviceLinks) {
                if (usable(link.ip) && KynthosWake.sameSubnet(link.ip, link.prefix, pc)) return pc;
            }
        }
        return null;
    }

    private static boolean usable(String ip) {
        int[] n = KynthosAddress.ipv4(ip == null ? null : ip.trim());
        if (n == null) return false;
        if (KynthosAddress.isAwayNetwork(ip) || KynthosAddress.isLoopback(ip)) return false;
        return !(n[0] == 169 && n[1] == 254);
    }

    /**
     * The PC's home-network address reachable from where this device is now, or null (away from home, or
     * no home address saved yet). Every Wi-Fi and Ethernet network is looked at, not only the active
     * one: with a VPN on, the active network is the VPN.
     */
    public static String lanAddressFor(Context c, String pcId) {
        // A gateway is never returned here unchecked: it becomes a home address only after the PC answers
        // there with its pinned certificate and names it (see HomeWake.remember).
        List<String> pc = KynthosWake.savedLanIpsFor(c, pcId);
        if (pc.isEmpty()) return null;
        return choose(pc, deviceLinks(c));
    }

    /**
     * True when {@code ip} is a home-network address on a Wi-Fi or Ethernet network this device is on
     * (looked at underneath any VPN). The stream uses it to treat a VPN at home as a local connection.
     */
    public static boolean isOnHomeLink(Context c, String ip) {
        if (ip == null) return false;
        return choose(java.util.Collections.singletonList(ip), deviceLinks(c)) != null;
    }

    /** {@code lan} (one PC's own home addresses) followed by the phone's private-LAN gateways. */
    public static List<String> withGateways(List<String> lan, Context c) {
        return AddressCandidates.withGateways(lan, deviceGateways(c));
    }

    /** The PC's away-from-home address its authenticated answers were reached at, else the pairing's, or null. */
    public static String learnedTunnelFor(Context c, String pcId, KynthosConfig cfg) {
        return learnedTunnelFor(c, pcId, cfg == null ? null : cfg.host, cfg == null ? "" : cfg.altHost);
    }

    private static String learnedTunnelFor(Context c, String pcId, String host, String altHost) {
        String reached = KynthosWake.savedTunnelFor(c, pcId);
        if (reached != null) return reached;
        return AddressCandidates.pairedTunnel(host, altHost);
    }

    private static List<LinkProperties> wifiOrEthernetProperties(Context c) {
        List<LinkProperties> out = new ArrayList<>();
        ConnectivityManager cm = c == null ? null : c.getSystemService(ConnectivityManager.class);
        if (cm == null) return out;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                continue;
            }
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp != null) out.add(lp);
        }
        return out;
    }

    static List<Link> deviceLinks(Context c) {
        List<Link> links = new ArrayList<>();
        try {
            for (LinkProperties lp : wifiOrEthernetProperties(c)) {
                for (LinkAddress a : lp.getLinkAddresses()) {
                    if (a.getAddress() instanceof Inet4Address) {
                        links.add(new Link(a.getAddress().getHostAddress(), a.getPrefixLength()));
                    }
                }
            }
        } catch (RuntimeException e) {
            return new ArrayList<>(); // cannot tell: no home address (the tunnel path still works)
        }
        return links;
    }

    /** Private-LAN IPv4 default gateways of the phone's Wi-Fi and Ethernet networks. */
    static List<String> deviceGateways(Context c) {
        Set<String> gateways = new LinkedHashSet<>();
        try {
            for (LinkProperties lp : wifiOrEthernetProperties(c)) {
                List<RouteInfo> routes = lp.getRoutes();
                if (routes == null) continue;
                for (RouteInfo route : routes) {
                    if (route == null || !route.isDefaultRoute()) continue;
                    InetAddress gw = route.getGateway();
                    if (!(gw instanceof Inet4Address)) continue;
                    String ip = gw.getHostAddress();
                    if (!"0.0.0.0".equals(ip) && AddressCandidates.isPrivateLan(ip)) {
                        gateways.add(ip);
                    }
                }
            }
        } catch (RuntimeException e) {
            return new ArrayList<>();
        }
        return new ArrayList<>(gateways);
    }
}
