package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/** Round 67 on the TV: the Settings screen's lists, undo of "Start from", the HDMI tile, per-game quality, senders. */
public class TvRound67Test {
    @Test
    public void theListsHaveNoSummaryRowOnlyACaptionWhereTheSectionHeadingIsNotEnough() {
        assertNull(TvSettingsScreen.captionFor("rows"));
        assertEquals("Hidden apps and games", TvSettingsScreen.captionFor("hidden"));
        assertEquals("Quality for one game", TvSettingsScreen.captionFor("pergame"));
        assertNull(TvSettingsScreen.emptyTextFor("rows"));
        assertNotNull(TvSettingsScreen.emptyTextFor("hidden"));
    }

    @Test
    public void theQrCodeHoldsTheStudioDeepLinkTheNewScreensaverRowsExistAndRowsSayAppRows() {
        assertEquals("kynthos://tv/wall", TvSettingsScreen.STUDIO_LINK);
        assertNotNull(TvSettings.row("every"));
        assertEquals("20", TvSettings.clean("every", "20"));
        assertNull(TvSettings.clean("every", "15"));
        assertTrue(TvSettings.row("rows").sub.startsWith("app rows"));
    }

    // ------------------------------------------------------------ undo of Start from

    @Test
    public void aReplacedLayoutCanBeBroughtBackForTenMinutesOnly() {
        assertTrue(LayoutUndo.fresh(1_000, 1_000 + LayoutUndo.LIFE_MS));
        assertFalse(LayoutUndo.fresh(1_000, 1_001 + LayoutUndo.LIFE_MS));
        assertFalse(LayoutUndo.fresh(0, 5));
        assertFalse(LayoutUndo.fresh(2_000, 1_000));
    }

    @Test
    public void theSavedReplacementKeepsItsLayoutStyleAndTime() {
        LayoutUndo.Saved back = LayoutUndo.decode(LayoutUndo.encode(
                new LayoutUndo.Saved(KynthosLayout.template("gallery"), "gallery", 777)));
        assertEquals(6, back.layout.widgets.size());
        assertEquals("gallery", back.style);
        assertEquals(777, back.at);
        assertNull(LayoutUndo.decode("junk"));
        assertNull(LayoutUndo.decode(""));
        assertEquals(ScreensaverSettings.CUSTOM,
                LayoutUndo.decode("{\"layout\":{\"widgets\":[]},\"style\":\"nope\",\"at\":1}").style);
    }

    @Test
    public void undoPutsTheOldLayoutAndItsStyleBackOnTheWall() {
        KynthosWall base = KynthosWall.empty().withLayout(KynthosLayout.template("music"), "music");
        KynthosWall replaced = base.withLayout(KynthosLayout.template("clock"), "clock");
        KynthosWall undone = replaced.withLayoutAndStyle(KynthosLayout.template("music"), "music");
        assertEquals("music", undone.settings.style);
        assertEquals("cover", undone.layout.bg);
        assertEquals("clock", replaced.settings.style);
    }

    // ------------------------------------------------------------ the HDMI tile and the quick panel

    @Test
    public void withoutAnyHdmiInputTheTileSaysSoAndIsNeverCurrent() {
        List<QuickPanelLogic.Item> tiles = QuickPanelLogic.inputTiles(false, "");
        QuickPanelLogic.Item hdmi = QuickPanelLogic.adjustHdmiTile(tiles, false, false, false, "").get(1);
        assertEquals(QuickPanelLogic.NO_HDMI, hdmi.sub);
        assertFalse(hdmi.current);
    }

    @Test
    public void onHdmi2TheTvIsNotOnHdmi1AndTheTileNamesTheRealInput() {
        List<QuickPanelLogic.Item> tiles = QuickPanelLogic.inputTiles(true, "");
        QuickPanelLogic.Item hdmi = QuickPanelLogic.adjustHdmiTile(tiles, true, true, false, "HDMI 2").get(1);
        assertFalse(hdmi.current);
        assertEquals("now on HDMI 2", hdmi.sub);
        QuickPanelLogic.Item one = QuickPanelLogic.adjustHdmiTile(tiles, true, true, true, "HDMI 1").get(1);
        assertTrue(one.current);
    }

    // ------------------------------------------------------------ per-game quality and senders

    @Test
    public void aBitrateThatIsNotOneOfTheThreeReadsCustomWithItsSpeed() {
        assertEquals("Smooth 8", GameQuality.choiceText(8_000));
        assertEquals("Sharp 20", GameQuality.choiceText(20_000));
        assertEquals("Custom (12 Mb/s)", GameQuality.choiceText(12_000));
        assertEquals("Use the default", GameQuality.choiceText(0));
    }

    @Test
    public void anEventKeepsTheNameOfThePhoneThatSentIt() {
        List<TvEventsLogic.Event> got = TvEventsLogic.parseEvents(
                "[{\"id\":5,\"kind\":\"board.stroke\",\"data\":{},\"from\":\"Sam\"},{\"id\":6,\"kind\":\"board.close\"}]");
        assertEquals("Sam", got.get(0).from);
        assertEquals("", got.get(1).from);
    }

    @Test
    public void theDrawingPillSaysWhoIsDrawing() {
        assertEquals("A phone is drawing", SketchStore.drawingText());
        SketchStore.noteDrawer("Sam");
        assertEquals("Sam is drawing", SketchStore.drawingText());
        SketchStore.noteDrawer("");
        assertEquals("Sam is drawing", SketchStore.drawingText());
    }
}
