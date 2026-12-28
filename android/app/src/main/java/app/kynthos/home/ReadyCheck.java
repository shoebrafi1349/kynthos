package app.kynthos.home;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * Ready check (round 128): reads what this phone or TV knows about its connection and, when asked, measures the
 * PC for about ten seconds with calls Kynthos already has plus one capped download. Nothing runs on its own: a check
 * starts from a tap and stops when its screen goes. {@link ReadyLogic} says what the numbers mean.
 */
final class ReadyCheck {
    static final int SPEED_SAMPLE_MB = 16;
    static final long SPEED_SAMPLE_MS = 5_000;

    private ReadyCheck() {}

    /** What can be known without asking the PC anything: the connection and the picture that would be asked for. */
    static ReadyLogic.Facts local(Context c, String appUuid) {
        ReadyLogic.Facts f = new ReadyLogic.Facts();
        link(c, f);
        f.away = !KynthosWake.onHomeNetwork(c);
        picture(c, appUuid, f);
        return f;
    }

    /**
     * The whole check. Blocking: call off the UI thread. {@code step} is told 0, 1, 2 as the connection, the PC
     * and the picture are looked at. Returns null when {@code stop} said the screen is gone.
     */
    static ReadyLogic.Facts run(Context c, KynthosApi api, String appUuid, BooleanSupplier stop, IntConsumer step) {
        step.accept(0);
        ReadyLogic.Facts f = local(c, appUuid);
        if (f.link == ReadyLogic.Link.NONE) return f;
        KynthosConfig config = KynthosConfig.load(c);
        KynthosApi quick = config == null ? api : KynthosApi.quick(config);
        step.accept(1);
        try {
            quick.status();
        } catch (KynthosApi.ApiException refused) {
            f.pc = ReadyLogic.Pc.ERROR;
            return f;
        } catch (IOException | RuntimeException silent) {
            f.pc = ReadyLogic.Pc.SILENT;
            f.canWake = KynthosPcState.asleep(false, KynthosWake.canWake(c), KynthosWake.canReachForWake(c));
            return f;
        }
        if (stop.getAsBoolean()) return null;
        NetProbe.Result probe = NetProbe.measureBlocking(c, api);
        f.pingMs = probe.rttMs;
        f.lostCalls = probe.failures;
        try {
            f.hostAnswering = quick.ready().host_answering;
        } catch (IOException | RuntimeException unknown) {
            f.hostAnswering = null; // an older PC app: not known, so nothing is claimed about it
        }
        try {
            KynthosApi.CurrentSession s = quick.session();
            f.busy = s != null && s.app_uuid != null && !Boolean.FALSE.equals(s.connected);
        } catch (IOException | RuntimeException unknown) {
            f.busy = false;
        }
        if (stop.getAsBoolean()) return null;
        step.accept(2);
        // Never on a connection that counts data, and never beside someone else's stream.
        if (!f.metered && !f.busy && !Boolean.FALSE.equals(f.hostAnswering)) {
            f.speedTried = true;
            try {
                f.speedKbps = api.speedSampleKbps(SPEED_SAMPLE_MB, SPEED_SAMPLE_MS, stop);
            } catch (KynthosApi.ApiException e) {
                f.speedUnsupported = e.status == 404 || e.status == 403;
            } catch (IOException | RuntimeException failed) {
                f.speedKbps = -1;
            }
        }
        return stop.getAsBoolean() ? null : f;
    }

    /** The picture one step lighter than the one chosen now, or null when the Ready check does not offer one. */
    static StreamPlan.Preset lighter(Context c, String appUuid) {
        StreamResolver.Result now = StreamResolver.resolve(c, appUuid);
        // A choice made for this one game (here or on the PC) wins over the connection's, so changing
        // the connection's would do nothing: no offer then.
        if (now.source.startsWith("game_") || now.source.startsWith("pc_game_")) return null;
        switch (now.preset) {
            case VERY_GOOD:
                return StreamPlan.Preset.GOOD;
            case GOOD:
                return StreamPlan.Preset.OK;
            case OK:
                return StreamPlan.Preset.POOR;
            default:
                return null; // the lowest picture is never pushed on anyone
        }
    }

    /** Uses the lighter picture for this kind of connection only. Returns what to tell the person, or null. */
    static String useLighter(Context c, String appUuid) {
        StreamPlan.Preset lower = lighter(c, appUuid);
        if (lower == null) return null;
        boolean perConnection = StreamChoice.rememberPerNetwork(c);
        StreamChoice.choose(c, StreamChoice.network(c), lower);
        return perConnection ? "Lighter picture is on for this connection" : "Lighter picture is on for every connection";
    }

    private static void picture(Context c, String appUuid, ReadyLogic.Facts f) {
        StreamResolver.Result now = StreamResolver.resolve(c, appUuid);
        f.neededKbps = now.step.kbps;
        StreamPlan.Preset lower = lighter(c, appUuid);
        if (lower == null) return;
        int kbps = StreamChoice.profileStep(c, ScreenType.detect(c), lower).kbps;
        f.lighterKbps = kbps < f.neededKbps ? kbps : -1;
    }

    @SuppressWarnings("deprecation") // getConnectionInfo still gives signal and frequency without the location permission
    private static void link(Context c, ReadyLogic.Facts f) {
        f.link = ReadyLogic.Link.NONE;
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            if (cm == null) return;
            NetworkCapabilities wifi = null, cable = null, mobile = null;
            // The real networks, looking past a VPN (Tailscale) that may be the active one.
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                        || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) cable = caps;
                else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = caps;
                else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) mobile = caps;
            }
            NetworkCapabilities used = cable != null ? cable : wifi != null ? wifi : mobile;
            if (used == null) return;
            f.link = cable != null ? ReadyLogic.Link.CABLE : wifi != null ? ReadyLogic.Link.WIFI : ReadyLogic.Link.MOBILE;
            f.metered = f.link == ReadyLogic.Link.MOBILE || !used.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
            if (f.link != ReadyLogic.Link.WIFI) return;
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wm == null ? null : wm.getConnectionInfo();
            if (info == null) return;
            int rssi = info.getRssi();
            f.rssi = rssi > -127 && rssi < 0 ? rssi : null;
            f.mhz = Math.max(0, info.getFrequency());
        } catch (RuntimeException unknown) {
            f.link = ReadyLogic.Link.WIFI; // cannot tell: claim nothing about the signal
            f.rssi = null;
        }
    }
}
