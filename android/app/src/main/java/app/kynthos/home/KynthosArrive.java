package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.TreeSet;

/**
 * "When I get home": wakes the PC when the phone joins the home Wi-Fi again. It only wakes. Unlocking always needs a
 * fingerprint, so a phone in a pocket never opens the PC.
 *
 * <p>Home is recognised by the network itself (its router and address range), which needs no permission. The Wi-Fi's
 * name is only for showing, and only read when the person allowed it.
 */
final class KynthosArrive {
    /** Monday first. */
    static final String[] DAYS = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    static final int DEFAULT_DAYS = 0b0111111;
    static final int DEFAULT_UNTIL = 23 * 60;
    static final int LAST_MINUTE = 24 * 60 - 1;
    /** Nights belong to the day before: nothing is woken before this hour. */
    static final int FROM = 5 * 60;
    /** A short Wi-Fi drop at home is not coming home. */
    static final long AWAY_AT_LEAST_MS = 10 * 60_000L;
    private static final long BETWEEN_WAKES_MS = 30 * 60_000L;

    private static final String PREFS = "kynthos_arrive";
    private static final String ON = "on";
    private static final String DAY_BITS = "days";
    private static final String UNTIL = "until";
    private static final String NETWORK = "network";
    private static final String NAME = "network_name";
    private static final String SHOW_NAME = "show_name";
    private static final String AWAY_SINCE = "away_since";
    private static final String LAST_WAKE = "last_wake";

    private KynthosArrive() {}

    static final class Rules {
        boolean on;
        /** Bit 0 is Monday. */
        int days = DEFAULT_DAYS;
        /** Minutes after midnight. */
        int until = DEFAULT_UNTIL;
    }

    /** True when coming home now should wake the PC. Pure. {@code day} 0 is Monday. */
    static boolean shouldWake(Rules r, int day, int minute, long now, long awaySince, long lastWake) {
        if (!r.on || (r.days & (1 << day)) == 0) return false;
        if (minute < FROM || minute > r.until) return false;
        if (awaySince <= 0 || now - awaySince < AWAY_AT_LEAST_MS) return false;
        return lastWake <= 0 || now - lastWake >= BETWEEN_WAKES_MS || now < lastWake;
    }

    static int moveUntil(int minute, int by) {
        return Math.max(FROM, Math.min(LAST_MINUTE, minute + by));
    }

    static String clock(int minute) {
        return String.format(java.util.Locale.ROOT, "%02d:%02d", minute / 60, minute % 60);
    }

    /** "On: Home, not after 23:00" or "Off", for the row that opens the page. */
    static String summary(Rules r, String wifi) {
        if (!r.on) return "Off";
        return "On: " + (wifi.isEmpty() ? "home Wi-Fi" : wifi) + ", not after " + clock(r.until);
    }

    // ------------------------------------------------------------ Saved

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static Rules rules(Context c) {
        SharedPreferences p = prefs(c);
        Rules r = new Rules();
        r.on = p.getBoolean(ON, false);
        r.days = p.getInt(DAY_BITS, DEFAULT_DAYS);
        r.until = p.getInt(UNTIL, DEFAULT_UNTIL);
        return r;
    }

    static void save(Context c, Rules r) {
        prefs(c).edit().putBoolean(ON, r.on).putInt(DAY_BITS, r.days).putInt(UNTIL, r.until).apply();
        ArriveJob.apply(c);
    }

    static String wifiName(Context c) {
        return prefs(c).getString(NAME, "");
    }

    static boolean hasNetwork(Context c) {
        return !prefs(c).getString(NETWORK, "").isEmpty();
    }

    static boolean showsName(Context c) {
        return prefs(c).getBoolean(SHOW_NAME, false);
    }

    static void setShowsName(Context c, boolean on) {
        SharedPreferences.Editor e = prefs(c).edit().putBoolean(SHOW_NAME, on);
        if (!on) e.remove(NAME);
        e.apply();
    }

    static void setHome(Context c, String network, String name) {
        prefs(c).edit().putString(NETWORK, network).putString(NAME, name).remove(AWAY_SINCE).apply();
    }

    static void rename(Context c, String name) {
        prefs(c).edit().putString(NAME, name).apply();
    }

    static boolean atHome(Context c) {
        String saved = prefs(c).getString(NETWORK, "");
        return !saved.isEmpty() && saved.equals(currentNetwork(c));
    }

    /** Looks once: remembers being away, and answers true when the PC should be woken now. */
    static synchronized boolean look(Context c) {
        SharedPreferences p = prefs(c);
        Rules r = rules(c);
        if (!r.on || !hasNetwork(c)) return false;
        long now = System.currentTimeMillis();
        long away = p.getLong(AWAY_SINCE, 0);
        if (!atHome(c)) {
            if (away <= 0 || away > now) p.edit().putLong(AWAY_SINCE, now).apply();
            return false;
        }
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int day = (cal.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7;
        int minute = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE);
        boolean wake = shouldWake(r, day, minute, now, away, p.getLong(LAST_WAKE, 0));
        SharedPreferences.Editor e = p.edit().remove(AWAY_SINCE);
        if (wake) e.putLong(LAST_WAKE, now);
        e.apply();
        return wake;
    }

    // ------------------------------------------------------------ The network, without any permission

    /** What tells this Wi-Fi from others (router, address range, name servers), or "" when not on Wi-Fi. */
    static String currentNetwork(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return "";
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
            LinkProperties lp = cm.getLinkProperties(n);
            String mark = lp == null ? "" : mark(lp);
            if (!mark.isEmpty()) return mark;
        }
        return "";
    }

    private static String mark(LinkProperties lp) {
        TreeSet<String> parts = new TreeSet<>();
        for (RouteInfo r : lp.getRoutes()) {
            InetAddress gateway = r.getGateway();
            if (r.isDefaultRoute() && gateway instanceof Inet4Address) parts.add("router " + gateway.getHostAddress());
        }
        if (parts.isEmpty()) return "";
        for (LinkAddress la : lp.getLinkAddresses()) {
            if (la.getAddress() instanceof Inet4Address) {
                parts.add("range " + range(la.getAddress().getAddress(), la.getPrefixLength()));
            }
        }
        for (InetAddress dns : lp.getDnsServers()) {
            if (dns instanceof Inet4Address) parts.add("dns " + dns.getHostAddress());
        }
        return android.text.TextUtils.join(", ", parts);
    }

    /** "192.0.2.0/24" for any address inside it. */
    static String range(byte[] ip, int prefix) {
        int bits = 0;
        for (byte b : ip) bits = (bits << 8) | (b & 255);
        bits = prefix <= 0 ? 0 : bits & (-1 << (32 - Math.min(prefix, 32)));
        return ((bits >> 24) & 255) + "." + ((bits >> 16) & 255) + "." + ((bits >> 8) & 255) + "." + (bits & 255) + "/" + prefix;
    }
}
