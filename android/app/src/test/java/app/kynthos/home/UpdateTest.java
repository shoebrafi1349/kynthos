package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** The wording, newer-build rule and progress of KynthosUpdate. It touches Handler, so it runs under Robolectric. */
@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class UpdateTest {
    private static final long MB = 1048576L;

    private static KynthosApi.KynthosLatest latest(long code, String name, long size, String notes) {
        KynthosApi.KynthosLatest l = new KynthosApi.KynthosLatest();
        l.version_code = code;
        l.version_name = name;
        l.size_bytes = size;
        l.notes = notes;
        return l;
    }

    // ------------------------------------------------------------ newer build

    @Test
    public void aBuildIsNewerOnlyWhenItsCodeIsHigher() {
        assertTrue(KynthosUpdate.isNewerCode(101, 100));
        assertFalse(KynthosUpdate.isNewerCode(100, 100));
        assertFalse(KynthosUpdate.isNewerCode(99, 100));
    }

    @Test
    public void anUnknownInstalledVersionNeverOffersAnUpdate() {
        assertFalse(KynthosUpdate.isNewerCode(Long.MAX_VALUE - 1, Long.MAX_VALUE));
    }

    @Test
    public void noBuildOnThePcIsNeverNewer() {
        Context c = ApplicationProvider.getApplicationContext();
        assertFalse(KynthosUpdate.isNewer(c, null));
    }

    @Test
    public void aBuildFarAheadOfTheInstalledOneIsNewer() {
        Context c = ApplicationProvider.getApplicationContext();
        assertTrue(KynthosUpdate.isNewer(c, latest(Long.MAX_VALUE - 1, "9.9", 1, null)));
        assertFalse(KynthosUpdate.isNewer(c, latest(0, "0.1", 1, null)));
    }

    @Test
    public void theAbiIsNeverEmpty() {
        assertFalse(KynthosUpdate.abi().isEmpty());
    }

    // ------------------------------------------------------------ the offer wording

    @Test
    public void theTvBodyGivesTheSizeInWholeMegabytes() {
        assertEquals("41 MB.", KynthosUpdate.tvOfferBody(41 * MB, null));
        assertEquals("41 MB.", KynthosUpdate.tvOfferBody(41 * MB + 200_000, ""));
    }

    @Test
    public void theTvBodyAppendsTheNotesAfterOneSpace() {
        assertEquals("41 MB. Faster home.", KynthosUpdate.tvOfferBody(41 * MB, "Faster home."));
    }

    @Test
    public void thePhoneMessageNamesTheVersionAndSize() {
        assertEquals("Version 1.4 (12 MB) is on the PC.", KynthosUpdate.phoneOfferMessage("1.4", 12 * MB, null));
    }

    @Test
    public void thePhoneMessagePutsTheNotesAfterABlankLine() {
        assertEquals("Version 1.4 (12 MB) is on the PC.\n\nFixes a crash.",
                KynthosUpdate.phoneOfferMessage("1.4", 12 * MB, "Fixes a crash."));
        assertEquals("Version 1.4 (12 MB) is on the PC.", KynthosUpdate.phoneOfferMessage("1.4", 12 * MB, ""));
    }

    @Test
    public void aZeroByteBuildReadsZeroMegabytes() {
        assertEquals("0 MB.", KynthosUpdate.tvOfferBody(0, null));
    }

    // ------------------------------------------------------------ progress

    @Test
    public void listenersAreToldAtMostOnceEveryQuarterSecond() {
        assertFalse(KynthosUpdate.tellDue(1_000, 900));
        assertFalse(KynthosUpdate.tellDue(1_000, 751));
        assertTrue(KynthosUpdate.tellDue(1_000, 750));
        assertTrue(KynthosUpdate.tellDue(1_000, 0));
    }

    @Test
    public void aNewProgressStartsRunningAtZero() {
        KynthosUpdate.Progress p = new KynthosUpdate.Progress("1.4", 40 * MB);
        assertEquals(KynthosUpdate.Progress.RUNNING, p.state);
        assertEquals("1.4", p.version);
        assertEquals(0.0, p.fraction(), 1e-9);
        assertNull(p.failed);
    }

    @Test
    public void aMissingVersionNameBecomesEmpty() {
        assertEquals("", new KynthosUpdate.Progress(null, 10).version);
    }

    @Test
    public void progressUsesTheExpectedSizeWhenThePcSendsNoTotal() {
        KynthosUpdate.Progress p = new KynthosUpdate.Progress("1.4", 40 * MB);
        p.bytes(10 * MB, 0);
        assertEquals(0.25, p.fraction(), 1e-9);
        assertEquals(40 * MB, p.total);
    }

    @Test
    public void progressPrefersTheTotalTheDownloadReports() {
        KynthosUpdate.Progress p = new KynthosUpdate.Progress("1.4", 40 * MB);
        p.bytes(10 * MB, 20 * MB);
        assertEquals(0.5, p.fraction(), 1e-9);
    }

    @Test
    public void anExpectedSizeBelowZeroIsTreatedAsUnknown() {
        KynthosUpdate.Progress p = new KynthosUpdate.Progress("1.4", -5);
        p.bytes(10, 0);
        assertEquals(0.0, p.fraction(), 1e-9);
    }

    @Test
    public void theProgressLineSaysStartingJustAfterTheDownloadBegins() {
        KynthosUpdate.Progress p = new KynthosUpdate.Progress("1.4", 41 * MB);
        p.bytes(MB, 41 * MB);
        assertEquals("1 of 41 MB · starting", p.line());
    }

    @Test
    public void nothingIsDownloadingAtFirst() {
        assertNull(KynthosUpdate.current());
    }
}
