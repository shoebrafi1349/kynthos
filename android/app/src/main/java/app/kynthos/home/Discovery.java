package app.kynthos.home;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds Kynthos PCs on the same Wi-Fi: DNS-SD {@code _kynthos._tcp} through the system's NsdManager,
 * plus a UDP broadcast fallback (ask {@code KYNTHOS?} on port 47111, the PC answers with its
 * {@code /hello} JSON) for routers that drop multicast. Results are merged and deduped by the PC's
 * id and delivered on the main thread.
 */
final class Discovery {
    interface Listener {
        /** The whole list of PCs seen so far, in the order first seen. */
        void onChanged(List<KynthosPcInfo> pcs);
    }

    static final int BEACON_PORT = 47111;
    private static final String BEACON_ASK = "KYNTHOS?";
    private static final int BEACON_EVERY_MS = 3000;

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<NsdServiceInfo> toResolve = new ArrayDeque<>();
    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private boolean resolving;
    private volatile boolean running;
    /** Bumped on every start, so a beacon thread from before a restart ends itself. */
    private volatile int generation;
    private Thread beacon;
    private DatagramSocket beaconSocket;
    private List<KynthosPcInfo> pcs = new ArrayList<>();

    Discovery(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    void start() {
        if (running) return;
        running = true;
        generation++;
        startNsd();
        startBeacon();
    }

    void stop() {
        running = false;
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
        DatagramSocket s = beaconSocket;
        if (s != null) s.close();
    }

    /** Adds a PC found by the beacon or the DNS-SD lookup. Main thread. */
    private void add(KynthosPcInfo pc) {
        feedEndpoints(pc);
        pcs = KynthosPcInfo.merge(pcs, pc);
        listener.onChanged(new ArrayList<>(pcs));
    }

    /**
     * A paired PC seen on the network gives its address to that PC's saved endpoints (matched by its id,
     * never to another PC). The route picker still checks the answer's pc_id before using it.
     */
    private void feedEndpoints(KynthosPcInfo pc) {
        if (pc.hostId.isEmpty()) return;
        String pcId = KynthosPcs.sanitizeId(pc.hostId);
        if (KynthosPcs.find(context, pcId) == null) return;
        EndpointStore.addDiscovered(context, pcId, Endpoint.of(pc.ip, pc.port, null, 0, null));
    }

    // ---------------------------------------------------------------- DNS-SD

    private void startNsd() {
        nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) return;
        discovery = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String type, int code) {
                // The beacon still runs; the screen keeps offering "I can't see my PC".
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
                // A PC that went to sleep stays listed until the screen is reopened: the
                // person may be about to wake it, and a flickering list is worse.
            }
        };
        try {
            nsd.discoverServices(KynthosPcInfo.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (RuntimeException e) {
            discovery = null;
        }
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
        KynthosPcInfo pc = KynthosPcInfo.fromTxt(info.getServiceName(), host.getHostAddress(), info.getPort(), txtOf(info));
        if (pc != null) add(pc);
    }

    private static Map<String, String> txtOf(NsdServiceInfo info) {
        Map<String, String> txt = new HashMap<>();
        Map<String, byte[]> raw = info.getAttributes();
        if (raw != null) {
            for (Map.Entry<String, byte[]> e : raw.entrySet()) {
                txt.put(e.getKey(), e.getValue() == null ? "" : new String(e.getValue(), StandardCharsets.UTF_8));
            }
        }
        return txt;
    }

    // ---------------------------------------------------------------- UDP beacon

    private void startBeacon() {
        final int mine = generation;
        beacon = new Thread(() -> {
            try (DatagramSocket socket = new DatagramSocket()) {
                beaconSocket = socket;
                socket.setBroadcast(true);
                socket.setSoTimeout(500);
                long nextAsk = 0;
                byte[] ask = BEACON_ASK.getBytes(StandardCharsets.UTF_8);
                byte[] buf = new byte[2048];
                while (running && mine == generation) {
                    long now = System.currentTimeMillis();
                    if (now >= nextAsk) {
                        nextAsk = now + BEACON_EVERY_MS;
                        socket.send(new DatagramPacket(ask, ask.length, InetAddress.getByName("255.255.255.255"), BEACON_PORT));
                    }
                    try {
                        DatagramPacket reply = new DatagramPacket(buf, buf.length);
                        socket.receive(reply);
                        String json = new String(reply.getData(), 0, reply.getLength(), StandardCharsets.UTF_8);
                        KynthosPcInfo pc = KynthosApi.Hello.parse(json, reply.getAddress().getHostAddress());
                        if (pc != null) main.post(() -> {
                            if (running && mine == generation) add(pc);
                        });
                    } catch (SocketTimeoutException ignored) {
                        // Nothing yet; ask again on the next round.
                    }
                }
            } catch (Exception e) {
                // Broadcast not allowed on this network: DNS-SD and the typed address remain.
            } finally {
                beaconSocket = null;
            }
        }, "kynthos-beacon");
        beacon.setDaemon(true);
        beacon.start();
    }
}
