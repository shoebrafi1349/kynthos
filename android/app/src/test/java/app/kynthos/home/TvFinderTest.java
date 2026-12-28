package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class TvFinderTest {
    private static List<TvFinder.Tv> none() {
        return new ArrayList<>();
    }

    @Test
    public void blankNamesBecomeAndroidTv() {
        assertEquals("Living Room TV", TvFinder.cleanName("  Living Room TV "));
        assertEquals("Android TV", TvFinder.cleanName(""));
        assertEquals("Android TV", TvFinder.cleanName(null));
    }

    @Test
    public void onlyIpv4AddressesAreUsable() {
        assertTrue(TvFinder.usableHost("192.168.1.111"));
        assertFalse(TvFinder.usableHost("fe80::1"));
        assertFalse(TvFinder.usableHost(""));
        assertFalse(TvFinder.usableHost(null));
    }

    @Test
    public void mergeAddsNewTvsInOrder() {
        List<TvFinder.Tv> l = TvFinder.merge(none(), new TvFinder.Tv("A", "192.168.1.10"));
        l = TvFinder.merge(l, new TvFinder.Tv("B", "192.168.1.11"));
        assertEquals(2, l.size());
        assertEquals("A", l.get(0).name);
        assertEquals("B", l.get(1).name);
    }

    @Test
    public void sameAddressOrSameNameReplacesInPlace() {
        List<TvFinder.Tv> l = TvFinder.merge(none(), new TvFinder.Tv("A", "192.168.1.10"));
        l = TvFinder.merge(l, new TvFinder.Tv("A renamed", "192.168.1.10"));
        assertEquals(1, l.size());
        assertEquals("A renamed", l.get(0).name);
        l = TvFinder.merge(l, new TvFinder.Tv("A renamed", "192.168.1.55"));
        assertEquals(1, l.size());
        assertEquals("192.168.1.55", l.get(0).host);
    }

    @Test
    public void unusableAddressesLeaveTheListAlone() {
        List<TvFinder.Tv> l = none();
        assertSame(l, TvFinder.merge(l, new TvFinder.Tv("A", "fe80::1")));
        assertSame(l, TvFinder.merge(l, null));
    }
}
