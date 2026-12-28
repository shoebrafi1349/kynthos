package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StreamHintTest {
    @Test
    public void aTouchscreenHintListsTheFingerGestures() {
        String t = StreamHint.text(true);
        assertTrue(t.contains("Five fingers"));
        assertTrue(t.contains("hold Select"));
        assertTrue(t.contains("PC keyboard"));
    }

    @Test
    public void theTvHintNamesBackAndTheGamepadMenuButton() {
        String t = StreamHint.tvText();
        assertTrue(t.startsWith("Stream tools: BACK"));
        assertTrue(t.contains("on your remote"));
        assertFalse(t.toLowerCase().contains("menu"));
        assertFalse(t.contains(String.valueOf((char) 0x2014)));
    }

    @Test
    public void aTvHintHasNoFingers() {
        String t = StreamHint.text(false);
        assertFalse(t.contains("finger"));
        assertTrue(t.contains("Back"));
        assertTrue(t.contains("hold Select"));
    }
}
