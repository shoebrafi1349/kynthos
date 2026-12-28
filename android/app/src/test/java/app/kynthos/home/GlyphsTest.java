package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class GlyphsTest {
    @Test
    public void everyMediaGlyphGetsTheTextSelector() {
        assertEquals("▶︎  Play", KynthosGlyphs.plain("▶  Play"));
        assertEquals("◀︎ ▶︎", KynthosGlyphs.plain("◀ ▶"));
        assertEquals("⏮︎⏸︎⏭︎⏯︎", KynthosGlyphs.plain("⏮⏸⏭⏯"));
    }

    @Test
    public void aGlyphThatAlreadyHasTheSelectorIsLeftAlone() {
        assertEquals("▶︎ Play", KynthosGlyphs.plain("▶︎ Play"));
    }

    @Test
    public void textWithoutGlyphsAndNullPassThrough() {
        assertEquals("Open Spotify", KynthosGlyphs.plain("Open Spotify"));
        assertEquals("", KynthosGlyphs.plain(""));
        assertNull(KynthosGlyphs.plain(null));
    }
}
