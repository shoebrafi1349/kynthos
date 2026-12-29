package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class PcsTest {
    private static final String FP_1 = "11".repeat(32);
    private static final String FP_2 = "22".repeat(32);
    private static final String LAN_FP_1 = "aa".repeat(32);

    private Context c;
    private final List<Runnable> registeredListeners = new ArrayList<>();

    @Before
    public void setUp() {
        c = ApplicationProvider.getApplicationContext();
        KynthosRoute.resetAll();
    }

    @After
    public void tearDown() {
        for (Runnable r : registeredListeners) {
            KynthosPcs.removeListener(r);
        }
        registeredListeners.clear();
        KynthosRoute.resetAll();
    }

    private void track(Runnable r) {
        registeredListeners.add(r);
        KynthosPcs.addListener(r);
    }

    private static KynthosConfig cfg(String id, String name, String host, String token) {
        return new KynthosConfig(host, 47110, token, id, name, "100.64.0.10", FP_1, true);
    }

    // ---------------------------------------------------------------- migration

    @Test
    public void migrationCopiesLegacyRemoteAndWakeAndLeavesOldFilesUntouched() {
        c.getSharedPreferences("kynthos_remote", Context.MODE_PRIVATE).edit()
                .putString("host", "192.168.1.20")
                .putInt("port", 47110)
                .putString("token", "tok-legacy")
                .putString("host_id", "3f9a1c7e5b2d4a60")
                .putString("pc_name", "Gaming PC")
                .putString("alt_host", "100.64.0.11")
                .putString("pin_fp", FP_1)
                .putString("lan_fp", LAN_FP_1)
                .putBoolean("setup_done", true)
                .putBoolean("host_pair_missing", true)
                .commit();
        c.getSharedPreferences("kynthos_wake", Context.MODE_PRIVATE).edit()
                .putString("macs", "AA:BB:CC:DD:EE:01")
                .putString("broadcast", "192.168.1.255")
                .putString("lan_ips", "192.168.1.20")
                .putString("tunnel_ip", "100.64.0.11")
                .putString("pc_can_wake", "true")
                .commit();

        List<KynthosPcs.Pc> pcs = KynthosPcs.list(c);
        assertEquals(1, pcs.size());
        KynthosPcs.Pc pc = pcs.get(0);
        assertEquals("3f9a1c7e5b2d4a60", pc.id);
        assertEquals("Gaming PC", pc.name);
        assertFalse(pc.laptop);
        assertEquals("3f9a1c7e5b2d4a60", KynthosPcs.inUse(c).id);
        assertEquals("3f9a1c7e5b2d4a60", KynthosPcs.defaultId(c));

        // KynthosConfig and KynthosWake now read the per-PC files seamlessly.
        KynthosConfig loaded = KynthosConfig.load(c);
        assertNotNull(loaded);
        assertEquals("192.168.1.20", loaded.host);
        assertEquals("tok-legacy", loaded.token);
        assertEquals("100.64.0.11", loaded.altHost);
        assertEquals(LAN_FP_1, loaded.lanFp);
        assertTrue(KynthosConfig.hostPairMissing(c));
        assertEquals(Collections.singletonList("AA:BB:CC:DD:EE:01"), KynthosWake.savedMacs(c));
        assertEquals("100.64.0.11", KynthosWake.savedTunnel(c));

        // Per-PC SharedPreferences files exist with unchanged keys.
        SharedPreferences perRemote = c.getSharedPreferences("kynthos_remote_3f9a1c7e5b2d4a60", Context.MODE_PRIVATE);
        assertEquals("192.168.1.20", perRemote.getString("host", null));
        assertEquals("tok-legacy", perRemote.getString("token", null));
        SharedPreferences perWake = c.getSharedPreferences("kynthos_wake_3f9a1c7e5b2d4a60", Context.MODE_PRIVATE);
        assertEquals("AA:BB:CC:DD:EE:01", perWake.getString("macs", null));

        // Old single-PC files stay untouched as a backup.
        SharedPreferences oldRemote = c.getSharedPreferences("kynthos_remote", Context.MODE_PRIVATE);
        assertEquals("tok-legacy", oldRemote.getString("token", null));
        SharedPreferences oldWake = c.getSharedPreferences("kynthos_wake", Context.MODE_PRIVATE);
        assertEquals("AA:BB:CC:DD:EE:01", oldWake.getString("macs", null));
    }

    @Test
    public void migrationUsesFallbackNameAndDoesNotRepeatOnceDone() {
        c.getSharedPreferences("kynthos_remote", Context.MODE_PRIVATE).edit()
                .putString("host", "100.64.0.11")
                .putInt("port", 47110)
                .putString("token", "tok-old")
                .commit();

        List<KynthosPcs.Pc> first = KynthosPcs.list(c);
        assertEquals(1, first.size());
        assertEquals("Your PC", first.get(0).name);
        assertNotNull(KynthosConfig.load(c));

        // Forgetting the migrated PC must not resurrect the untouched legacy backup on next read.
        KynthosConfig.forget(c);
        assertTrue(KynthosPcs.list(c).isEmpty());
        assertNull(KynthosPcs.inUse(c));
        assertNull(KynthosConfig.load(c));
        assertEquals("tok-old", c.getSharedPreferences("kynthos_remote", Context.MODE_PRIVATE).getString("token", null));
    }

    // ---------------------------------------------------------------- add, re-pair, switch

    @Test
    public void addSecondPcKeepsFirstAndSeparatesConfigAndWake() {
        KynthosPcs.add(c, cfg("pc1", "Desktop", "192.168.1.10", "tok1"));
        KynthosWake.remember(c, "pc1", Collections.singletonList("AA:BB:CC:DD:EE:01"),
                Collections.singletonList("192.168.1.255"), Collections.singletonList("192.168.1.10"));
        KynthosConfig.setHostPairMissing(c, true);

        KynthosPcs.Pc second = KynthosPcs.add(c, new KynthosConfig("192.168.1.20", 47110, "tok2", "pc2", "Laptop", "", FP_2, true), true);

        List<KynthosPcs.Pc> all = KynthosPcs.list(c);
        assertEquals(2, all.size());
        assertEquals("pc1", all.get(0).id);
        assertEquals("Desktop", all.get(0).name);
        assertFalse(all.get(0).laptop);
        assertEquals("pc2", all.get(1).id);
        assertEquals("Laptop", all.get(1).name);
        assertTrue(all.get(1).laptop);

        // Newly added PC is in use, while the first PC remains default.
        assertEquals("pc2", second.id);
        assertEquals("pc2", KynthosPcs.inUse(c).id);
        assertEquals("pc1", KynthosPcs.defaultId(c));
        assertEquals("tok2", KynthosConfig.load(c).token);
        assertFalse(KynthosConfig.hostPairMissing(c));
        assertTrue(KynthosWake.savedMacs(c).isEmpty());

        // Switching back to pc1 sees pc1's config and wake data intact.
        assertTrue(KynthosPcs.use(c, "pc1"));
        assertEquals("tok1", KynthosConfig.load(c).token);
        assertTrue(KynthosConfig.hostPairMissing(c));
        assertEquals(Collections.singletonList("AA:BB:CC:DD:EE:01"), KynthosWake.savedMacs(c));
    }

    @Test
    public void rePairSameHostIdReplacesOnlyThatPc() {
        KynthosPcs.add(c, cfg("pc1", "Desktop", "192.168.1.10", "tok1"));
        KynthosWake.remember(c, "pc1", Collections.singletonList("AA:BB:CC:DD:EE:01"), null, null);
        KynthosConfig.saveLanFp(c, KynthosConfig.load(c), LAN_FP_1);
        KynthosPcs.add(c, cfg("pc2", "Laptop", "192.168.1.20", "tok2"), true);
        KynthosWake.remember(c, "pc2", Collections.singletonList("AA:BB:CC:DD:EE:02"), null, null);

        // Re-pair pc1 with new address and token.
        KynthosPcs.add(c, cfg("pc1", "Desktop New", "192.168.1.99", "tok1-new"));

        List<KynthosPcs.Pc> all = KynthosPcs.list(c);
        assertEquals(2, all.size());
        assertEquals("pc1", all.get(0).id);
        assertEquals("Desktop New", all.get(0).name);
        assertEquals("192.168.1.99", KynthosConfig.load(c).host);
        assertEquals("tok1-new", KynthosConfig.load(c).token);
        assertEquals("", KynthosConfig.load(c).lanFp);
        assertTrue(KynthosWake.savedMacs(c).isEmpty());

        // pc2's config, laptop flag and wake data are completely untouched.
        assertTrue(KynthosPcs.use(c, "pc2"));
        assertEquals("tok2", KynthosConfig.load(c).token);
        assertTrue(KynthosPcs.inUse(c).laptop);
        assertEquals(Collections.singletonList("AA:BB:CC:DD:EE:02"), KynthosWake.savedMacs(c));
    }

    // ---------------------------------------------------------------- forget and fallback

    @Test
    public void forgetInUseFallsBackToDefaultAndForgetsOnlyThatPc() {
        KynthosPcs.add(c, cfg("pc1", "One", "192.168.1.1", "tok1"));
        KynthosPcs.add(c, cfg("pc2", "Two", "192.168.1.2", "tok2"));
        KynthosPcs.add(c, cfg("pc3", "Three", "192.168.1.3", "tok3"));
        assertTrue(KynthosPcs.setDefault(c, "pc2"));
        assertTrue(KynthosPcs.use(c, "pc3"));
        KynthosWake.remember(c, "pc3", Collections.singletonList("AA:BB:CC:DD:EE:03"), null, null);

        // Confirmed unpair on the in-use PC (pc3) via KynthosConfig.forget.
        KynthosConfig.forget(c);

        List<KynthosPcs.Pc> remaining = KynthosPcs.list(c);
        assertEquals(2, remaining.size());
        assertEquals("pc1", remaining.get(0).id);
        assertEquals("pc2", remaining.get(1).id);
        assertEquals("pc2", KynthosPcs.inUse(c).id);
        assertEquals("tok2", KynthosConfig.load(c).token);
        assertTrue(c.getSharedPreferences("kynthos_remote_pc3", Context.MODE_PRIVATE).getAll().isEmpty());
        assertTrue(c.getSharedPreferences("kynthos_wake_pc3", Context.MODE_PRIVATE).getAll().isEmpty());
    }

    @Test
    public void useByDefaultAlsoSwitchesToThatPc() {
        KynthosPcs.add(c, cfg("pc1", "One", "192.168.1.1", "tok1"));
        KynthosPcs.add(c, cfg("pc2", "Two", "192.168.1.2", "tok2"));
        assertTrue(KynthosPcs.use(c, "pc1"));
        KynthosPcs.setAllPcs(c, true);

        assertTrue(KynthosPcs.useByDefault(c, "pc2"));

        assertEquals("pc2", KynthosPcs.defaultId(c));
        assertEquals("pc2", KynthosPcs.inUseId(c));
        assertFalse(KynthosPcs.allPcs(c));
    }

    @Test
    public void forgetDefaultFallsBackToFirstRemaining() {
        KynthosPcs.add(c, cfg("pc1", "One", "192.168.1.1", "tok1"));
        KynthosPcs.add(c, cfg("pc2", "Two", "192.168.1.2", "tok2"));
        assertTrue(KynthosPcs.use(c, "pc1"));

        assertTrue(KynthosPcs.forget(c, "pc1"));
        assertEquals(1, KynthosPcs.list(c).size());
        assertEquals("pc2", KynthosPcs.inUse(c).id);
        assertEquals("pc2", KynthosPcs.defaultId(c));
    }

    // ---------------------------------------------------------------- rename, laptop, listeners

    @Test
    public void renameAndSetLaptopUpdatePcMetadataAndConfig() {
        KynthosPcs.add(c, cfg("pc1", "Old Name", "192.168.1.1", "tok1"));

        assertTrue(KynthosPcs.rename(c, "pc1", "  My Rig  "));
        assertEquals("My Rig", KynthosPcs.inUse(c).name);
        assertEquals("My Rig", KynthosConfig.load(c).name);
        assertFalse(KynthosPcs.rename(c, "pc1", "   "));
        assertEquals("My Rig", KynthosPcs.inUse(c).name);

        assertTrue(KynthosPcs.setLaptop(c, "pc1", true));
        assertTrue(KynthosPcs.inUse(c).laptop);
        assertTrue(KynthosPcs.setLaptop(c, "pc1", false));
        assertFalse(KynthosPcs.inUse(c).laptop);
    }

    @Test
    public void switchFiresListenerOnlyWhenInUseActuallyChanges() {
        AtomicInteger calls = new AtomicInteger();
        track(calls::incrementAndGet);

        KynthosPcs.add(c, cfg("pc1", "One", "192.168.1.1", "tok1"));
        assertEquals(1, calls.get());
        KynthosPcs.add(c, cfg("pc2", "Two", "192.168.1.2", "tok2"));
        assertEquals(2, calls.get());

        // Switching to the already in-use PC does not fire.
        assertTrue(KynthosPcs.use(c, "pc2"));
        assertEquals(2, calls.get());

        // Unknown id returns false and does not fire.
        assertFalse(KynthosPcs.use(c, "unknown"));
        assertEquals(2, calls.get());

        // Switching to pc1 fires.
        assertTrue(KynthosPcs.use(c, "pc1"));
        assertEquals(3, calls.get());
        assertEquals("pc1", KynthosPcs.inUse(c).id);

        // Removing listener stops notifications.
        KynthosPcs.removeListener(registeredListeners.get(0));
        assertTrue(KynthosPcs.use(c, "pc2"));
        assertEquals(3, calls.get());
    }

    @Test
    public void configSaveUpdatesInUseWithoutClobberingOtherPcs() {
        KynthosPcs.add(c, new KynthosConfig("192.168.1.1", 47110, "tok1", "pc1", "One", "", FP_1, false));
        KynthosPcs.add(c, new KynthosConfig("192.168.1.2", 47110, "tok2", "pc2", "Two", "", FP_2, true));
        assertTrue(KynthosPcs.use(c, "pc1"));

        KynthosConfig loaded = KynthosConfig.load(c);
        assertNotNull(loaded);
        assertFalse(loaded.setupDone);
        loaded.withSetupDone().save(c);

        assertTrue(KynthosConfig.load(c).setupDone);
        assertEquals(Arrays.asList("pc1", "pc2"), Arrays.asList(KynthosPcs.list(c).get(0).id, KynthosPcs.list(c).get(1).id));
    }
}
