package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class KeyLegendTest {
    @Test
    public void backOnATileSaysItGoesToTheTopAndTheQuickMenuIsHoldBack() {
        for (KeyLegend.Mode m : new KeyLegend.Mode[]{KeyLegend.Mode.TILE, KeyLegend.Mode.APP}) {
            String[][] e = KeyLegend.entries(m, PadHints.REMOTE);
            assertEquals("Back", e[2][0]);
            assertEquals("to top", e[2][1]);
            assertEquals("hold Back", e[3][0]);
            assertEquals("quick menu", e[3][1]);
            assertEquals("☰", e[4][0]);
            assertEquals("all apps", e[4][1]);
        }
    }

    @Test
    public void quickPanelIncludesDrawerKey() {
        String[][] qp = KeyLegend.quickPanel(PadHints.REMOTE, true);
        assertEquals("hold OK", qp[0][0]);
        assertEquals("options", qp[0][1]);
        assertEquals("hold Back", qp[1][0]);
        assertEquals("quick menu", qp[1][1]);
        assertEquals("hold Home", qp[2][0]);
        assertEquals("switch homes", qp[2][1]);
        assertEquals("☰", qp[3][0]);
        assertEquals("all apps", qp[3][1]);
    }

    @Test
    public void drawerKeyMatchesRemoteGlyph() {
        assertEquals("☰", KeyLegend.drawerKey(PadHints.REMOTE));
        assertEquals("hold Back", KeyLegend.quickKey(PadHints.REMOTE));
    }

    @Test
    public void noLegendNamesAMenuKey() {
        for (KeyLegend.Mode m : KeyLegend.Mode.values()) {
            for (String[] pair : KeyLegend.entries(m, PadHints.REMOTE)) {
                assertFalse(pair[0], pair[0].toLowerCase().equals("menu"));
                assertFalse(pair[1], pair[1].contains(String.valueOf((char) 0x2014)));
            }
        }
    }
}
