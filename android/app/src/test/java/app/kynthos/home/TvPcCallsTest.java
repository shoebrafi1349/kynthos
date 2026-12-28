package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.Arrays;

import org.junit.Test;

public class TvPcCallsTest {
    private static final class Fake implements TvPcCalls.Transport {
        String getPath;
        String postPath;
        String postBody;
        String answer;
        IOException failure;

        @Override
        public String get(String path) throws IOException {
            getPath = path;
            if (failure != null) throw failure;
            return answer;
        }

        @Override
        public String post(String path, String json) throws IOException {
            postPath = path;
            postBody = json;
            if (failure != null) throw failure;
            return answer;
        }
    }

    @Test
    public void lookAsksForTheEncodedKey() throws Exception {
        Fake f = new Fake();
        f.answer = "{\"accent\":\"#d8a24a\",\"scrim\":0.06}";
        HeroLook l = new TvPcCalls(f).look("black myth/1");
        assertEquals("/api/v1/art/look?key=black+myth%2F1", f.getPath);
        assertEquals("#d8a24a", l.accentHex);
        assertEquals(0.06f, l.scrim, 0.0001f);
    }

    @Test
    public void tonightSendsModeFreeTimeAndTheTvApps() throws Exception {
        Fake f = new Fake();
        f.answer = "{\"mode\":\"watch\",\"picks\":[],\"cached\":false,\"age_seconds\":0}";
        new TvPcCalls(f).tonight(TonightState.Mode.WATCH, 90, Arrays.asList("YouTube", "Hotstar"));
        assertEquals("/api/v1/tonight", f.postPath);
        assertTrue(f.postBody.contains("\"mode\":\"watch\""));
        assertTrue(f.postBody.contains("\"free_minutes\":90"));
        assertTrue(f.postBody.contains("\"apps\":[\"YouTube\",\"Hotstar\"]"));
    }

    @Test
    public void tonightReadsPicksAndAge() throws Exception {
        Fake f = new Fake();
        f.answer = "{\"mode\":\"play\",\"picks\":[{\"title\":\"Sekiro\",\"why\":\"pick up before the boss\","
                + "\"minutes\":40},{\"title\":\"  \",\"why\":\"x\",\"minutes\":5}],\"cached\":true,\"age_seconds\":600}";
        TvPcCalls.Tonight t = new TvPcCalls(f).tonight(TonightState.Mode.PLAY, 60, Arrays.asList("A"));
        assertEquals(TonightState.Mode.PLAY, t.mode);
        assertEquals(1, t.picks.size());
        assertEquals("Sekiro", t.picks.get(0).title);
        assertEquals(40, t.picks.get(0).minutes);
        assertTrue(t.cached);
        assertEquals(600L, t.ageSeconds);
    }

    @Test
    public void anUnreadableTonightAnswerIsAFailure() {
        Fake f = new Fake();
        f.answer = "<html>";
        try {
            new TvPcCalls(f).tonight(TonightState.Mode.PLAY, 60, Arrays.asList("A"));
            fail("expected a failure");
        } catch (IOException expected) {
            // The caller keeps the row quiet.
        }
        assertNull(TvPcCalls.parseTonight("{}", TonightState.Mode.PLAY));
        assertNull(TvPcCalls.parseTonight(null, TonightState.Mode.PLAY));
    }

    @Test
    public void aMissingModeFallsBackToTheOneAsked() {
        TvPcCalls.Tonight t = TvPcCalls.parseTonight("{\"picks\":[]}", TonightState.Mode.WATCH);
        assertEquals(TonightState.Mode.WATCH, t.mode);
        assertFalse(t.cached);
    }

    @Test
    public void aFailureFromThePcPassesThroughForTheCallerToHideTheRow() {
        Fake f = new Fake();
        f.failure = new KynthosApi.ApiException(429, "slow down");
        try {
            new TvPcCalls(f).tonight(TonightState.Mode.PLAY, 60, Arrays.asList("A"));
            fail("expected a failure");
        } catch (IOException e) {
            assertEquals(429, TvPcCalls.statusOf(e));
        }
        assertEquals(0, TvPcCalls.statusOf(new IOException("offline")));
    }

    @Test
    public void tonightBodyAddsExcludeOnlyWhenThereIsSomethingToSkip() {
        String plain = TvPcCalls.tonightBody(TonightState.Mode.PLAY, 60, Arrays.asList("A"));
        assertFalse(plain.contains("exclude"));
        String body = TvPcCalls.tonightBody(TonightState.Mode.PLAY, 60, Arrays.asList("A"),
                Arrays.asList("Sekiro", " ", "It Takes Two"));
        assertTrue(body.contains("\"exclude\":[\"Sekiro\",\"It Takes Two\"]"));
    }

    @Test
    public void tonightWithExcludePostsIt() throws Exception {
        Fake f = new Fake();
        f.answer = "{\"picks\":[]}";
        new TvPcCalls(f).tonight(TonightState.Mode.PLAY, 60, Arrays.asList("A"), Arrays.asList("Sekiro"));
        assertTrue(f.postBody.contains("\"exclude\":[\"Sekiro\"]"));
    }
}
