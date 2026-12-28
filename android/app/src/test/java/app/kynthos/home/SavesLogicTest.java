package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.TimeZone;
import org.junit.Test;

public class SavesLogicTest {
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");

    private static long now() {
        Calendar c = Calendar.getInstance(IST);
        c.clear();
        c.set(2026, Calendar.DECEMBER, 25, 23, 0, 0);
        return c.getTimeInMillis();
    }

    private static KynthosApi.SaveCopy copy(String at, boolean onPc, boolean onServer) {
        KynthosApi.SaveCopy c = new KynthosApi.SaveCopy();
        c.file = "a.zip";
        c.at = at;
        c.bytes = 14_900_000L;
        c.reason = "after_play";
        c.on_pc = onPc;
        c.on_server = onServer;
        return c;
    }

    private static KynthosApi.SavesView view() {
        KynthosApi.SavesView v = new KynthosApi.SavesView();
        v.on = true;
        v.folder = "C:\\Saves";
        v.folder_found = true;
        v.server = "ok";
        v.copies = new ArrayList<>();
        v.copies.add(copy("2026-12-25T21:14:00", true, true));
        return v;
    }

    private static String row(KynthosApi.SavesView v) {
        return SavesLogic.rowLabel(v, "MY-PC", now(), IST);
    }

    @Test
    public void rowSaysWhenOrWhatIsWrong() {
        KynthosApi.SavesView v = view();
        assertEquals("Saves: copied today 21:14", row(v));
        v.server = "offline";
        assertEquals("Saves: kept on MY-PC, server offline", row(v));
        v.copies.clear();
        assertEquals("Saves: no copies yet", row(v));
        v.on = false;
        assertEquals("Saves: automatic copies off", row(v));
        v.folder_found = false;
        assertEquals("Saves: save folder not found", row(v));
        v.folder = null;
        assertEquals("Saves: save folder not set", row(v));
    }

    @Test
    public void dayWords() {
        assertEquals("Today, 21:14", SavesLogic.when("2026-12-25T21:14:05", now(), IST));
        assertEquals("Yesterday, 22:10", SavesLogic.when("2026-12-24T22:10:00", now(), IST));
        assertEquals("2 days ago, 20:05", SavesLogic.when("2026-12-23T20:05:00", now(), IST));
        assertEquals("3 Nov, 09:00", SavesLogic.when("2026-11-03T09:00:00", now(), IST));
        assertEquals("Time not known", SavesLogic.when(null, now(), IST));
        assertEquals("copied yesterday 22:10", SavesLogic.shortWhen("2026-12-24T22:10:00", now(), IST));
        assertEquals("copied 5 days ago", SavesLogic.shortWhen("2026-12-20T21:30:00", now(), IST));
    }

    @Test
    public void sizeAndReason() {
        assertEquals("14.2 MB", SavesLogic.size(14_900_000L));
        assertEquals("2 KB", SavesLogic.size(2048));
        assertEquals("1.5 GB", SavesLogic.size(3L << 29));
        assertEquals("Before starting", SavesLogic.reason("before_play"));
        assertEquals("Before bringing back", SavesLogic.reason("before_bring_back"));
        assertEquals("", SavesLogic.reason("something_new"));
    }

    @Test
    public void bringBackRules() {
        KynthosApi.SavesView v = view();
        KynthosApi.SaveCopy onlyServer = copy("2026-12-20T21:30:00", false, true);
        assertNull(SavesLogic.refusal(v, onlyServer));
        v.server = "offline";
        assertEquals(SavesLogic.SERVER_AWAY, SavesLogic.refusal(v, onlyServer));
        assertNull(SavesLogic.refusal(v, v.copies.get(0)));
        v.folder_found = false;
        assertNull("a folder that is gone comes back with the copy", SavesLogic.refusal(v, v.copies.get(0)));
        v.folder = null;
        assertEquals(SavesLogic.NO_FOLDER, SavesLogic.refusal(v, v.copies.get(0)));
        v.running = true;
        assertEquals(SavesLogic.RUNNING, SavesLogic.refusal(v, v.copies.get(0)));
    }

    @Test
    public void noHomeServerIsNeverMentioned() {
        KynthosApi.SavesView v = view();
        v.server = null;
        assertEquals("On MY-PC", SavesLogic.where(v, v.copies.get(0), "MY-PC"));
        assertEquals("On MY-PC, the last 10", SavesLogic.whereLive(v, "MY-PC"));
        assertEquals("Copied just now to MY-PC.", SavesLogic.copied(v, "MY-PC"));
        assertEquals("After closing \u00b7 14.2 MB \u00b7 On MY-PC", SavesLogic.meta(v, v.copies.get(0), "MY-PC"));
    }

    @Test
    public void whereCopiesAre() {
        KynthosApi.SavesView v = view();
        assertEquals("On MY-PC and Home server, the last 10", SavesLogic.whereLive(v, "MY-PC"));
        assertEquals("Copied just now to MY-PC and Home server.", SavesLogic.copied(v, "MY-PC"));
        KynthosApi.SaveCopy waiting = copy("2026-12-25T21:14:00", true, false);
        waiting.waiting = true;
        assertEquals("On MY-PC only (copies to Home server later)", SavesLogic.where(v, waiting, "MY-PC"));
    }
}
