package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Unit tests for Lights phase 2 active signal parsing, banner helpers, colour resolution,
 * and first-open seen tracking.
 */
public class LightsSignalLogicTest {
    private static final String BASE_STATE_PREFIX = "{"
            + "\"available\":true,"
            + "\"owner\":\"kynthos\","
            + "\"openrgb_installed\":true,"
            + "\"on\":true,"
            + "\"source\":\"signal\","
            + "\"source_label\":\"Download finished\"";

    @Test
    public void parseStateWithActiveSignalAndOlderResponses() {
        String withSignal = BASE_STATE_PREFIX
                + ",\"active_signal\":{"
                + "\"id\":\"download_done\","
                + "\"name\":\"Download finished\","
                + "\"color\":\"#4CD6A0\","
                + "\"since_ms\":1734390000123"
                + "}}";
        LightsModels.LightsState state = LightsModels.parseState(withSignal);
        assertNotNull(state);
        assertNotNull(state.active_signal);
        assertEquals("download_done", state.active_signal.id);
        assertEquals("Download finished", state.active_signal.name);
        assertEquals("#4CD6A0", state.active_signal.color);
        assertEquals(1734390000123L, state.active_signal.since_ms);
        assertTrue(LightsSignalLogic.hasActiveSignal(state));

        String withoutSignal = BASE_STATE_PREFIX + "}";
        LightsModels.LightsState olderState = LightsModels.parseState(withoutSignal);
        assertNotNull(olderState);
        assertNull(olderState.active_signal);
        assertFalse(LightsSignalLogic.hasActiveSignal(olderState));

        String nullSignal = BASE_STATE_PREFIX + ",\"active_signal\":null}";
        LightsModels.LightsState clearedState = LightsModels.parseState(nullSignal);
        assertNotNull(clearedState);
        assertNull(clearedState.active_signal);
        assertFalse(LightsSignalLogic.hasActiveSignal(clearedState));

        String emptySignal = BASE_STATE_PREFIX + ",\"active_signal\":{}}";
        LightsModels.LightsState emptySigState = LightsModels.parseState(emptySignal);
        assertNotNull(emptySigState);
        assertNull(emptySigState.active_signal);
        assertFalse(LightsSignalLogic.hasActiveSignal(emptySigState));

        String nullSinceMs = BASE_STATE_PREFIX
                + ",\"active_signal\":{\"id\":\"pc_hot\",\"name\":\"PC is running hot\",\"color\":\"#EF6B6B\",\"since_ms\":null}}";
        LightsModels.LightsState nullSinceState = LightsModels.parseState(nullSinceMs);
        assertNotNull(nullSinceState);
        assertNotNull(nullSinceState.active_signal);
        assertEquals("pc_hot", nullSinceState.active_signal.id);
        assertEquals(0L, nullSinceState.active_signal.since_ms);
    }

    @Test
    public void bannerTitleAndSubtitlePerSignalId() {
        assertEquals("Your lights are pulsing until you look", LightsSignalLogic.BANNER_SUBTITLE);

        assertEquals("Download finished", LightsSignalLogic.bannerTitle(sig("download_done", null, null)));
        assertEquals("Download finished", LightsSignalLogic.bannerTitle(sig("download_done", "download_done", null)));
        assertEquals("PC is running hot", LightsSignalLogic.bannerTitle(sig("pc_hot", "", null)));
        assertEquals("Someone joined your stream", LightsSignalLogic.bannerTitle(sig("stream_joined", null, null)));
        assertEquals("Light alert", LightsSignalLogic.bannerTitle(sig("unknown_id", null, null)));

        assertEquals("Custom alert", LightsSignalLogic.bannerTitle(sig("download_done", " Custom alert ", null)));
        assertEquals("", LightsSignalLogic.bannerTitle(null));
    }

    @Test
    public void signalColorHexAndArgbParsing() {
        assertEquals("#4CD6A0", LightsSignalLogic.signalColorHex(sig("download_done", null, "4cd6a0")));
        assertEquals("#EF6B6B", LightsSignalLogic.signalColorHex(sig("pc_hot", null, "bad")));
        assertEquals("#38BDF8", LightsSignalLogic.signalColorHex(sig("stream_joined", null, "")));
        assertEquals("#7DD3FC", LightsSignalLogic.signalColorHex(null));

        assertEquals(0xFF4CD6A0, LightsSignalLogic.parseColorArgb("#4cd6a0", "#7DD3FC"));
        assertEquals(0xFF38BDF8, LightsSignalLogic.parseColorArgb("invalid", "#38BDF8"));
        assertEquals(0xFF7DD3FC, LightsSignalLogic.parseColorArgb(null, "also-bad"));
    }

    @Test
    public void shouldSendSeenOnlyOnFirstOpenAndFormatsPath() {
        assertTrue(LightsSignalLogic.shouldSendSeen(LightsSignalLogic.FetchReason.OPEN, false));
        assertFalse(LightsSignalLogic.shouldSendSeen(LightsSignalLogic.FetchReason.OPEN, true));

        assertFalse(LightsSignalLogic.shouldSendSeen(LightsSignalLogic.FetchReason.REFRESH, false));
        assertFalse(LightsSignalLogic.shouldSendSeen(LightsSignalLogic.FetchReason.REFRESH, true));
        assertFalse(LightsSignalLogic.shouldSendSeen(LightsSignalLogic.FetchReason.SSE, false));
        assertFalse(LightsSignalLogic.shouldSendSeen(LightsSignalLogic.FetchReason.TAB_SWITCH, false));
        assertFalse(LightsSignalLogic.shouldSendSeen(LightsSignalLogic.FetchReason.ACTION, false));
        assertFalse(LightsSignalLogic.shouldSendSeen(null, false));

        assertEquals("/pc/lights/state?seen=1", LightsSignalLogic.statePath(true));
        assertEquals("/pc/lights/state", LightsSignalLogic.statePath(false));
    }

    private static LightsModels.ActiveSignal sig(String id, String name, String color) {
        LightsModels.ActiveSignal s = new LightsModels.ActiveSignal();
        s.id = id;
        s.name = name;
        s.color = color;
        return s;
    }
}
