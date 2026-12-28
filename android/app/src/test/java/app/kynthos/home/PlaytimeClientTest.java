package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.util.concurrent.atomic.AtomicInteger;

/** Unit tests for {@link PlaytimeClient} requests, error handling, and 60s cache. */
public class PlaytimeClientTest {
    private static final String SUMMARY_JSON = "{\"range\":\"month\",\"total_minutes\":180,\"total_stream_minutes\":120,"
            + "\"per_game\":[{\"game_key\":\"g1\",\"name\":\"Game One\",\"minutes\":180,\"stream_minutes\":120}],"
            + "\"per_day\":[{\"date\":\"2026-12-17\",\"minutes\":180}]}";
    private static final String GAME_JSON = "{\"game_key\":\"apollo:abc-1\",\"minutes_month\":90,\"last_played\":null}";

    @Before
    public void setUp() {
        PlaytimeClient.clearCache();
    }

    @Test
    public void pathsEncodeRangesAndGameKeys() {
        assertEquals("/pc/playtime/summary?range=week", PlaytimeClient.summaryPath("week"));
        assertEquals("/pc/playtime/summary?range=month", PlaytimeClient.summaryPath("month"));
        assertEquals("/pc/playtime/summary?range=last_month", PlaytimeClient.summaryPath("last_month"));
        assertEquals("/pc/playtime/summary?range=month", PlaytimeClient.summaryPath("unknown"));
        assertEquals("/pc/playtime/game?key=apollo%3Aabc%201", PlaytimeClient.gamePath("apollo:abc 1"));
    }

    @Test
    public void summaryCachesForSixtySecondsPerPcAndRange() {
        AtomicInteger calls = new AtomicInteger(0);
        PlaytimeClient.Transport transport = path -> {
            calls.incrementAndGet();
            return new KynthosApi.RawResponse(200, SUMMARY_JSON, null);
        };

        long t0 = 1_000_000L;
        PlaytimeClient.Result<PlaytimeModels.Summary> r1 =
                PlaytimeClient.getSummary(transport, "pc-1", PlaytimeClient.RANGE_MONTH, t0);
        assertTrue(r1.isOk());
        assertEquals(180L, r1.value.total_minutes);
        assertEquals(1, calls.get());
        assertNotNull(PlaytimeClient.peekSummary("pc-1", PlaytimeClient.RANGE_MONTH, t0 + 1000L));

        // Cache hit before 60s expiry.
        PlaytimeClient.Result<PlaytimeModels.Summary> r2 =
                PlaytimeClient.getSummary(transport, "pc-1", PlaytimeClient.RANGE_MONTH, t0 + 59_999L);
        assertTrue(r2.isOk());
        assertEquals(1, calls.get());

        // Different range misses cache.
        PlaytimeClient.Result<PlaytimeModels.Summary> rWeek =
                PlaytimeClient.getSummary(transport, "pc-1", PlaytimeClient.RANGE_WEEK, t0 + 1_000L);
        assertTrue(rWeek.isOk());
        assertEquals(2, calls.get());

        // Different PC misses cache.
        PlaytimeClient.Result<PlaytimeModels.Summary> rOtherPc =
                PlaytimeClient.getSummary(transport, "pc-2", PlaytimeClient.RANGE_MONTH, t0 + 1_000L);
        assertTrue(rOtherPc.isOk());
        assertEquals(3, calls.get());

        // Cache expires at 60s.
        assertNull(PlaytimeClient.peekSummary("pc-1", PlaytimeClient.RANGE_MONTH, t0 + 60_000L));
        PlaytimeClient.Result<PlaytimeModels.Summary> r3 =
                PlaytimeClient.getSummary(transport, "pc-1", PlaytimeClient.RANGE_MONTH, t0 + 60_000L);
        assertTrue(r3.isOk());
        assertEquals(4, calls.get());
    }

    @Test
    public void gameCachesAndHandlesErrorsWithoutThrowing() {
        AtomicInteger calls = new AtomicInteger(0);
        PlaytimeClient.Transport okTransport = path -> {
            calls.incrementAndGet();
            return new KynthosApi.RawResponse(200, GAME_JSON, null);
        };

        long t0 = 5_000_000L;
        PlaytimeClient.Result<PlaytimeModels.GameInfo> g1 =
                PlaytimeClient.getGame(okTransport, "pc-1", "apollo:abc-1", t0);
        assertTrue(g1.isOk());
        assertEquals(90L, g1.value.minutes_month);
        assertNull(g1.value.last_played);
        assertEquals(1, calls.get());

        PlaytimeClient.Result<PlaytimeModels.GameInfo> g2 =
                PlaytimeClient.getGame(okTransport, "pc-1", "apollo:abc-1", t0 + 30_000L);
        assertTrue(g2.isOk());
        assertEquals(1, calls.get());

        // Errors are never cached and never throw.
        PlaytimeClient.Result<PlaytimeModels.Summary> err = PlaytimeClient.getSummary(
                path -> { throw new ConnectException("refused"); }, "pc-1", PlaytimeClient.RANGE_LAST_MONTH, t0);
        assertFalse(err.isOk());
        assertEquals(PlaytimeClient.Status.ERROR, err.status);
        assertNotNull(err.message);
        assertFalse(err.message.contains("refused"));

        PlaytimeClient.Result<PlaytimeModels.GameInfo> unsup = PlaytimeClient.getGame(
                path -> new KynthosApi.RawResponse(404, "", null), "pc-1", "steam-9", t0);
        assertFalse(unsup.isOk());
        assertEquals(PlaytimeClient.Status.UNSUPPORTED, unsup.status);

        PlaytimeClient.Result<PlaytimeModels.GameInfo> badJson = PlaytimeClient.getGame(
                path -> new KynthosApi.RawResponse(200, "not-json", null), "pc-1", "steam-9", t0);
        assertFalse(badJson.isOk());
        assertEquals(PlaytimeClient.Status.ERROR, badJson.status);

        PlaytimeClient.Result<PlaytimeModels.GameInfo> serverErr = PlaytimeClient.getGame(
                path -> new KynthosApi.RawResponse(500, "{\"message\":\"Database busy\"}", null), "pc-1", "steam-9", t0);
        assertFalse(serverErr.isOk());
        assertEquals("Database busy", serverErr.message);

        PlaytimeClient.Result<PlaytimeModels.GameInfo> nullKey =
                PlaytimeClient.getGame(okTransport, "pc-1", "", t0);
        assertFalse(nullKey.isOk());
        assertEquals(PlaytimeClient.Status.ERROR, nullKey.status);

        PlaytimeClient.Result<PlaytimeModels.Summary> nullTransport =
                PlaytimeClient.getSummary((PlaytimeClient.Transport) null, "pc-1", PlaytimeClient.RANGE_MONTH, t0);
        assertFalse(nullTransport.isOk());
        assertEquals(PlaytimeClient.Status.ERROR, nullTransport.status);
    }

    @Test
    public void apiException401AndIoExceptionAreConvertedToPlainError() {
        PlaytimeClient.Result<PlaytimeModels.Summary> unauth = PlaytimeClient.getSummary(
                path -> { throw new KynthosApi.ApiException(401, "unauthorized"); },
                "pc-1", PlaytimeClient.RANGE_WEEK, 1000L);
        assertEquals(PlaytimeClient.Status.ERROR, unauth.status);
        assertTrue(unauth.message.contains("Pair"));

        PlaytimeClient.Result<PlaytimeModels.GameInfo> io = PlaytimeClient.getGame(
                path -> { throw new IOException("socket closed"); },
                "pc-1", "steam-1", 1000L);
        assertEquals(PlaytimeClient.Status.ERROR, io.status);
        assertNotNull(io.message);
    }
}
