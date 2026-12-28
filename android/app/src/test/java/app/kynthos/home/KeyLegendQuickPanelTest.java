package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

public class KeyLegendQuickPanelTest {
    @Test
    public void remoteLegendHasOptionsAndQuickMenuUntilHomesExist() {
        String[][] e = KeyLegend.quickPanel(PadHints.REMOTE, false);
        assertEquals(3, e.length);
        assertEquals("hold OK", e[0][0]);
        assertEquals("options", e[0][1]);
        assertEquals("hold Back", e[1][0]);
        assertEquals("quick menu", e[1][1]);
    }

    @Test
    public void onceHomesSwitchTheLegendAddsHoldHome() {
        String[][] e = KeyLegend.quickPanel(PadHints.REMOTE, true);
        assertEquals(4, e.length);
        assertEquals("hold Home", e[2][0]);
        assertEquals("switch homes", e[2][1]);
    }

    @Test
    public void padLegendNamesThePadsOwnButtons() {
        String[][] xbox = KeyLegend.quickPanel(PadHints.XBOX, true);
        assertEquals("hold A", xbox[0][0]);
        assertEquals("Start", xbox[1][0]);
        assertEquals("hold Guide", xbox[2][0]);
        assertEquals("Options", KeyLegend.quickKey(PadHints.PLAYSTATION));
    }

    @Test
    public void noWordInTheLegendNamesAMenuKeyOrUsesAnEmDash() {
        for (boolean homes : new boolean[]{false, true}) {
            for (String kind : new String[]{PadHints.REMOTE, PadHints.XBOX, PadHints.PLAYSTATION}) {
                for (String[] pair : KeyLegend.quickPanel(kind, homes)) {
                    assertFalse(pair[0], pair[0].toLowerCase().contains("menu"));
                    assertFalse(pair[1], pair[1].contains(String.valueOf((char) 0x2014)));
                }
            }
        }
    }
}
