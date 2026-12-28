package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class MediaLogicTest {
    private static final String ME = "app.kynthos.android";

    private static MediaLogic.Candidate c(String pkg, int state) {
        return new MediaLogic.Candidate(pkg, state);
    }

    @Test
    public void interpolatesWhilePlaying() {
        long pos = MediaLogic.interpolate(10_000, 1_000, 3_000, 1f, true, 200_000);
        assertEquals(12_000, pos);
    }

    @Test
    public void interpolationUsesSpeed() {
        assertEquals(14_000, MediaLogic.interpolate(10_000, 0, 2_000, 2f, true, 0));
    }

    @Test
    public void pausedPositionDoesNotMove() {
        assertEquals(10_000, MediaLogic.interpolate(10_000, 1_000, 9_000, 1f, false, 200_000));
    }

    @Test
    public void interpolationStaysInsideTheTrack() {
        assertEquals(60_000, MediaLogic.interpolate(59_000, 0, 5_000, 1f, true, 60_000));
        assertEquals(0, MediaLogic.interpolate(-5, 0, 0, 1f, false, 60_000));
    }

    @Test
    public void fractionIsZeroWithoutALength() {
        assertEquals(0f, MediaLogic.fraction(5_000, 0), 0f);
        assertEquals(0.5f, MediaLogic.fraction(30_000, 60_000), 0.0001f);
        assertEquals(1f, MediaLogic.fraction(90_000, 60_000), 0f);
    }

    @Test
    public void clockFormats() {
        assertEquals("1:32", MediaLogic.clock(92_000));
        assertEquals("0:05", MediaLogic.clock(5_000));
        assertEquals("1:02:03", MediaLogic.clock(3_723_000));
    }

    @Test
    public void playingBeatsPaused() {
        int i = MediaLogic.chooseSession(Arrays.asList(
                c("a.paused", MediaLogic.STATE_PAUSED), c("b.playing", MediaLogic.STATE_PLAYING)), ME);
        assertEquals(1, i);
    }

    @Test
    public void pausedShownWhenNothingPlays() {
        int i = MediaLogic.chooseSession(Arrays.asList(
                c("a.stopped", 1), c("b.paused", MediaLogic.STATE_PAUSED)), ME);
        assertEquals(1, i);
    }

    @Test
    public void tvSystemSessionsAreIgnored() {
        int i = MediaLogic.chooseSession(Arrays.asList(
                c("com.android.systemui", MediaLogic.STATE_PLAYING),
                c(ME, MediaLogic.STATE_PLAYING),
                c("com.spotify.tv.android", MediaLogic.STATE_PAUSED)), ME);
        assertEquals(2, i);
    }

    @Test
    public void noSessionGivesMinusOne() {
        assertEquals(-1, MediaLogic.chooseSession(Collections.emptyList(), ME));
        assertEquals(-1, MediaLogic.chooseSession(Arrays.asList(c("x", 1), c("y", 0)), ME));
    }

    @Test
    public void spotifyPackagePrefersTheTvApp() {
        assertEquals("com.spotify.tv.android", MediaLogic.pickSpotifyPackage(true, true));
        assertEquals("com.spotify.music", MediaLogic.pickSpotifyPackage(false, true));
        assertNull(MediaLogic.pickSpotifyPackage(false, false));
    }

    @Test
    public void listenerEnabledFlagParsing() {
        String flat = "com.other/com.other.L:app.kynthos.android/app.kynthos.home.MediaListener";
        assertTrue(MediaLogic.isListenerEnabled(flat, ME));
        assertFalse(MediaLogic.isListenerEnabled("com.other/com.other.L", ME));
        assertFalse(MediaLogic.isListenerEnabled(null, ME));
        assertFalse(MediaLogic.isListenerEnabled("", ME));
    }

    @Test
    public void subtitleSkipsMissingParts() {
        assertEquals("M83 · Hurry Up", MediaLogic.subtitle("M83", "Hurry Up"));
        assertEquals("M83", MediaLogic.subtitle("M83", null));
        assertEquals("", MediaLogic.subtitle(" ", ""));
    }

    @Test
    public void dominantColourIgnoresGreyAndPicksTheLoudColour() {
        int[] px = new int[100];
        for (int i = 0; i < 100; i++) px[i] = i < 70 ? 0xFF808080 : 0xFFE01030;
        int c = MediaLogic.dominantColor(px, 0xFF123456);
        assertEquals(0xE0, (c >> 16) & 0xFF);
        assertEquals(0xFF123456, MediaLogic.dominantColor(new int[]{0xFF808080}, 0xFF123456));
    }

    @Test
    public void thePcSetupLineNamesTheRealPackage() {
        String s = MediaLogic.accessBodyNoSettings("com.example.app");
        assertTrue(s.contains("com.example.app/app.kynthos.home.MediaListener"));
    }

    @Test
    public void copyUsesPlainWords() {
        String[] all = {MediaLogic.ACCESS_TITLE, MediaLogic.ACCESS_BODY_SETTINGS,
                MediaLogic.accessBodyNoSettings("com.example.app"), MediaLogic.ACCESS_OPEN, MediaLogic.ACCESS_LATER,
                MediaLogic.sourceLabel("Spotify", true), MediaLogic.openSourceLabel("Spotify")};
        for (String s : all) {
            assertFalse(s, s.contains(String.valueOf((char) 0x2014)));
            assertFalse(s, s.contains("–"));
            assertFalse(s, s.toLowerCase().contains("menu"));
        }
        assertEquals("Spotify · paused", MediaLogic.sourceLabel("Spotify", false));
        assertEquals("Open Spotify", MediaLogic.openSourceLabel("Spotify"));
        assertEquals("◀︎ 50 ▶︎", MediaLogic.volumeLabel(5, 10));
    }
}
