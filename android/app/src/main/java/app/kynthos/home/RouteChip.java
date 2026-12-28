package app.kynthos.home;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

/**
 * Round 84: the small pill that says which way the stream travels: "Cable route" (the phone is on a cable), "Wi-Fi" (home
 * Wi-Fi) or "Private link" (away from home). The words are pure; {@link #current} reads the phone's network.
 */
final class RouteChip {
    private RouteChip() {}

    /** The pill's words for a {@link LaptopStatus#route} word ("Cable", "Wi-Fi", "Away"), or "" for none. */
    static String label(String route) {
        if (route == null) return "";
        switch (route) {
            case "Cable":
                return "Cable route";
            case "Wi-Fi":
                return "Wi-Fi";
            case "Away":
                return "Private link";
            default:
                return "";
        }
    }

    /** The pill's words for the network the phone is on now. */
    static String current(Context c) {
        return label(LaptopStatus.route(KynthosWake.onHomeNetwork(c), onEthernet(c)));
    }

    static boolean onEthernet(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
        } catch (RuntimeException e) {
            return false;
        }
    }
}
