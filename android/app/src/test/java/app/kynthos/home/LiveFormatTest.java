package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LiveFormatTest {
    @Test
    public void chipTextWithFpsRoundsAndFormats() {
        assertEquals("Live: Elden Ring, 120 fps", LiveFormat.chipText("Elden Ring", 120.0));
        assertEquals("Live: NieR: Automata, 60 fps", LiveFormat.chipText("NieR: Automata", 59.6));
    }

    @Test
    public void chipTextWithoutFpsOmitsFps() {
        assertEquals("Live: Elden Ring", LiveFormat.chipText("Elden Ring", null));
        assertEquals("Live: Elden Ring", LiveFormat.chipText("Elden Ring", 0.0));
        assertEquals("Live: Elden Ring", LiveFormat.chipText("Elden Ring", -5.0));
        assertEquals("Live: Stream", LiveFormat.chipText("  ", null));
    }

    @Test
    public void chipTextFallsBackToSessionWhenLiveViewIsMissing() {
        KynthosApi.CurrentSession session = new KynthosApi.CurrentSession();
        session.app_name = "Windows Desktop";
        assertEquals("Live: Windows Desktop", LiveFormat.chipText((KynthosApi.LiveView) null, session));

        KynthosApi.LiveView live = new KynthosApi.LiveView();
        live.game_title = "Elden Ring";
        live.fps = 120.0;
        assertEquals("Live: Elden Ring, 120 fps", LiveFormat.chipText(live, session));
    }

    @Test
    public void sheetFormattingHandlesKnownAndUnknownStats() {
        assertEquals("Home Wi-Fi", LiveFormat.routeText("home"));
        assertEquals("Away (Tailscale)", LiveFormat.routeText("away"));
        assertEquals("-", LiveFormat.routeText("unknown"));
        assertEquals("-", LiveFormat.routeText(null));

        assertEquals("42.6 Mbps", LiveFormat.bitrateText(42600.0));
        assertEquals("18.4 Mbps", LiveFormat.bitrateText(18400.0));
        assertEquals("-", LiveFormat.bitrateText(null));
        assertEquals("-", LiveFormat.bitrateText(0.0));

        assertEquals("120 fps", LiveFormat.fpsText(120.0));
        assertEquals("-", LiveFormat.fpsText(null));

        assertEquals("2560x1440", LiveFormat.resolutionText(2560, 1440));
        assertEquals("-", LiveFormat.resolutionText(null, 1440));
        assertEquals("-", LiveFormat.resolutionText(0, 1440));

        assertEquals("0:42", LiveFormat.durationText(42));
        assertEquals("14:23", LiveFormat.durationText(14 * 60 + 23));
        assertEquals("1:05:09", LiveFormat.durationText(3600 + 5 * 60 + 9));
        assertEquals("-", LiveFormat.durationText(-1));

        assertEquals("Stop Elden Ring on Galaxy S24?", LiveFormat.endConfirmTitle("Elden Ring", "Galaxy S24"));
        assertEquals("Stop Elden Ring?", LiveFormat.endConfirmTitle("Elden Ring", "another device"));
    }

    @Test
    public void pcMessageToastMatchesOnlyThisDeviceName() {
        String data = "{\"text\":\"Dinner is ready in 10 mins\",\"to_device\":\"Galaxy S24\",\"at\":\"2026-12-17T18:30:00\"}";
        assertTrue(LiveFormat.isMessageForDevice("Galaxy S24", "Galaxy S24"));
        assertFalse(LiveFormat.isMessageForDevice("Living room TV", "Galaxy S24"));

        assertEquals("Message from MY-PC: Dinner is ready in 10 mins",
                LiveFormat.messageToastForDevice(data, "MY-PC", "Galaxy S24"));
        assertNull(LiveFormat.messageToastForDevice(data, "MY-PC", "Galaxy Note20"));
        assertNull(LiveFormat.messageToastForDevice("{\"text\":\"  \",\"to_device\":\"Galaxy S24\"}", "MY-PC", "Galaxy S24"));
        assertNull(LiveFormat.messageToastForDevice("broken", "MY-PC", "Galaxy S24"));
    }
}
