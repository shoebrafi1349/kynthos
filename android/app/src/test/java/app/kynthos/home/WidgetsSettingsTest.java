package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileWriter;
import java.util.Arrays;

/** What a widget remembers (its Customise choices, its photo, the host) and the poster it asks for. */
@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class WidgetsSettingsTest {
    private final Context c = ApplicationProvider.getApplicationContext();

    private static KynthosApi.LibraryEntry game(String key) {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.game_key = key;
        g.apollo_uuid = "u-" + key;
        return g;
    }

    @Test
    public void aWidgetNeverSavedHasTheDefaults() {
        Widgets.Settings s = Widgets.Settings.load(c, 7);
        assertEquals("", s.game);
        assertEquals("portrait", s.poster);
        assertEquals("open", s.tap);
        assertEquals("stats", s.overlay);
        assertTrue(s.round);
        assertTrue(s.badge);
        assertEquals("most", s.shelf);
        assertEquals("", s.shape);
        assertFalse(s.fit);
        assertTrue(s.nameAndPlay);
        assertTrue(s.picks.isEmpty());
        assertTrue(s.pictures.isEmpty());
    }

    @Test
    public void aWidgetNeverSavedHasTheRoundOneHundredAndTwoDefaults() {
        Widgets.Settings s = Widgets.Settings.load(c, 7);
        assertEquals("reel", s.style);
        assertEquals("logo", s.title);
        assertEquals("launch", s.button);
        assertEquals("launch", s.cover);
        assertEquals("pc", s.dashTap);
        assertEquals("playtime", s.playTap);
        assertTrue(s.btn && s.hours && s.last && s.art && s.line);
        assertFalse(s.temps || s.today || s.desktop);
    }

    @Test
    public void aGameWidgetSavedBeforeRoundOneHundredAndTwoKeepsItsChoices() {
        Widgets.prefs(c).edit().putString("4.game", "elden-ring").putString("4.poster", "portrait")
                .putString("4.tap", "launch").putString("4.overlay", "title").putBoolean("4.nameAndPlay", true)
                .putBoolean("4.round", false).apply();
        Widgets.Settings s = Widgets.Settings.load(c, 4);
        assertEquals("elden-ring", s.game);
        assertEquals("launch", s.tap);
        assertEquals("logo", s.title);
        assertFalse(s.hours);
        assertFalse(s.last);
        assertTrue(s.btn);
        assertFalse(s.round);
    }

    @Test
    public void theRoundOneHundredAndTwoChoicesSurviveSavingAndLoading() {
        Widgets.Settings s = new Widgets.Settings();
        s.style = "sky";
        s.title = "text";
        s.btn = false;
        s.hours = false;
        s.last = false;
        s.button = "tv";
        s.art = false;
        s.temps = true;
        s.today = true;
        s.desktop = true;
        s.dashTap = "none";
        s.cover = "ask";
        s.line = false;
        s.playTap = "game";
        s.save(c, 8);
        Widgets.Settings back = Widgets.Settings.load(c, 8);
        assertEquals("sky", back.style);
        assertEquals("text", back.title);
        assertEquals("tv", back.button);
        assertEquals("none", back.dashTap);
        assertEquals("ask", back.cover);
        assertEquals("game", back.playTap);
        assertFalse(back.btn || back.hours || back.last || back.art || back.line);
        assertTrue(back.temps && back.today && back.desktop);
    }

    @Test
    public void aWidgetCountsAsExistingOnlyOnceSaved() {
        assertFalse(Widgets.Settings.exists(c, 3));
        new Widgets.Settings().save(c, 3);
        assertTrue(Widgets.Settings.exists(c, 3));
        assertFalse(Widgets.Settings.exists(c, 4));
    }

    @Test
    public void everyChoiceSurvivesSavingAndLoading() {
        Widgets.Settings s = new Widgets.Settings();
        s.game = "elden-ring";
        s.poster = "url";
        s.posterUrl = "https://example.org/a.png";
        s.tap = "ask";
        s.overlay = "title";
        s.round = false;
        s.badge = false;
        s.tint = 0x80FF0000;
        s.shelf = "pick";
        s.shape = "landscape";
        s.fit = true;
        s.nameAndPlay = false;
        s.save(c, 9);

        Widgets.Settings back = Widgets.Settings.load(c, 9);
        assertEquals("elden-ring", back.game);
        assertEquals("url", back.poster);
        assertEquals("https://example.org/a.png", back.posterUrl);
        assertEquals("ask", back.tap);
        assertEquals("title", back.overlay);
        assertFalse(back.round);
        assertFalse(back.badge);
        assertEquals(0x80FF0000, back.tint);
        assertEquals("pick", back.shelf);
        assertEquals("landscape", back.shape);
        assertTrue(back.fit);
        assertFalse(back.nameAndPlay);
    }

    @Test
    public void pickedGamesKeepTheirOrder() {
        Widgets.Settings s = new Widgets.Settings();
        s.picks.addAll(Arrays.asList("c", "a", "b"));
        s.save(c, 1);
        assertEquals(Arrays.asList("c", "a", "b"), Widgets.Settings.load(c, 1).picks);
    }

    @Test
    public void noPickedGamesLoadsAsAnEmptyListNotOneEmptyName() {
        new Widgets.Settings().save(c, 1);
        assertTrue(Widgets.Settings.load(c, 1).picks.isEmpty());
    }

    @Test
    public void aPicturePerArtShapeIsSavedAndLoaded() {
        Widgets.Settings s = new Widgets.Settings();
        s.pictures.put("square", "https://x/sq.png");
        s.pictures.put("landscape", "https://x/ls.png");
        s.save(c, 2);
        Widgets.Settings back = Widgets.Settings.load(c, 2);
        assertEquals(2, back.pictures.size());
        assertEquals("https://x/sq.png", back.pictures.get("square"));
        assertEquals("https://x/ls.png", back.pictures.get("landscape"));
    }

    @Test
    public void clearingAPictureRemovesItFromTheSavedChoices() {
        Widgets.Settings s = new Widgets.Settings();
        s.pictures.put("square", "https://x/sq.png");
        s.save(c, 2);
        s.pictures.put("square", "");
        s.save(c, 2);
        assertTrue(Widgets.Settings.load(c, 2).pictures.isEmpty());
    }

    @Test
    public void twoWidgetsKeepSeparateChoices() {
        Widgets.Settings a = new Widgets.Settings();
        a.game = "one";
        a.save(c, 1);
        Widgets.Settings b = new Widgets.Settings();
        b.game = "two";
        b.save(c, 11);
        assertEquals("one", Widgets.Settings.load(c, 1).game);
        assertEquals("two", Widgets.Settings.load(c, 11).game);
    }

    @Test
    public void deletingWidgetOneLeavesWidgetElevenAlone() {
        Widgets.Settings a = new Widgets.Settings();
        a.game = "one";
        a.save(c, 1);
        Widgets.Settings b = new Widgets.Settings();
        b.game = "eleven";
        b.save(c, 11);
        Widgets.Settings.delete(c, 1);
        assertFalse(Widgets.Settings.exists(c, 1));
        assertTrue(Widgets.Settings.exists(c, 11));
        assertEquals("eleven", Widgets.Settings.load(c, 11).game);
    }

    @Test
    public void deletingAWidgetAlsoRemovesItsPhoto() throws Exception {
        File photo = Widgets.galleryFile(c, 5);
        try (FileWriter w = new FileWriter(photo)) {
            w.write("jpg");
        }
        assertTrue(photo.exists());
        Widgets.Settings.delete(c, 5);
        assertFalse(photo.exists());
    }

    // ------------------------------------------------------------ the host

    @Test
    public void theHostIsEmptyUntilRemembered() {
        assertEquals("", Widgets.hostUuid(c));
    }

    @Test
    public void aRememberedHostIsKeptAndABlankOneNeverReplacesIt() {
        Widgets.rememberHost(c, "host-1");
        Widgets.rememberHost(c, "");
        Widgets.rememberHost(c, null);
        assertEquals("host-1", Widgets.hostUuid(c));
        Widgets.rememberHost(c, "host-2");
        assertEquals("host-2", Widgets.hostUuid(c));
    }

    // ------------------------------------------------------------ which poster is asked for

    @Test
    public void theDefaultPosterIsThePcsArtForTheGame() {
        Widgets.Settings s = new Widgets.Settings();
        assertEquals("/api/v1/art?key=a&shape=portrait&w=267", Widgets.posterUrl(c, 1, s, game("a"), "portrait", 267));
    }

    @Test
    public void aPickedUrlWinsOverThePcsArt() {
        Widgets.Settings s = new Widgets.Settings();
        s.poster = "url";
        s.posterUrl = "https://x/p.png";
        assertEquals("https://x/p.png", Widgets.posterUrl(c, 1, s, game("a"), "portrait", 267));
    }

    @Test
    public void aUrlChoiceWithNoUrlFallsBackToThePcsArt() {
        Widgets.Settings s = new Widgets.Settings();
        s.poster = "url";
        s.posterUrl = "";
        assertTrue(Widgets.posterUrl(c, 1, s, game("a"), "square", 400).startsWith("/api/v1/art?key=a"));
    }

    @Test
    public void aGalleryChoiceUsesThePhotoOnlyWhileTheFileExists() throws Exception {
        Widgets.Settings s = new Widgets.Settings();
        s.poster = "gallery";
        assertTrue(Widgets.posterUrl(c, 6, s, game("a"), "square", 400).startsWith("/api/v1/art"));
        try (FileWriter w = new FileWriter(Widgets.galleryFile(c, 6))) {
            w.write("jpg");
        }
        assertEquals("file:" + Widgets.galleryFile(c, 6).getPath(), Widgets.posterUrl(c, 6, s, game("a"), "square", 400));
    }

    @Test
    public void aGameKeyWithSpacesIsEncodedInTheArtPath() {
        Widgets.Settings s = new Widgets.Settings();
        String url = Widgets.posterUrl(c, 1, s, game("a b&c"), "square", 400);
        assertFalse(url, url.contains("a b"));
        assertTrue(url, url.contains("key=a%20b%26c"));
    }

    @Test
    public void anAppWithNoGameKeyUsesItsApolloPicture() {
        KynthosApi.LibraryEntry desktop = Widgets.appEntry("uuid 1", "Desktop");
        assertEquals("/api/v1/apollo/apps/uuid%201/image", Widgets.art(desktop, "portrait", 267));
    }

    @Test
    public void aLibraryGameUsesTheArtEndpointForTheShape() {
        assertEquals("/api/v1/art?key=a&shape=galaxy&w=283", Widgets.art(game("a"), "galaxy", 283));
    }
}
