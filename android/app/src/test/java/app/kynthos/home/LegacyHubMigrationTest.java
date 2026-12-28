package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Hub settings saved by older versions are cleared and never used; the PC pairing keeps working. */
@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class LegacyHubMigrationTest {
    @Test
    public void savedHubSettingsAreClearedAndThePairingSurvives() {
        Context c = ApplicationProvider.getApplicationContext();
        new KynthosConfig("192.0.2.10", 47110, "token-1", "host-1", "Example-PC", "").save(c);
        // Since round 93 each PC keeps its own pairing file; the PC in use is the one just saved.
        SharedPreferences p = c.getSharedPreferences(KynthosPcs.remotePrefsName(KynthosPcs.inUseId(c)), Context.MODE_PRIVATE);
        p.edit().putString("hub_host", "192.0.2.20").putString("hub_alt_host", "100.64.0.9")
                .putInt("hub_port", 8443).putString("hub_fp", "ab").putString("hub_relay_url", "https://x.ts.net")
                .apply();

        KynthosConfig loaded = KynthosConfig.load(c);

        assertNotNull(loaded);
        assertEquals("192.0.2.10", loaded.host);
        assertEquals("token-1", loaded.token);
        for (String key : KynthosConfig.LEGACY_HUB_KEYS) assertFalse(key, p.contains(key));
    }

    @Test
    public void nothingToClearReportsFalse() {
        Context c = ApplicationProvider.getApplicationContext();
        SharedPreferences p = c.getSharedPreferences("kynthos_remote", Context.MODE_PRIVATE);
        assertFalse(KynthosConfig.clearLegacyHub(p));
        p.edit().putInt("hub_port", 1).apply();
        assertTrue(KynthosConfig.clearLegacyHub(p));
    }
}
