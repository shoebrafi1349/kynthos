package app.kynthos.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sends periodic live stream stats (POST /stream/live) every 5 s while a stream is connected,
 * and a final report with ended=true when the stream stops.
 */
public final class LiveReporter {
    public static final long REPORT_INTERVAL_MS = 5_000L;
    private static final long INITIAL_DELAY_MS = 1_000L;

    public static final class Stats {
        public final float fps;
        public final int bitrateKbps;
        public final int width;
        public final int height;

        public Stats(float fps, int bitrateKbps, int width, int height) {
            this.fps = fps;
            this.bitrateKbps = bitrateKbps;
            this.width = width;
            this.height = height;
        }
    }

    public interface StatsSource {
        Stats read();
    }

    interface Sink {
        void send(Map<String, Object> payload);
    }

    private final Sink testSink;
    private final Object lock = new Object();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kynthos-live-report");
        t.setDaemon(true);
        return t;
    });

    private Handler handler;
    private boolean active;
    private long lastSentAtMs = Long.MIN_VALUE;
    private Context appContext;
    private KynthosApi api;
    private String app;
    private String streamHost;
    private StatsSource statsSource;
    private Stats lastStats;

    public LiveReporter() {
        this.testSink = null;
    }

    LiveReporter(Sink testSink) {
        this.testSink = testSink;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            boolean keepGoing;
            synchronized (lock) {
                keepGoing = active;
            }
            if (!keepGoing) return;
            reportNow(SystemClock.elapsedRealtime());
            synchronized (lock) {
                if (active && handler != null) {
                    handler.postDelayed(this, REPORT_INTERVAL_MS);
                }
            }
        }
    };

    public void started(Context c, String appName, String streamHost, StatsSource source) {
        if (c == null) return;
        Context appCtx = c.getApplicationContext();
        KynthosConfig cfg = KynthosConfig.load(appCtx);
        KynthosApi liveApi = cfg == null ? null : KynthosApi.quick(cfg);
        synchronized (lock) {
            this.appContext = appCtx;
            this.api = liveApi;
            this.app = appName;
            this.streamHost = streamHost;
            this.statsSource = source;
            this.lastStats = null;
            this.lastSentAtMs = Long.MIN_VALUE;
            this.active = true;
            if (handler == null) {
                handler = new Handler(Looper.getMainLooper());
            }
            handler.removeCallbacks(tick);
            handler.postDelayed(tick, INITIAL_DELAY_MS);
        }
    }

    public void onStats(float fps, float bitrateMbps, int width, int height) {
        int kbps = bitrateMbps >= 0f ? Math.round(bitrateMbps * 1000f) : 0;
        Stats snapshot = new Stats(fps, kbps, width, height);
        synchronized (lock) {
            if (!active) return;
            if (kbps > 0 || lastStats == null) {
                lastStats = snapshot;
            } else {
                lastStats = new Stats(fps, lastStats.bitrateKbps, width, height);
            }
        }
        reportNow(SystemClock.elapsedRealtime());
    }

    public void stop() {
        Map<String, Object> payload;
        KynthosApi sendApi;
        synchronized (lock) {
            if (!active) return;
            active = false;
            if (handler != null) {
                handler.removeCallbacks(tick);
            }
            Stats s = currentStatsLocked();
            String route = routeFor(api != null ? api.streamEndpoint() : null, fallbackHostLocked());
            payload = buildPayload(app,
                    s != null ? s.fps : 0f,
                    s != null ? s.bitrateKbps : 0,
                    route,
                    s != null ? s.width : 0,
                    s != null ? s.height : 0,
                    true);
            sendApi = api;
        }
        dispatch(sendApi, payload);
    }

    private void reportNow(long nowMs) {
        String currentApp;
        Stats s;
        Endpoint ep;
        String host;
        synchronized (lock) {
            if (!active) return;
            currentApp = app;
            s = currentStatsLocked();
            ep = api != null ? api.streamEndpoint() : null;
            host = fallbackHostLocked();
        }
        String route = routeFor(ep, host);
        maybeSend(nowMs, currentApp,
                s != null ? s.fps : 0f,
                s != null ? s.bitrateKbps : 0,
                route,
                s != null ? s.width : 0,
                s != null ? s.height : 0);
    }

    boolean maybeSend(long nowMs, String appName, float fps, int bitrateKbps, String route, int width, int height) {
        Map<String, Object> payload;
        KynthosApi sendApi;
        synchronized (lock) {
            if (lastSentAtMs != Long.MIN_VALUE && nowMs - lastSentAtMs < REPORT_INTERVAL_MS) {
                return false;
            }
            lastSentAtMs = nowMs;
            payload = buildPayload(appName, fps, bitrateKbps, route, width, height, false);
            sendApi = api;
        }
        dispatch(sendApi, payload);
        return true;
    }

    private Stats currentStatsLocked() {
        Stats fromSource = statsSource != null ? statsSource.read() : null;
        if (fromSource != null) {
            if (fromSource.bitrateKbps <= 0 && lastStats != null && lastStats.bitrateKbps > 0) {
                return new Stats(fromSource.fps, lastStats.bitrateKbps, fromSource.width, fromSource.height);
            }
            return fromSource;
        }
        return lastStats;
    }

    private String fallbackHostLocked() {
        if (streamHost != null && !streamHost.isEmpty()) return streamHost;
        return api != null && api.config() != null ? api.config().host : null;
    }

    private void dispatch(KynthosApi sendApi, Map<String, Object> payload) {
        if (testSink != null) {
            testSink.send(payload);
            return;
        }
        if (sendApi == null && appContext != null) {
            KynthosConfig cfg = KynthosConfig.load(appContext);
            if (cfg != null) sendApi = KynthosApi.quick(cfg);
        }
        final KynthosApi target = sendApi;
        if (target == null) return;
        executor.execute(() -> {
            try {
                target.liveReport(payload);
            } catch (Exception ignored) {
                // The PC is out of reach or does not support /stream/live.
            }
        });
    }

    static String routeFor(Endpoint endpoint, String host) {
        if (endpoint != null) {
            return endpoint.isTailscale() ? "away" : "home";
        }
        if (host != null && !host.trim().isEmpty()) {
            String h = host.trim();
            if (KynthosAddress.isAwayNetwork(h) || Endpoint.TAILSCALE.equals(Endpoint.roleFor(h))) {
                return "away";
            }
        }
        return "home";
    }

    static Map<String, Object> buildPayload(String app, float fps, int bitrateKbps, String route,
                                            int width, int height, boolean ended) {
        Map<String, Object> body = new HashMap<>();
        body.put("app", app == null || app.trim().isEmpty() ? "Stream" : app.trim());
        if (fps > 0f) body.put("fps", Math.round(fps));
        if (bitrateKbps > 0) body.put("bitrate_kbps", bitrateKbps);
        body.put("route", "away".equals(route) ? "away" : "home");
        if (width > 0) body.put("width", width);
        if (height > 0) body.put("height", height);
        if (ended) body.put("ended", true);
        return body;
    }
}
