package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import app.kynthos.stream.binding.input.KeyboardTranslator;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class StreamKeysTest {
    private static StreamKeys.StripKey key(String label) {
        for (StreamKeys.StripKey k : StreamKeys.strip()) {
            if (k.label.equals(label)) return k;
        }
        throw new AssertionError(label);
    }

    @Test
    public void theStripHasTheMockupsKeysInOrder() {
        List<String> labels = new ArrayList<>();
        for (StreamKeys.StripKey k : StreamKeys.strip()) labels.add(k.label);
        assertEquals("[Esc, Tab, Ctrl, Alt, Shift, ⊞ Win, F1, F2, F3, F5, F9, F11]", labels.toString());
    }

    @Test
    public void onlyCtrlAltShiftAndWinAreModifiers() {
        for (StreamKeys.StripKey k : StreamKeys.strip()) {
            boolean expected = k.label.equals("Ctrl") || k.label.equals("Alt") || k.label.equals("Shift") || k.label.equals("⊞ Win");
            assertEquals(k.label, expected, k.isModifier);
        }
    }

    @Test
    public void fKeysUseTheWindowsVirtualKeyNumbers() {
        assertEquals(112, key("F1").vk);
        assertEquals(113, key("F2").vk);
        assertEquals(116, key("F5").vk);
        assertEquals(120, key("F9").vk);
        assertEquals(122, key("F11").vk);
    }

    @Test
    public void aPlainKeyGoesAlone() {
        assertArrayEquals(new short[]{27}, StreamKeys.resolve(new ArrayList<>(), key("Esc")));
    }

    @Test
    public void litModifiersJoinTheNextKeyInTheOrderTheyWereLit() {
        List<StreamKeys.StripKey> lit = new ArrayList<>();
        lit.add(key("Ctrl"));
        lit.add(key("Alt"));
        short[] keys = StreamKeys.resolve(lit, key("Tab"));
        assertArrayEquals(new short[]{(short) KeyboardTranslator.VK_LCONTROL, (short) KeyboardTranslator.VK_LMENU, 9}, keys);
    }

    @Test
    public void aModifierIsNotSentTwice() {
        List<StreamKeys.StripKey> lit = new ArrayList<>();
        lit.add(key("Ctrl"));
        assertArrayEquals(new short[]{(short) KeyboardTranslator.VK_LCONTROL}, StreamKeys.resolve(lit, key("Ctrl")));
    }

    @Test
    public void sendKeysKeepsEveryEntryOfTodaysList() {
        List<String> labels = new ArrayList<>();
        for (StreamKeys.Combo c : StreamKeys.defaultCombos()) labels.add(c.label);
        assertEquals(14, labels.size());
        assertTrue(labels.contains("Alt+F4"));
        assertTrue(labels.contains("Win+Shift+←"));
        assertTrue(labels.contains("Ctrl+Alt+Shift+F12"));
    }

    @Test
    public void comboKeysMatchTheirLabels() {
        int checked = 0;
        for (StreamKeys.Combo c : StreamKeys.defaultCombos()) {
            if (c.label.equals("Alt+F4")) {
                assertArrayEquals(new short[]{(short) KeyboardTranslator.VK_LMENU, (short) KeyboardTranslator.VK_F4}, c.keys);
                checked++;
            }
            if (c.label.equals("Win+Alt+B")) {
                assertArrayEquals(new short[]{(short) KeyboardTranslator.VK_LWIN, (short) KeyboardTranslator.VK_LMENU, (short) KeyboardTranslator.VK_B}, c.keys);
                checked++;
            }
        }
        assertEquals(2, checked);
    }

    @Test
    public void taskManagerIsCtrlShiftEsc() {
        assertArrayEquals(new short[]{(short) KeyboardTranslator.VK_LCONTROL, (short) KeyboardTranslator.VK_LSHIFT, (short) KeyboardTranslator.VK_ESCAPE},
                StreamKeys.taskManager());
    }
}
