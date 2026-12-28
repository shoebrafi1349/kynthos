package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import javax.net.SocketFactory;

public class SocketCacheTest {
    @Test
    public void theSameNetworkReusesOneFactory() {
        SocketCache cache = new SocketCache();
        AtomicInteger made = new AtomicInteger();
        SocketFactory a = cache.forNetwork(7, () -> { made.incrementAndGet(); return SocketFactory.getDefault(); });
        SocketFactory b = cache.forNetwork(7, () -> { made.incrementAndGet(); return SocketFactory.getDefault(); });
        assertSame(a, b);
        assertEquals(1, made.get());
    }

    @Test
    public void aDifferentNetworkGetsANewFactory() {
        SocketCache cache = new SocketCache();
        SocketFactory first = new Marker();
        SocketFactory a = cache.forNetwork(7, () -> first);
        SocketFactory b = cache.forNetwork(8, Marker::new);
        assertNotSame(a, b);
    }

    @Test
    public void clearingDropsTheEntry() {
        SocketCache cache = new SocketCache();
        SocketFactory a = cache.forNetwork(7, Marker::new);
        cache.clear();
        assertNotSame(a, cache.forNetwork(7, Marker::new));
    }

    /** A distinct instance each time (SocketFactory.getDefault() returns one shared object). */
    private static final class Marker extends SocketFactory {
        @Override public java.net.Socket createSocket() { return null; }
        @Override public java.net.Socket createSocket(String h, int p) { return null; }
        @Override public java.net.Socket createSocket(String h, int p, java.net.InetAddress l, int lp) { return null; }
        @Override public java.net.Socket createSocket(java.net.InetAddress h, int p) { return null; }
        @Override public java.net.Socket createSocket(java.net.InetAddress h, int p, java.net.InetAddress l, int lp) { return null; }
    }
}
