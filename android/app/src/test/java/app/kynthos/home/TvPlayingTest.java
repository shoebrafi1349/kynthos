package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.google.gson.JsonObject;

import org.junit.Test;

public class TvPlayingTest {
    @Test
    public void stateDataRoundTripsVolumeAndTrack() {
        JsonObject d = TvPlaying.stateData(true, "", 12, 30, "Song", "Band");
        TvPlaying now = TvPlaying.nowOf(d);
        assertEquals(12, now.volume[0]);
        assertEquals(30, now.volume[1]);
        assertEquals("Song", now.title);
        assertEquals("Band", now.artist);
    }

    @Test
    public void missingVolumeAndTitleAreEmpty() {
        TvPlaying now = TvPlaying.nowOf(new JsonObject());
        assertNull(now.volume);
        assertEquals("", now.title);
        assertEquals("", TvPlaying.nowLine("", "x"));
        assertEquals("Song · Band", TvPlaying.nowLine("Song", "Band"));
    }

    @Test
    public void cleanNowSqueezesAndCuts() {
        assertEquals("a b", TvPlaying.cleanNow(" a\n\n b "));
        StringBuilder long90 = new StringBuilder();
        for (int i = 0; i < 90; i++) long90.append('x');
        assertEquals(TvPlaying.NOW_TEXT_MAX, TvPlaying.cleanNow(long90.toString()).length());
    }
}
