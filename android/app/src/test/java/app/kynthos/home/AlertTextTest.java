package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AlertTextTest {
    @Test
    public void aFinishedDownloadNamesTheGameFromItsMetadata() {
        AlertText.Message m = AlertText.message("download::job_completed",
                "{\"metadata\":{\"game_title\":\"Sekiro\"}}");
        assertEquals("Sekiro", m.title);
        assertEquals("Download finished. Installing on the PC.", m.text);
        assertFalse(m.own);
        assertFalse(m.solve);
    }

    @Test
    public void aFinishedDownloadWithNoMetadataFallsBackToKynthos() {
        assertEquals("Kynthos", AlertText.message("download::job_completed", "{}").title);
        assertEquals("Kynthos", AlertText.message("download::job_completed", "not json").title);
        assertEquals("Kynthos", AlertText.message("download::job_completed", null).title);
    }

    @Test
    public void aFailedDownloadAndAKeepsFailingDownloadSayDifferentThings() {
        AlertText.Message failed = AlertText.message("download::attention", "{\"game_title\":\"Hades\",\"kind\":\"failed\"}");
        assertEquals("Hades", failed.title);
        assertEquals("Download failed after 24 hours.", failed.text);
        AlertText.Message keeps = AlertText.message("download::attention", "{\"game_title\":\"Hades\",\"kind\":\"retrying\"}");
        assertEquals("Download keeps failing. Open Kynthos to decide.", keeps.text);
    }

    @Test
    public void aVerificationNamesTheSiteAndOpensTheCheck() {
        AlertText.Message m = AlertText.message("ddl::challenge", "{\"host\":\"fuckingfast.co\"}");
        assertEquals("Verification needed", m.title);
        assertEquals("fuckingfast.co wants a quick check on the PC.", m.text);
        assertTrue(m.solve);
    }

    @Test
    public void aGameThatNeedsAnExeAndAnInboxItemHaveTheirOwnWords() {
        AlertText.Message exe = AlertText.message("apollo::needs_exe", "{\"title\":\"Hades\"}");
        assertEquals("Hades", exe.title);
        assertEquals("Installed. Pick which exe to stream, on the PC.", exe.text);
        AlertText.Message inbox = AlertText.message("inbox::added", "{\"title\":\"A link\"}");
        assertEquals("Sent to this phone", inbox.title);
        assertEquals("A link", inbox.text);
    }



    @Test
    public void unknownEventsDoNotNotify() {
        assertNull(AlertText.message("something::else", "{}"));
        assertNull(AlertText.message(null, "{}"));
    }

    @Test
    public void theHourlyCheckMessagesCarryTheNumbers() {
        AlertText.Message hot = AlertText.hot(93.4f);
        assertEquals("Laptop is hot", hot.title);
        assertEquals("CPU 93°C. Check the vents or ease off.", hot.text);
        AlertText.Message low = AlertText.batteryLow(15);
        assertEquals("Laptop battery low", low.title);
        assertEquals("15% and not plugged in.", low.text);
    }

    @Test
    public void fieldReadsStringsAndNeverThrows() {
        assertEquals("v", AlertText.field("{\"k\":\"v\"}", "k"));
        assertEquals("", AlertText.field("{\"k\":null}", "k"));
        assertEquals("", AlertText.field("{}", "k"));
        assertEquals("", AlertText.field("[1,2]", "k"));
        assertEquals("", AlertText.field("", "k"));
    }
}
