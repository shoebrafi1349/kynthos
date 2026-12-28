package app.kynthos.home;

import android.app.Activity;
import android.content.Context;

import com.google.gson.JsonObject;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;

import java.util.List;

/**
 * What the TV home screen needs for waking the PC (round-14 screens 4 and 5):
 * the pill host and the wake flow, the saving of the PC's wake addresses, and
 * the cheap "is the PC asleep" check that runs only while the home screen is
 * shown (never while a stream runs, because the activity is paused then).
 */
final class HomeWake {
    /** Not more often than every 20 seconds. */
    static final long WATCH_MS = 20_000;

    interface Answer {
        void pcAnswered(boolean answered);
    }

    private final Activity a;
    private final TvUi ui;
    private final FrameLayout pillHost;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean watching;
    private Answer answer;
    private WakeFlow flow;

    HomeWake(Activity a, TvUi ui, FrameLayout root) {
        this.a = a;
        this.ui = ui;
        pillHost = new FrameLayout(a);
        pillHost.setVisibility(View.GONE);
        root.addView(pillHost, new FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** Back belongs to the pill while it shows. Returns true when it handled the key. */
    boolean onBack() {
        return flow != null && flow.onBack();
    }

    boolean isWaking() {
        return flow != null && flow.isActive();
    }

    /**
     * Play was pressed. When the PC answered, returns false and the caller
     * starts the stream. When it did not and the TV knows how to wake it, the
     * wake sequence runs and {@code go} is called once the PC and the host are
     * up; returns true. With no saved address returns false (the old message).
     */
    boolean runBeforePlay(boolean pcAnswered, KynthosConfig config, Runnable go, Runnable help) {
        if (isWaking()) return true;
        // Same rule as the "Play (wakes the PC)" label (isAsleep): away from the home network a wake
        // packet goes nowhere, so Play just tries to stream and shows the usual message.
        if (pcAnswered || config == null || !KynthosWake.canWake(a) || !onHomeNetwork()) return false;
        flow = new WakeFlow(a, ui, pillHost, config, go, help);
        flow.start();
        return true;
    }

    /** Wake now: send the packets and say so; no stream. */
    void wakeNow() {
        if (!KynthosWake.canWake(a)) {
            KynthosTasks.toast(a, "This TV does not know your PC's address yet. Open Kynthos while the PC is on.");
            return;
        }
        new Thread(() -> KynthosWake.send(a), "kynthos-wake-send").start();
        WakeFlow.notice(a, ui, "Waking your PC");
    }

    // ---- Saving the addresses ----

    /**
     * Call off the UI thread after the PC answered: keeps its MAC, broadcast and endpoint data for when it
     * sleeps. Everything is written to the PC the {@code api} belongs to (its config's id) and only when the
     * answer's pc_id is that PC; an answer from another PC is dropped.
     */
    /** The PC sends the wake relay settings to a paired phone: keep them so Wake works without typing a code. */
    private static void saveWakeRelay(Context a, String pcId, KynthosApi.PcInfo info) {
        JsonObject root = new JsonObject();
        if (info.wakeRelay != null) root.add("wakeRelay", info.wakeRelay);
        else if (info.wake_relay != null) root.add("wake_relay", info.wake_relay);
        WakeRelay.saveFromPc(a, pcId, root);
    }

    static void remember(Context a, KynthosApi api, KynthosApi.Status status) {
        if (api.config() == null) return;
        String pcId = KynthosPcs.localIdFor(api.config());
        String expected = api.config().hostId;
        android.util.Log.i("WakeRelay", "remember: pc=" + pcId + " status.pc_id=" + (status == null ? "null" : status.pc_id) + " expected=" + expected);
        if (status != null && !KynthosRoute.idMatches(expected, status.pc_id)) return;
        List<String> macs = null;
        List<String> broadcast = null;
        boolean sawBatteryField = false;
        KynthosApi.PcInfo info = null;
        try {
            info = api.pcInfo();
        } catch (Exception ignored) {
            android.util.Log.i("WakeRelay", "pcInfo failed: " + ignored);
            // An older PC app has no /pc/info: the addresses saved earlier stay.
        }
        android.util.Log.i("WakeRelay", "info=" + (info != null) + " info.pc_id=" + (info == null ? "-" : info.pc_id) + " relay=" + (info != null && (info.wakeRelay != null || info.wake_relay != null)));
        if (info != null && KynthosRoute.idMatches(expected, info.pc_id)) {
            saveWakeRelay(a, pcId, info);
            macs = KynthosWake.homeMacs(info.adapters, info.macAddresses);
            List<String> homeBroadcast = KynthosWake.homeBroadcasts(info.adapters);
            broadcast = homeBroadcast.isEmpty() ? info.broadcast : homeBroadcast;
            KynthosWake.rememberCanWake(a, pcId, info.canWake, info.canWakeReason);
            sawBatteryField = PcsLogic.hasBatteryField(info);
            if (PcsLogic.hasBattery(info) || "laptop".equals(info.kind)) {
                markLaptop(a, pcId);
            }
            EndpointStore.remember(a, pcId, expected, info.pc_id, Endpoint.fromRaw(info.endpoints), info.kind,
                    info.adapters);
        } else {
            info = null;
        }
        if (!sawBatteryField) {
            KynthosPcs.Pc known = KynthosPcs.find(a, pcId);
            if (known != null && !known.laptop) {
                try {
                    if (PcsLogic.hasBattery(api.power())) {
                        markLaptop(a, pcId);
                    }
                } catch (Exception ignored) {
                    // Older PC app or unreachable /pc/power.
                }
            }
        }
        // The PC's own word (pc_id matched above) links it to its the stream engine computer entry.
        if (status != null && status.host_uuid != null) {
            PollTargets.bindUuid(a, pcId, status.host_uuid);
        }
        KynthosWake.remember(a, pcId, macs, broadcast, homeAddresses(a, pcId, status));
        // Only an authenticated answer may refresh the saved endpoints and the tunnel address.
        boolean authenticated = status != null && status.lanAuthenticated;
        if (authenticated) {
            EndpointStore.remember(a, pcId, expected, status.pc_id, status.trustedEndpoints(), status.kind, null);
        }
        String tunnel = AddressCandidates.tunnel(api.pairedHost(), authenticated);
        // Paired at home by code, the phone never reached the tunnel: the PC names its own (2026-12-11).
        if (tunnel == null && status != null) {
            tunnel = AddressCandidates.tunnel(status.trustedTailscaleIp(), authenticated);
        }
        KynthosWake.rememberTunnel(a, pcId, tunnel);
    }

    /** The PC's home-network addresses: the endpoints it listed (home and hotspot), else the old lan_ips. */
    private static List<String> homeAddresses(Context a, String pcId, KynthosApi.Status status) {
        List<String> out = new java.util.ArrayList<>();
        List<Endpoint> eps = status == null ? null : status.trustedEndpoints();
        if (eps != null) {
            for (Endpoint e : eps) {
                if (Endpoint.HOME.equals(e.role) || Endpoint.HOTSPOT.equals(e.role)) out.add(e.ip);
            }
        }
        if (!out.isEmpty()) return AddressCandidates.lan(out, true);
        return AddressCandidates.lan(status == null ? null : status.trustedLanIps(), true);
    }

    private static void markLaptop(Context a, String pcId) {
        if (pcId == null || pcId.isEmpty()) return;
        KynthosPcs.Pc pc = KynthosPcs.find(a, pcId);
        if (pc != null && !pc.laptop) {
            KynthosPcs.setLaptop(a, pcId, true);
        }
    }

    // ---- Is the PC asleep? ----

    /** Unreachable, but the TV is on the home network and knows how to wake it. */
    boolean isAsleep(boolean pcAnswered) {
        return HoldOptions.wakeOffered(pcAnswered, KynthosWake.canWake(a), onHomeNetwork());
    }

    private boolean onHomeNetwork() {
        return KynthosWake.canReachForWake(a);
    }

    /** Starts the periodic check while the home screen shows. */
    void startWatch(Answer onAnswer) {
        answer = onAnswer;
        if (watching) return;
        watching = true;
        handler.postDelayed(watch, WATCH_MS);
    }

    /** Stops it (the home screen is covered, for example by a stream). */
    void stopWatch() {
        watching = false;
        handler.removeCallbacks(watch);
    }

    private final Runnable watch = new Runnable() {
        @Override
        public void run() {
            if (!watching) return;
            handler.postDelayed(this, WATCH_MS);
            KynthosConfig config = KynthosConfig.load(a);
            if (config == null || isWaking()) return;
            new Thread(() -> {
                boolean ok;
                KynthosApi.Status st = null;
                try {
                    st = KynthosApi.quick(config).status();
                    ok = true;
                } catch (Exception e) {
                    ok = false;
                }
                boolean up = ok;
                KynthosApi.Status seen = st;
                if (up) remember(a, KynthosApi.quick(config), seen);
                a.runOnUiThread(() -> {
                    if (watching && answer != null && !a.isFinishing()) answer.pcAnswered(up);
                });
            }, "kynthos-wake-watch").start();
        }
    };
}
