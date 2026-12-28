package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * The "away from home" helper: finds the Tailscale app (phone or TV build), opens it for the
 * person to sign in, or sends them to the store. Everything here is plain words in the UI; the
 * word "Tailscale" stays in this file and in the Android app's own name.
 */
final class Tailscale {
    static final String PACKAGE = "com.tailscale.ipn";

    private Tailscale() {}

    static boolean installed(Context c) {
        try {
            c.getPackageManager().getPackageInfo(PACKAGE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** The intent that opens the installed app (the TV build has its own Leanback entry), or null. */
    static Intent openIntent(Context c) {
        PackageManager pm = c.getPackageManager();
        Intent i = KynthosTv.isTv(c) ? pm.getLeanbackLaunchIntentForPackage(PACKAGE) : null;
        if (i == null) i = pm.getLaunchIntentForPackage(PACKAGE);
        if (i == null) i = pm.getLeanbackLaunchIntentForPackage(PACKAGE);
        return i;
    }

    /** The store page for the app. */
    static Intent storeIntent() {
        return new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + PACKAGE));
    }

    static Intent webStoreIntent() {
        return new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + PACKAGE));
    }

    /** Opens the app to sign in, or its store page when it is not installed. */
    static void openOrInstall(Activity a) {
        Intent open = installed(a) ? openIntent(a) : null;
        try {
            if (open != null) {
                a.startActivity(open);
                return;
            }
            a.startActivity(storeIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            try {
                a.startActivity(webStoreIntent());
            } catch (RuntimeException e2) {
                Toast.makeText(a, "Could not open the app store on this device.", Toast.LENGTH_LONG).show();
            }
        }
    }

    /** True while any VPN is connected on this device (the away-from-home connection is one). */
    static boolean vpnOn(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        try {
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
            }
        } catch (RuntimeException e) {
            return false; // cannot tell: treat as no VPN (the strict answer)
        }
        return false;
    }

    /** True when one of a VPN network's own interface addresses lies in the tunnel range (100.64.0.0/10). */
    static boolean hasTunnelAddress(Iterable<String> hostAddresses) {
        if (hostAddresses == null) return false;
        for (String ip : hostAddresses) {
            if (isAwayAddress(ip)) return true;
        }
        return false;
    }

    /**
     * The VPN network that carries the tunnel's own address, or null. Any other VPN (a different
     * provider) does not count: it could route 100.64/10 to somebody else. Used for every security
     * decision; {@link #vpnOn} only drives wording.
     */
    static Network tunnelNetwork(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        try {
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                List<String> ips = new ArrayList<>();
                for (LinkAddress a : lp.getLinkAddresses()) ips.add(a.getAddress().getHostAddress());
                if (hasTunnelAddress(ips)) return n;
            }
        } catch (RuntimeException e) {
            return null; // cannot tell: no tunnel (the strict answer)
        }
        return null;
    }

    /** True when the tunnel itself is up: its own network is present AND the Tailscale app is installed. */
    static boolean tunnelUp(Context c) {
        return tunnelNetwork(c) != null && installed(c);
    }

    /**
     * True when the away-from-home connection is up: a VPN is connected AND the Tailscale app is on this
     * device (a VPN of another kind does not count for the "Tailscale is off" wording).
     */
    static boolean up(Context c) {
        return vpnOn(c) && installed(c);
    }

    /** True for an address in the 100.64.0.0/10 range the away-from-home connection uses. */
    static boolean isAwayAddress(String ip) {
        if (ip == null) return false;
        String[] p = ip.split("\\.");
        if (p.length != 4) return false;
        try {
            int a = Integer.parseInt(p[0]);
            int b = Integer.parseInt(p[1]);
            return a == 100 && b >= 64 && b <= 127;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
