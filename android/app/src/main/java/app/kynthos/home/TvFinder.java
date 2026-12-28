package app.kynthos.home;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finds Android TVs on the same Wi-Fi: DNS-SD {@code _androidtvremote2._tcp}, which the Android TV Remote service v2
 * advertises, through the system's NsdManager. Results are deduped by address and delivered on the main thread.
 * The list parsing is pure (unit tested); the discovery itself needs a device.
 */
final class TvFinder {
    static final String SERVICE_TYPE = "_androidtvremote2._tcp";

    /** A TV that answered: a name to show and the address to pair with. */
    static final class Tv {
        final String name;
        final String host;

        Tv(String name, String host) {
            this.name = name;
            this.host = host;
        }
    }

    interface Listener {
        /** The whole list of TVs seen so far, in the order first seen. */
        void onChanged(List<Tv> tvs);
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<NsdServiceInfo> toResolve = new ArrayDeque<>();
    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private boolean resolving;
    private TvSweep sweep;
    private volatile boolean running;
    private List<Tv> tvs = new ArrayList<>();

    TvFinder(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    // ---------------------------------------------------------------- Pure parts

    /** The name to show: the service name trimmed, or "Android TV" when it is blank. */
    static String cleanName(String serviceName) {
        String n = serviceName == null ? "" : serviceName.trim();
        return n.isEmpty() ? "Android TV" : n;
    }

    /** True for a plain IPv4 address; an IPv6 one (a link-local scope breaks the pairing socket) never counts. */
    static boolean usableHost(String host) {
        return KynthosWake.isIpv4(host);
    }

    /**
     * The list with {@code found} added. A TV already listed at the same address keeps its place and takes the new
     * name; a TV whose name is already listed at a new address (the router gave it another one) replaces it.
     */
    static List<Tv> merge(List<Tv> current, Tv found) {
        if (found == null || !usableHost(found.host)) return current;
        List<Tv> out = new ArrayList<>(current);
        for (int i = 0; i < out.size(); i++) {
            Tv t = out.get(i);
            if (t.host.equals(found.host) || t.name.equals(found.name)) {
                out.set(i, found);
                return Collections.unmodifiableList(out);
            }
        }
        out.add(found);
        return Collections.unmodifiableList(out);
    }

    /** The list with a TV found by its ports added; a TV already listed at that address keeps its place and name. */
    static List<Tv> addSwept(List<Tv> current, Tv found) {
        if (found == null || !usableHost(found.host)) return current;
        for (Tv t : current) if (t.host.equals(found.host)) return current;
        List<Tv> out = new ArrayList<>(current);
        out.add(found);
        return Collections.unmodifiableList(out);
    }

    // ---------------------------------------------------------------- Discovery

    void start() {
        if (running) return;
        running = true;
        startSweep();
        nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) return;
        discovery = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String type, int code) {
                // The sheet keeps offering "Type its address".
            }

            @Override
            public void onStopDiscoveryFailed(String type, int code) {
            }

            @Override
            public void onDiscoveryStarted(String type) {
            }

            @Override
            public void onDiscoveryStopped(String type) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo info) {
                main.post(() -> {
                    if (!running) return;
                    toResolve.add(info);
                    resolveNext();
                });
            }

            @Override
            public void onServiceLost(NsdServiceInfo info) {
                // A TV that went to standby stays listed: a flickering list is worse.
            }
        };
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (RuntimeException e) {
            discovery = null;
        }
    }

    /** Round 130: the announcement alone found nothing on some phones, so the home network is asked as well. */
    private void startSweep() {
        sweep = new TvSweep();
        sweep.start(TvSweep.candidates(HomeRoute.deviceLinks(context)), host -> {
            Tv tv = new Tv(cleanName(TvName.ask(host)), host);
            main.post(() -> {
                if (running) publish(addSwept(tvs, tv));
            });
        });
    }

    void stop() {
        running = false;
        if (sweep != null) sweep.stop();
        if (nsd != null && discovery != null) {
            try {
                nsd.stopServiceDiscovery(discovery);
            } catch (RuntimeException ignored) {
                // Already stopped.
            }
        }
        discovery = null;
        main.removeCallbacksAndMessages(null);
        toResolve.clear();
        resolving = false;
    }

    /** NsdManager resolves one service at a time, so they are queued. Main thread. */
    @SuppressWarnings("deprecation")
    private void resolveNext() {
        if (resolving || toResolve.isEmpty() || nsd == null) return;
        resolving = true;
        NsdServiceInfo next = toResolve.poll();
        try {
            nsd.resolveService(next, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo info, int code) {
                    main.post(() -> {
                        resolving = false;
                        resolveNext();
                    });
                }

                @Override
                public void onServiceResolved(NsdServiceInfo info) {
                    main.post(() -> {
                        resolving = false;
                        if (running) handleResolved(info);
                        resolveNext();
                    });
                }
            });
        } catch (RuntimeException e) {
            resolving = false;
        }
    }

    private void handleResolved(NsdServiceInfo info) {
        InetAddress host = info.getHost();
        if (!(host instanceof Inet4Address)) return;
        publish(merge(tvs, new Tv(cleanName(info.getServiceName()), host.getHostAddress())));
    }

    private void publish(List<Tv> next) {
        if (next == tvs) return;
        tvs = next;
        listener.onChanged(new ArrayList<>(tvs));
    }
}
