package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class PanelItemsTest {
    private static PanelItems.Capabilities phone() {
        return new PanelItems.Capabilities(true, true, true, true, true);
    }

    private static PanelItems.Capabilities tv() {
        return new PanelItems.Capabilities(true, false, true, true);
    }

    @Test
    public void thePanelHasTheMockupsEightTilesInOrder() {
        List<PanelItems.Tile> tiles = PanelItems.tiles(phone());
        assertEquals(8, tiles.size());
        assertEquals(PanelItems.Tile.KEYBOARD, tiles.get(0));
        assertEquals(PanelItems.Tile.STATS_PILL, tiles.get(7));
    }

    @Test
    public void rotateIsOnlyDroppedOffTheMainDisplay() {
        PanelItems.Capabilities external = new PanelItems.Capabilities(false, true, true, false);
        assertFalse(PanelItems.tiles(external).contains(PanelItems.Tile.ROTATE));
        assertTrue(PanelItems.tiles(phone()).contains(PanelItems.Tile.ROTATE));
    }

    @Test
    public void panAndZoomIsAlwaysThere() {
        assertTrue(PanelItems.tiles(tv()).contains(PanelItems.Tile.PAN_ZOOM));
        assertTrue(PanelItems.tiles(phone()).contains(PanelItems.Tile.PAN_ZOOM));
    }

    @Test
    public void aTvHidesTheTouchOnlyRowsButKeepsTheRest() {
        List<PanelItems.MoreRow> rows = PanelItems.moreRows(tv());
        assertFalse(rows.contains(PanelItems.MoreRow.TOUCH_GAMEPAD));
        assertFalse(rows.contains(PanelItems.MoreRow.ON_SCREEN_KEYS));
        assertFalse(rows.contains(PanelItems.MoreRow.GAMEPAD_SETTINGS));
        assertFalse(rows.contains(PanelItems.MoreRow.KEYS_SETTINGS));
        assertFalse(rows.contains(PanelItems.MoreRow.TOUCH_SENSITIVITY));
        assertFalse(rows.contains(PanelItems.MoreRow.FLOATING_BUTTON));
        assertTrue(rows.contains(PanelItems.MoreRow.MOUSE_MODE));
        assertTrue(rows.contains(PanelItems.MoreRow.AUTO_QUALITY));
        assertTrue(rows.contains(PanelItems.MoreRow.HOLD_SELECT));
    }

    @Test
    public void aPhoneShowsEveryMoreRow() {
        assertEquals(PanelItems.MoreRow.values().length, PanelItems.moreRows(phone()).size());
    }

    @Test
    public void mouseModeFollowsWhetherTheHostAllowsIt() {
        PanelItems.Capabilities locked = new PanelItems.Capabilities(true, true, false, true);
        assertFalse(PanelItems.moreRows(locked).contains(PanelItems.MoreRow.MOUSE_MODE));
    }

    @Test
    public void everyItemOfTheOldGameMenuHasAHomeNow() {
        for (PanelItems.OldItem item : PanelItems.OldItem.values()) {
            assertNotNull(item.name(), PanelItems.whereIs(item));
        }
        assertEquals(19, PanelItems.OldItem.values().length);
        assertEquals(PanelItems.Place.PANEL_BUTTON, PanelItems.whereIs(PanelItems.OldItem.DISCONNECT));
        assertEquals(PanelItems.Place.PANEL_BUTTON, PanelItems.whereIs(PanelItems.OldItem.QUIT_SESSION));
        assertEquals(PanelItems.Place.PANEL_TILE, PanelItems.whereIs(PanelItems.OldItem.PAN_ZOOM));
        assertEquals(PanelItems.Place.PANEL_TILE, PanelItems.whereIs(PanelItems.OldItem.SERVER_COMMANDS));
        assertEquals(PanelItems.Place.MORE_KEY_CHIPS, PanelItems.whereIs(PanelItems.OldItem.SEND_SPECIAL_KEYS));
    }
}
