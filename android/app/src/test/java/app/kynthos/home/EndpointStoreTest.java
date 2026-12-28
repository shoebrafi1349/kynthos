package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.List;

@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class EndpointStoreTest {
    private static final String FP = "11".repeat(32);
    private Context c;

    @Before
    public void setUp() {
        c = ApplicationProvider.getApplicationContext();
        KynthosRoute.resetAll();
    }

    private static List<Endpoint> eps(String compact) {
        return Endpoint.parseCompact(compact);
    }

    @Test
    public void oldSavedAddressesAreMigratedOnce() {
        KynthosPcs.add(c, new KynthosConfig("192.168.1.101", 47110, "tok", "pc1", "Desk", "100.64.0.20", FP, true));
        c.getSharedPreferences(KynthosPcs.wakePrefsName("pc1"), Context.MODE_PRIVATE).edit()
                .putString("lan_ips", "192.168.1.101,192.168.137.1").putString("tunnel_ip", "100.64.0.20").apply();
        List<Endpoint> l = EndpointStore.load(c, "pc1");
        assertEquals(3, l.size());
        assertEquals("home", l.get(0).role);
        assertEquals("tailscale", l.get(1).role);
        assertEquals("hotspot", l.get(2).role);
        // A second load never re-runs the migration over newer data.
        EndpointStore.save(c, "pc1", eps("192.168.1.101:47110:home"));
        assertEquals(1, EndpointStore.load(c, "pc1").size());
    }

    @Test
    public void twoPcsKeepSeparateEndpoints() {
        KynthosPcs.add(c, new KynthosConfig("192.168.1.101", 47110, "t1", "pc1", "A", "", FP, true));
        KynthosPcs.add(c, new KynthosConfig("192.168.1.50", 47110, "t2", "pc2", "B", "", FP, true));
        assertEquals("192.168.1.101", EndpointStore.load(c, "pc1").get(0).ip);
        assertEquals("192.168.1.50", EndpointStore.load(c, "pc2").get(0).ip);
        EndpointStore.remember(c, "pc2", "pc2", "pc2", eps("192.168.137.1:47110:hotspot"), "desktop", null);
        assertEquals(1, EndpointStore.load(c, "pc1").size());
        assertEquals("desktop", EndpointStore.kind(c, "pc2"));
        assertEquals("", EndpointStore.kind(c, "pc1"));
    }

    @Test
    public void anAnswerFromAnotherPcIsIgnored() {
        KynthosPcs.add(c, new KynthosConfig("192.168.1.101", 47110, "t1", "pc1", "A", "", FP, true));
        boolean kept = EndpointStore.remember(c, "pc1", "pc1", "pcZ", eps("192.168.1.77:47110:home"), "laptop", null);
        assertFalse(kept);
        assertEquals("192.168.1.101", EndpointStore.load(c, "pc1").get(0).ip);
        assertEquals("", EndpointStore.kind(c, "pc1"));
    }

    @Test
    public void aSavedTailscaleAddressSurvivesAnAnswerWithoutOne() {
        KynthosPcs.add(c, new KynthosConfig("100.64.0.20", 47110, "t1", "pc1", "A", "", FP, true));
        EndpointStore.remember(c, "pc1", "pc1", "pc1", eps("192.168.1.101:47110:home"), "", null);
        List<Endpoint> l = EndpointStore.load(c, "pc1");
        assertEquals(2, l.size());
        assertTrue(l.get(1).isTailscale());
    }

    @Test
    public void forgettingAPcClearsItsEndpoints() {
        KynthosPcs.add(c, new KynthosConfig("192.168.1.101", 47110, "t1", "pc1", "A", "", FP, true));
        EndpointStore.setLastGood(c, "pc1", "ssid:x", "192.168.1.101:47110");
        KynthosPcs.forget(c, "pc1");
        assertEquals("", EndpointStore.lastGood(c, "pc1", "ssid:x"));
    }

    @Test
    public void wakeUsesOnlyHomeAdapters() {
        EndpointStore.Adapter home = adapter("AA:BB:CC:DD:EE:01", "home", "192.168.1.255");
        EndpointStore.Adapter link = adapter("AA:BB:CC:DD:EE:02", "link", "10.10.10.255");
        List<String> macs = KynthosWake.homeMacs(java.util.Arrays.asList(home, link), Collections.singletonList("old"));
        assertEquals(Collections.singletonList("AA:BB:CC:DD:EE:01"), macs);
        assertEquals(Collections.singletonList("192.168.1.255"),
                KynthosWake.homeBroadcasts(java.util.Arrays.asList(home, link)));
        // A PC that names no roles keeps the old lists.
        assertEquals(Collections.singletonList("old"), KynthosWake.homeMacs(null, Collections.singletonList("old")));
    }

    @Test
    public void wakeDataIsWrittenToTheNamedPcOnly() {
        KynthosPcs.add(c, new KynthosConfig("192.168.1.101", 47110, "t1", "pc1", "A", "", FP, true));
        KynthosPcs.add(c, new KynthosConfig("192.168.1.50", 47110, "t2", "pc2", "B", "", FP, true)); // pc2 is in use now
        KynthosWake.remember(c, "pc1", Collections.singletonList("AA:BB:CC:DD:EE:01"), null, null);
        KynthosWake.rememberTunnel(c, "pc1", "100.64.0.20");
        assertEquals(1, KynthosWake.savedMacsFor(c, "pc1").size());
        assertTrue(KynthosWake.savedMacsFor(c, "pc2").isEmpty());
        assertEquals(null, KynthosWake.savedTunnelFor(c, "pc2"));
    }

    private static EndpointStore.Adapter adapter(String mac, String role, String broadcast) {
        EndpointStore.Adapter a = new EndpointStore.Adapter();
        a.mac = mac;
        a.role = role;
        a.broadcast = broadcast;
        return a;
    }

    @Test
    public void unknownHomeNetworkIsNotHome() {
        assertEquals(StreamProfile.Home.UNKNOWN, StreamProfile.decide(false, false, true));
        assertEquals(StreamProfile.Home.AWAY, StreamProfile.decide(false, false, false));
        assertEquals(StreamProfile.Home.AWAY, StreamProfile.decide(true, false, true));
        assertEquals(StreamProfile.Home.HOME, StreamProfile.decide(true, true, true));
    }

    @Test
    public void addingAPcKeepingInUseNeverFiresTheListener() {
        KynthosPcs.add(c, new KynthosConfig("192.168.1.101", 47110, "t1", "pc1", "A", "", FP, true));
        int[] fired = {0};
        Runnable l = () -> fired[0]++;
        KynthosPcs.addListener(l);
        try {
            AddPcHelper.saveAddedPairing(c, new KynthosConfig("192.168.1.50", 47110, "t2", "pc2", "B", "", FP, false));
        } finally {
            KynthosPcs.removeListener(l);
        }
        assertEquals(0, fired[0]);
        assertEquals("pc1", KynthosPcs.inUseId(c));
    }
}
