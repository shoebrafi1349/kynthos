package app.kynthos.home;

import android.content.Context;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import java.util.List;

/** The phone's side of {@link KynthosRoute}: saved endpoints, the networks it is on, and the last good address. */
final class RouteHost implements KynthosRoute.Host {
    private final Context app;

    RouteHost(Context app) {
        this.app = app;
    }

    @Override
    public List<Endpoint> endpoints(String pcId) {
        return EndpointStore.load(app, pcId);
    }

    @Override
    public KynthosRoute.Net net() {
        List<HomeRoute.Link> links = HomeRoute.deviceLinks(app);
        return new KynthosRoute.Net(links, Tailscale.tunnelUp(app), networkKey(links));
    }

    @Override
    public String lastGood(String pcId, String networkKey) {
        return EndpointStore.lastGood(app, pcId, networkKey);
    }

    @Override
    public void setLastGood(String pcId, String networkKey, String endpointKey) {
        EndpointStore.setLastGood(app, pcId, networkKey, endpointKey);
    }

    /** The Wi-Fi name when Android shows it, else the first Wi-Fi/Ethernet subnet, else "mobile". */
    private String networkKey(List<HomeRoute.Link> links) {
        if (links.isEmpty()) return "mobile";
        try {
            WifiManager wm = app.getSystemService(WifiManager.class);
            WifiInfo info = wm == null ? null : wm.getConnectionInfo();
            String ssid = info == null ? null : info.getSSID();
            if (ssid != null && !ssid.isEmpty() && !"<unknown ssid>".equals(ssid)) return "ssid:" + ssid;
        } catch (RuntimeException ignored) {
            // No permission to read the name: the subnet below still tells networks apart.
        }
        HomeRoute.Link l = links.get(0);
        int cut = l.ip.lastIndexOf('.');
        return "net:" + (cut > 0 ? l.ip.substring(0, cut) : l.ip) + "/" + l.prefix;
    }
}
