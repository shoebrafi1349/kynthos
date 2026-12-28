package app.kynthos.home;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Round 130: finds an Android TV without its announcement, which some routers and phones drop. Every address of the
 * phone's own home network is asked whether both of the TV remote's ports are open; nothing is sent to them, so
 * nothing shows on a TV. The round is repeated, because one lost Wi-Fi packet hides a TV that
 * has just woken. Only private home networks are looked at, 254 addresses of each at most.
 */
final class TvSweep {
    interface Found {
        /** A TV answered at {@code host}. Runs on a background thread. */
        void at(String host);
    }

    private static final int CONNECT_MS = 1200;
    private static final int THREADS = 96;
    /** About a minute on one network: long enough for a TV that is still starting. */
    private static final int ROUNDS = 15;
    private static final int MAX_NETWORKS = 2;

    private volatile boolean stopped;
    private ExecutorService pool;

    /** The addresses to ask: the /24 around each of the phone's private addresses, nearest networks first. Pure. */
    static List<String> candidates(List<HomeRoute.Link> links) {
        Set<String> out = new LinkedHashSet<>();
        Set<String> own = new LinkedHashSet<>();
        Set<String> networks = new LinkedHashSet<>();
        if (links == null) return new ArrayList<>();
        for (HomeRoute.Link link : links) {
            int[] n = KynthosAddress.ipv4(link.ip);
            if (n == null || !isPrivate(n)) continue;
            own.add(link.ip);
            String net = n[0] + "." + n[1] + "." + n[2] + ".";
            if (networks.size() >= MAX_NETWORKS || !networks.add(net)) continue;
            for (int i = 1; i < 255; i++) {
                String ip = net + i;
                if (link.prefix <= 24 || KynthosWake.sameSubnet(link.ip, link.prefix, ip)) out.add(ip);
            }
        }
        out.removeAll(own);
        return new ArrayList<>(out);
    }

    private static boolean isPrivate(int[] n) {
        return n[0] == 10 || (n[0] == 172 && n[1] >= 16 && n[1] <= 31) || (n[0] == 192 && n[1] == 168);
    }

    void start(List<String> hosts, Found found) {
        if (hosts.isEmpty()) return;
        pool = Executors.newFixedThreadPool(Math.min(THREADS, hosts.size()), r -> {
            Thread t = new Thread(r, "kynthos-tv-sweep");
            t.setDaemon(true);
            return t;
        });
        Set<String> seen = ConcurrentHashMap.newKeySet();
        for (int round = 0; round < ROUNDS; round++) {
            for (String host : hosts) {
                pool.execute(() -> {
                    if (stopped || seen.contains(host)) return;
                    if (!open(host, GoogleRemotePairing.PORT) || !open(host, GoogleRemoteLink.PORT)) return;
                    if (!stopped && seen.add(host)) found.at(host);
                });
            }
        }
        pool.shutdown();
    }

    void stop() {
        stopped = true;
        if (pool != null) pool.shutdownNow();
    }

    private static boolean open(String host, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), CONNECT_MS);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
