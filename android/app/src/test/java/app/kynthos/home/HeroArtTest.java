package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** How much of a game's wide art the Play tab and the game page show (round 134, version B). */
public class HeroArtTest {
    @Test
    public void anUprightPhoneShowsThreeQuartersOfThePicture() {
        int h = HeroArt.boxHeight(1440, 665, 1680);
        int art = HeroArt.artHeight(1440, h);
        assertTrue(art < h);
        float shown = 1440f / (art * 1920f / 620f);
        assertEquals(0.75f, shown, 0.01f);
    }

    @Test
    public void aWideShortScreenKeepsThePictureOverTheWholeBox() {
        assertEquals(1200, HeroArt.boxHeight(2700, 665, 1200));
        assertEquals(1200, HeroArt.artHeight(2700, 1200));
    }
}
