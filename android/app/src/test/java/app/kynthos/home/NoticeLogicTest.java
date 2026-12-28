package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NoticeLogicTest {
    @Test
    public void aNoticeStaysThreeSecondsOrSixWithAnAction() {
        assertEquals(3_000L, NoticeLogic.hideDelayMs(false));
        assertEquals(6_000L, NoticeLogic.hideDelayMs(true));
    }

    @Test
    public void longTextIsCutToOneShortLine() {
        String longText = "x".repeat(200);
        String clean = NoticeLogic.clean("  " + longText + "\nmore ");
        assertEquals(NoticeLogic.TEXT_MAX, clean.length());
        assertTrue(clean.endsWith("…"));
        assertEquals("", NoticeLogic.clean(null));
        assertEquals("a b", NoticeLogic.clean("a\nb"));
    }

    @Test
    public void outcomeWordsSeparateSentOnTheTvAndQueued() {
        assertEquals("Saved · sent", NoticeLogic.sent("Saved"));
        assertEquals("Saved · on the TV", NoticeLogic.onTv("Saved"));
        assertTrue(NoticeLogic.queued("Saved").contains("queued"));
    }
}
