package app.kynthos.home;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

/**
 * The route picker for ONE PC (docs/connection-core-spec.md section 3). One instance per PC id
 * ({@link #forPc}); its winner, its bad addresses and its failure pause belong to that PC only, so a call
 * for PC B can never use PC A's addresses.
 *
 * <p>Ranking: an endpoint whose subnet holds the phone's own address first, then tailscale (when the
 * tunnel is up), then the rest; link endpoints only on a matching subnet. The top three are probed at
 * once ({@code GET /hello}, 2.5 s) and the first answer whose {@code pc_id} matches wins. The winner is
 * remembered per phone network and re-picked when the network changes or a call fails.
 * Plain Java plus OkHttp types so it can be unit tested.
 */
final class KynthosRoute {
    static final int TOP = 3;
    static final int PROBE_MS = 2500;
    /** An address that failed or answered as another PC is demoted for this long. */
    static final long BAD_MS = 30_000;

    /** What the phone's networks look like right now. */
    static final class Net {
        final List<HomeRoute.Link> links;
        final boolean tailscaleUp;
        /** Wi-Fi name, a subnet when the name is hidden, or "mobile". */
        final String key;

        Net(List<HomeRoute.Link> links, boolean tailscaleUp, String key) {
            this.links = links == null ? new ArrayList<HomeRoute.Link>() : links;
            this.tailscaleUp = tailscaleUp;
            this.key = key == null ? "mobile" : key;
        }
    }

    /** What the picker needs from the device (installed once; tests use fakes). */
    interface Host {
        List<Endpoint> endpoints(String pcId);

        Net net();

        String lastGood(String pcId, String networkKey);

        void setLastGood(String pcId, String networkKey, String endpointKey);
    }

    /** Asks one endpoint who it is; returns the pc_id of the answer ("" when it sent none). */
    interface Prober {
        String probe(Endpoint ep) throws IOException;
    }

    /** Sends a request to one endpoint (the request is already aimed at it). */
    interface Sender {
        Response send(Request request, Endpoint ep) throws IOException;
    }

    private static volatile Host host;
    private static volatile LongSupplier clock = System::currentTimeMillis;
    private static final Map<String, KynthosRoute> ROUTES = new ConcurrentHashMap<>();
    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "kynthos-route-probe");
        t.setDaemon(true);
        return t;
    });

    static void setHost(Host h) {
        host = h;
    }

    static Host currentHost() {
        return host;
    }

    static boolean hasHost() {
        return host != null;
    }

    static void setClockForTest(LongSupplier c) {
        clock = c == null ? System::currentTimeMillis : c;
    }

    static KynthosRoute forPc(String pcId) {
        return ROUTES.computeIfAbsent(pcId == null ? "" : pcId, KynthosRoute::new);
    }

    /** Clears one PC's picked route and pauses (a fresh pairing, or the PC was forgotten). */
    static void reset(String pcId) {
        KynthosRoute r = ROUTES.get(pcId == null ? "" : pcId);
        if (r != null) r.clear();
    }

    static void resetAll() {
        ROUTES.clear();
    }

    final String pcId;
    private Endpoint winner;
    private String winnerNet = "";
    private final Map<String, Long> badUntil = new HashMap<>();
    private long raceFailedAt = -BAD_MS;
    private String raceFailedNet = "";

    private KynthosRoute(String pcId) {
        this.pcId = pcId;
    }

    private synchronized void clear() {
        winner = null;
        winnerNet = "";
        badUntil.clear();
        raceFailedAt = -BAD_MS;
        raceFailedNet = "";
    }

    // ---- Pure rules ----

    /** True when {@code answered} is the PC that {@code expected} names (an absent id on either side matches). */
    static boolean idMatches(String expected, String answered) {
        if (expected == null || expected.isEmpty() || answered == null || answered.isEmpty()) return true;
        return expected.equalsIgnoreCase(answered);
    }

    /**
     * The endpoints worth trying, best first. Without a pinned certificate no TLS endpoint is usable; without
     * the tunnel no tailscale endpoint is; a link endpoint needs a matching subnet. {@code bad} addresses go last.
     */
    static List<Endpoint> rank(List<Endpoint> eps, Net net, boolean hasPin, Set<String> bad) {
        List<Endpoint> matching = new ArrayList<>();
        List<Endpoint> tailscale = new ArrayList<>();
        List<Endpoint> others = new ArrayList<>();
        List<Endpoint> demoted = new ArrayList<>();
        if (eps == null) return matching;
        for (Endpoint e : eps) {
            if (e.tls && !hasPin) continue;
            if (e.isTailscale() && !net.tailscaleUp) continue;
            boolean onSubnet = onPhoneSubnet(e, net);
            if (Endpoint.LINK.equals(e.role) && !onSubnet) continue;
            if (bad != null && bad.contains(e.key())) {
                demoted.add(e);
            } else if (e.isTailscale()) {
                tailscale.add(e);
            } else if (onSubnet) {
                matching.add(e);
            } else {
                others.add(e);
            }
        }
        List<Endpoint> out = new ArrayList<>(matching);
        out.addAll(tailscale);
        out.addAll(others);
        out.addAll(demoted);
        return out;
    }

    static boolean onPhoneSubnet(Endpoint e, Net net) {
        for (HomeRoute.Link l : net.links) {
            if (e.containsDevice(l.ip)) return true;
        }
        return false;
    }

    /**
     * Probes the first {@code TOP} endpoints at once, then the next batch, and returns the first one whose
     * answer carries the expected pc_id; null when none does. Endpoints that fail or answer as another PC are
     * added to {@code failed}.
     */
    static Endpoint race(List<Endpoint> ranked, Prober prober, String expectedPcId, long timeoutMs,
                            Set<String> failed) {
        for (int from = 0; from < ranked.size(); from += TOP) {
            List<Endpoint> batch = ranked.subList(from, Math.min(ranked.size(), from + TOP));
            Endpoint won = raceBatch(batch, prober, expectedPcId, timeoutMs, failed);
            if (won != null) return won;
        }
        return null;
    }

    private static Endpoint raceBatch(List<Endpoint> batch, Prober prober, String expectedPcId, long timeoutMs,
                                         Set<String> failed) {
        CompletionService<Object[]> done = new ExecutorCompletionService<>(POOL);
        List<Future<Object[]>> running = new ArrayList<>();
        for (Endpoint ep : batch) {
            running.add(done.submit(() -> {
                try {
                    String id = prober.probe(ep);
                    if (id == null) log("probe " + ep.key() + " (" + ep.role + "): no answer");
                    return new Object[]{ep, id};
                } catch (IOException | RuntimeException e) {
                    log("probe " + ep.key() + " (" + ep.role + ") failed: " + e);
                    return new Object[]{ep, null};
                }
            }));
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs + 500);
        Endpoint winner = null;
        try {
            for (int i = 0; i < batch.size() && winner == null; i++) {
                long left = deadline - System.nanoTime();
                if (left <= 0) break;
                Future<Object[]> f = done.poll(left, TimeUnit.NANOSECONDS);
                if (f == null) break;
                Object[] r = f.get();
                Endpoint ep = (Endpoint) r[0];
                String answeredId = (String) r[1];
                if (answeredId != null && idMatches(expectedPcId, answeredId)) {
                    winner = ep;
                } else {
                    if (answeredId != null) log("probe " + ep.key() + " answered as another PC: " + answeredId);
                    failed.add(ep.key());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException e) {
            // A probe never throws out of its task; nothing to do.
        }
        for (Future<Object[]> f : running) f.cancel(true);
        if (winner == null) {
            for (Endpoint ep : batch) failed.add(ep.key());
        }
        return winner;
    }

    /** The same request aimed at {@code ep}. */
    static Request retarget(Request req, Endpoint ep) {
        HttpUrl url = req.url().newBuilder().scheme(ep.tls ? "https" : "http").host(ep.ip).port(ep.port).build();
        return req.newBuilder().url(url).build();
    }

    // ---- Per-PC state ----

    private synchronized Set<String> badKeys(long now) {
        Set<String> out = new HashSet<>();
        for (Map.Entry<String, Long> e : badUntil.entrySet()) {
            if (e.getValue() > now) out.add(e.getKey());
        }
        return out;
    }

    /** A call or stream on {@code ep} failed to connect: demote it so the next call re-picks. */
    synchronized void noteFailed(Endpoint ep) {
        badUntil.put(ep.key(), clock.getAsLong() + BAD_MS);
        if (winner != null && winner.sameAddress(ep)) winner = null;
    }

    private synchronized void noteWinner(Net net, Endpoint ep) {
        winner = ep;
        winnerNet = net.key;
        badUntil.remove(ep.key());
        raceFailedAt = -BAD_MS;
        Host h = host;
        if (h != null) h.setLastGood(pcId, net.key, ep.key());
    }

    /** The endpoint to use now without probing: this network's winner or its saved last good address. */
    synchronized Endpoint current(Net net, List<Endpoint> eps, boolean hasPin) {
        long now = clock.getAsLong();
        Set<String> bad = badKeys(now);
        if (winner != null && net.key.equals(winnerNet) && !bad.contains(winner.key())
                && Endpoint.containsAddress(eps, winner)) {
            return winner;
        }
        Host h = host;
        String good = h == null ? "" : h.lastGood(pcId, net.key);
        if (good.isEmpty() || bad.contains(good)) return null;
        for (Endpoint e : rank(eps, net, hasPin, bad)) {
            if (e.key().equals(good)) {
                winner = e;
                winnerNet = net.key;
                return e;
            }
        }
        return null;
    }

    /** Probes the ranked endpoints now and keeps the winner; null when nothing answered as this PC. */
    Endpoint repick(Net net, List<Endpoint> eps, boolean hasPin, String expectedPcId, Prober prober) {
        long now = clock.getAsLong();
        synchronized (this) {
            if (net.key.equals(raceFailedNet) && now - raceFailedAt < BAD_MS) return null;
        }
        List<Endpoint> ranked = rank(eps, net, hasPin, badKeys(now));
        Set<String> failed = new HashSet<>();
        Endpoint won = ranked.isEmpty() ? null : race(ranked, prober, expectedPcId, PROBE_MS, failed);
        log("pc " + pcId + " on " + net.key + ": " + ranked.size() + " of " + (eps == null ? 0 : eps.size())
                + " endpoints ranked (pinned=" + hasPin + "), picked " + (won == null ? "none" : won.key()));
        synchronized (this) {
            long t = clock.getAsLong();
            for (String k : failed) badUntil.put(k, t + BAD_MS);
            if (won == null) {
                raceFailedAt = t;
                raceFailedNet = net.key;
                return null;
            }
            noteWinner(net, won);
            return won;
        }
    }

    /** One log line; never throws (unit tests run without the Android framework). */
    private static void log(String line) {
        try {
            android.util.Log.i("KynthosRoute", line);
        } catch (RuntimeException ignored) {
            // No Android log in a plain JVM test.
        }
    }

    /** A certificate that is not the pinned one reads as one plain sentence that names no address. */
    private static IOException explain(IOException e) {
        return LanRoute.isPinFailure(e) ? new KynthosApi.ApiException(0, LanRoute.LAN_NOT_VERIFIED, LanRoute.REASON_PIN, 0) : e;
    }

    /**
     * Sends {@code req} to this PC's best endpoint. A failure that happened before the PC could have acted
     * (connect or pin failure) re-picks once and repeats on another address; anything else is thrown.
     * {@code used[0]} is set to the endpoint that answered. {@code fallback} (the paired address) is used
     * when no endpoint is known or none answered.
     */
    Response execute(Request req, Endpoint fallback, boolean hasPin, String expectedPcId, Prober prober,
                     Sender sender, Endpoint[] used) throws IOException {
        Host h = host;
        if (h == null) return sender.send(req, fallback);
        Net net = h.net();
        List<Endpoint> eps = h.endpoints(pcId);
        boolean picked = false;
        Endpoint ep = current(net, eps, hasPin);
        if (ep == null) {
            ep = repick(net, eps, hasPin, expectedPcId, prober);
            picked = true;
        }
        if (ep == null) ep = fallback;
        Set<String> tried = new HashSet<>();
        try {
            Response r = sender.send(retarget(req, ep), ep);
            if (used != null) used[0] = ep;
            return r;
        } catch (IOException e) {
            log("call to " + ep.key() + " failed: " + e);
            if (!LanRoute.retrySafe(e)) throw e;
            noteFailed(ep);
            tried.add(ep.key());
            if (!picked) {
                Endpoint next = repick(net, eps, hasPin, expectedPcId, prober);
                if (next != null && !tried.contains(next.key())) {
                    tried.add(next.key());
                    try {
                        return sendOn(req, next, sender, used);
                    } catch (IOException e2) {
                        if (!LanRoute.retrySafe(e2)) throw e2;
                        noteFailed(next);
                    }
                }
            }
            Response r = sweep(req, net, eps, fallback, hasPin, expectedPcId, prober, sender, used, tried);
            if (r != null) return r;
            throw explain(e);
        }
    }

    private Response sendOn(Request req, Endpoint ep, Sender sender, Endpoint[] used) throws IOException {
        Response r = sender.send(retarget(req, ep), ep);
        if (used != null) used[0] = ep;
        return r;
    }

    /**
     * Last resort before "can't reach": every other endpoint of this PC (and the paired address), one after
     * another. Each is asked who it is first, so a call never lands on another PC. Returns null when none works.
     */
    private Response sweep(Request req, Net net, List<Endpoint> eps, Endpoint fallback, boolean hasPin,
                           String expectedPcId, Prober prober, Sender sender, Endpoint[] used,
                           Set<String> tried) throws IOException {
        List<Endpoint> rest = new ArrayList<>(rank(eps, net, hasPin, null));
        if (fallback != null && !Endpoint.containsAddress(rest, fallback)
                && !(fallback.tls && !hasPin)) {
            rest.add(fallback);
        }
        for (Endpoint cand : rest) {
            if (!tried.add(cand.key())) continue;
            String id;
            try {
                id = prober.probe(cand);
            } catch (IOException | RuntimeException ex) {
                log("fallback probe " + cand.key() + " failed: " + ex);
                noteFailed(cand);
                continue;
            }
            if (id == null || !idMatches(expectedPcId, id)) {
                noteFailed(cand);
                continue;
            }
            try {
                Response r = sendOn(req, cand, sender, used);
                noteWinner(net, cand);
                return r;
            } catch (IOException ex) {
                if (!LanRoute.retrySafe(ex)) throw ex;
                noteFailed(cand);
            }
        }
        return null;
    }
}
