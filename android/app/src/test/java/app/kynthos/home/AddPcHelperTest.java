package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;

@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class AddPcHelperTest {
    private static final String FP_1 = "11".repeat(32);
    private static final String FP_2 = "22".repeat(32);

    private Context c;

    @Before
    public void setUp() {
        c = ApplicationProvider.getApplicationContext();
    }

    @Test
    public void saveAddedPairingKeepsExistingPcsAndPreservesInUse() {
        KynthosPcs.add(c, new KynthosConfig("192.168.1.10", 47110, "tok1", "pc1", "Living Room", "", FP_1, true));
        assertEquals("pc1", KynthosPcs.inUseId(c));

        KynthosConfig second = new KynthosConfig("192.168.1.20", 47110, "tok2", "pc2", "Bedroom", "", FP_2, false);
        KynthosPcs.Pc added = AddPcHelper.saveAddedPairing(c, second);

        assertNotNull(added);
        assertEquals("pc2", added.id);
        List<KynthosPcs.Pc> all = KynthosPcs.list(c);
        assertEquals(2, all.size());
        assertEquals("pc1", all.get(0).id);
        assertEquals("pc2", all.get(1).id);

        // In-use PC must remain pc1.
        assertEquals("pc1", KynthosPcs.inUseId(c));
        assertEquals("tok1", KynthosConfig.load(c).token);

        // Newly added PC's config is stored independently and marked setupDone.
        KynthosConfig secondLoaded = KynthosConfig.loadForPc(c, "pc2");
        assertNotNull(secondLoaded);
        assertEquals("tok2", secondLoaded.token);
        assertTrue(secondLoaded.setupDone);
    }

    @Test
    public void saveAddedPairingWhenNonePairedMakesAddedInUse() {
        KynthosConfig first = new KynthosConfig("192.168.1.10", 47110, "tok1", "pc1", "Desk", "", FP_1, false);
        KynthosPcs.Pc added = AddPcHelper.saveAddedPairing(c, first);

        assertNotNull(added);
        assertEquals(1, KynthosPcs.list(c).size());
        assertEquals("pc1", KynthosPcs.inUseId(c));
        assertTrue(KynthosConfig.load(c).setupDone);
    }
}
