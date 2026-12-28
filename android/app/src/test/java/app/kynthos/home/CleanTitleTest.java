package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class CleanTitleTest {
    @Test
    public void aSubtitleStaysPartOfTheName() {
        assertEquals("Hollow Knight: Silksong", KynthosText.cleanTitle("Hollow Knight - Silksong"));
        assertEquals("Black Myth: Wukong", KynthosText.cleanTitle("Black Myth – Wukong v1.0.7 + 3 DLCs"));
        assertEquals("Hollow Knight", KynthosText.cleanTitle("Hollow Knight"));
    }

    @Test
    public void editionsVersionsAndExtrasGo() {
        assertEquals("Onimusha: Way of the Sword",
                KynthosText.cleanTitle("Onimusha: Way of the Sword – Premium Deluxe Edition v01.000.001 + 24 DLCs"));
        assertEquals("Hollow Knight: Silksong", KynthosText.cleanTitle("Hollow Knight - Silksong - Deluxe Edition"));
        assertEquals("Sekiro", KynthosText.cleanTitle("Sekiro v1.06"));
        assertEquals("", KynthosText.cleanTitle(null));
    }
}
