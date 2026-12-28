package app.kynthos.home;

import java.util.function.Supplier;

import javax.net.SocketFactory;

/**
 * Keeps the tunnel network's socket factory while the tunnel network stays the same. Each
 * {@code Network.getSocketFactory()} gives a new instance and OkHttp's connection pool matches
 * connections on the factory, so a fresh one per call would never reuse a connection. One entry only:
 * when the network (by its handle) changes, or goes away, the old factory is dropped. Plain Java.
 */
final class SocketCache {
    private long handle;
    private SocketFactory factory;

    /** The factory for the network with this handle, made by {@code create} the first time. */
    synchronized SocketFactory forNetwork(long networkHandle, Supplier<SocketFactory> create) {
        if (factory == null || handle != networkHandle) {
            factory = create.get();
            handle = networkHandle;
        }
        return factory;
    }

    /** The tunnel network is gone: nothing may be reused. */
    synchronized void clear() {
        factory = null;
    }
}
