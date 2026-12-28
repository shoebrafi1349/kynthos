package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.TimeZone;

public class OfflinePagesTest {
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");
    private static final long UTC_15_21 = 1_760_109_660_000L; // 2025-10-10 15:21 UTC = 8:51 PM IST

    @Test
    public void menuHeaderSaysNotAnsweringOnlyWhenThePcDidNotAnswer() {
        assertEquals("Your PC", OfflinePages.menuHeader(false, null));
        assertEquals("Your PC", OfflinePages.menuHeader(false, "  "));
        assertEquals("Kynthos-PC", OfflinePages.menuHeader(false, "Kynthos-PC"));
        assertEquals("Your PC · not answering", OfflinePages.menuHeader(true, "Kynthos-PC"));
    }

    @Test
    public void pcRowsDimAndExplainOnlyWhenNotAnswering() {
        assertEquals("needs the PC", OfflinePages.pcRowHint(true));
        assertNull(OfflinePages.pcRowHint(false));
        assertTrue(OfflinePages.pcRowDimmed(true));
        assertFalse(OfflinePages.pcRowDimmed(false));
    }

    @Test
    public void localRowsAlwaysWork() {
        assertEquals("always works", OfflinePages.ALWAYS_WORKS);
        assertEquals("look and notifications", OfflinePages.SETTINGS_HINT);
    }

    @Test
    public void onlyTheStreamingPageWorksWithoutThePc() {
        assertTrue(OfflinePages.needsPc(PcActivity.LIVE));
        assertTrue(OfflinePages.needsPc(PcActivity.DISPLAY));
        assertTrue(OfflinePages.needsPc(PcActivity.FILES));
        assertTrue(OfflinePages.needsPc(PcActivity.POWER));
        assertTrue(OfflinePages.needsPc(PcActivity.UPDATES));
        assertFalse(OfflinePages.needsPc(PcActivity.STREAMING));
    }

    @Test
    public void pcPageNamesThePageAndOffersWakeOnlyWhenPossible() {
        KynthosPcState.Page withWake = OfflinePages.pcPage(PcActivity.POWER, true);
        assertEquals("😴", withWake.mark);
        assertEquals("The PC did not answer", withWake.title);
        assertEquals("Power controls need your PC. Wake it from here, or try again.", withWake.body);
        assertEquals(Arrays.asList(KynthosPcState.Act.WAKE, KynthosPcState.Act.RETRY), withWake.acts);

        KynthosPcState.Page noWake = OfflinePages.pcPage(PcActivity.DISPLAY, false);
        assertEquals("Display and sound controls need your PC. Try again in a moment.", noWake.body);
        assertEquals(Arrays.asList(KynthosPcState.Act.RETRY), noWake.acts);
    }

    @Test
    public void pcPageBodyWithoutWakeDoesNotPromiseIt() {
        assertEquals("Files controls need your PC. Try again in a moment.",
                OfflinePages.pcPage(PcActivity.FILES, false).body);
    }

    @Test
    public void pageNamesMatchTheMenu() {
        assertEquals("Live", OfflinePages.pageName(PcActivity.LIVE));
        assertEquals("Display and sound", OfflinePages.pageName(PcActivity.DISPLAY));
        assertEquals("Files", OfflinePages.pageName(PcActivity.FILES));
        assertEquals("Power", OfflinePages.pageName(PcActivity.POWER));
        assertEquals("Updates", OfflinePages.pageName(PcActivity.UPDATES));
    }

    @Test
    public void onlyANoAnswerFailureCountsAsTheMenuNotAnswering() {
        assertTrue(OfflinePages.didNotAnswer(new IOException("timeout")));
        assertFalse(OfflinePages.didNotAnswer(new KynthosApi.ApiException(500, "boom")));
    }

    @Test
    public void anHttpErrorOrABadAnswerFromAnAwakePcNeverMeansOffline() {
        assertFalse(OfflinePages.didNotAnswer(new KynthosApi.ApiException(404, "missing")));
        assertFalse(OfflinePages.didNotAnswer(new com.google.gson.JsonSyntaxException("bad")));
        assertTrue(OfflinePages.didNotAnswer(new java.net.ConnectException("refused")));
        assertTrue(OfflinePages.didNotAnswer(new KynthosApi.ApiException(0, "no route")));
    }
}
