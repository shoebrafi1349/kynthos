package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class TvSweepTest {
    private static HomeRoute.Link link(String ip, int prefix) {
        return new HomeRoute.Link(ip, prefix);
    }

    @Test
    public void asksTheWholeHomeNetworkButNotThePhoneItself() {
        List<String> l = TvSweep.candidates(Arrays.asList(link("192.168.1.24", 24)));
        assertEquals(253, l.size());
        assertTrue(l.contains("192.168.1.17"));
        assertFalse(l.contains("192.168.1.24"));
        assertFalse(l.contains("192.168.1.255"));
    }

    @Test
    public void aLargeNetworkIsCutToTheAddressesAroundThePhone() {
        assertEquals(253, TvSweep.candidates(Arrays.asList(link("10.0.5.9", 8))).size());
    }

    @Test
    public void aSmallNetworkStaysSmall() {
        // .3 is that network's broadcast address: nothing answers there, so asking it is harmless.
        assertEquals(Arrays.asList("10.10.10.1", "10.10.10.3"), TvSweep.candidates(Arrays.asList(link("10.10.10.2", 30))));
    }

    @Test
    public void publicAndAwayNetworksAreNeverAsked() {
        assertTrue(TvSweep.candidates(Arrays.asList(link("100.64.0.39", 32), link("8.8.8.8", 24), link("169.254.1.2", 16))).isEmpty());
        assertTrue(TvSweep.candidates(null).isEmpty());
    }

    @Test
    public void atMostTwoNetworks() {
        List<HomeRoute.Link> links = Arrays.asList(link("192.168.1.2", 24), link("192.168.2.2", 24), link("192.168.3.2", 24));
        assertEquals(506, TvSweep.candidates(links).size());
    }

    @Test
    public void sweptTvsKeepTheAnnouncedNameAndTwoNamelessOnesBothStay() {
        List<TvFinder.Tv> l = TvFinder.merge(new ArrayList<>(), new TvFinder.Tv("Bedroom", "192.168.1.17"));
        assertSame(l, TvFinder.addSwept(l, new TvFinder.Tv("Android TV", "192.168.1.17")));
        l = TvFinder.addSwept(l, new TvFinder.Tv("Android TV", "192.168.1.18"));
        l = TvFinder.addSwept(l, new TvFinder.Tv("Android TV", "192.168.1.19"));
        assertEquals(3, l.size());
    }

    @Test
    public void readsTheTvsName() {
        assertEquals("Living room", TvName.parse("{\"name\":\" Living room \"}"));
        assertEquals("", TvName.parse("{}"));
        assertEquals("", TvName.parse("nonsense"));
        assertEquals(40, TvName.parse("{\"name\":\"" + new String(new char[90]).replace('\0', 'x') + "\"}").length());
    }

    @Test
    public void theKeypadTakesOnlyCodeCharacters() {
        assertEquals("7C", CodePad.add("7", "C"));
        assertEquals("7", CodePad.add("7", "G"));
        assertEquals("7C4A2E", CodePad.add("7C4A2E", "1"));
        assertEquals("7", CodePad.delete("7C"));
        assertEquals("", CodePad.delete(""));
        assertTrue(CodePad.isFull("7C4A2E"));
    }
}
