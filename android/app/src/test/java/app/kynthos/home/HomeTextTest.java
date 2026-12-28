package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;

import org.junit.Test;

public class HomeTextTest {
    private static final HomeText.Lookup LOOKUP = new HomeText.Lookup() {
        @Override
        public String appName(String pkg) {
            return "com.yt".equals(pkg) ? "YouTube" : null;
        }

        @Override
        public String gameTitle(String key) {
            return "sekiro".equals(key) ? "Sekiro" : null;
        }
    };

    private static final StreamPlan.Step STEP =
            new StreamPlan.Step(1080, 60, 20000, StreamPlan.Shape.STANDARD);

    @Test
    public void titleBlockNamesTheFocusedApp() {
        HomeText.Title t = HomeText.forTag("app:com.yt", LOOKUP);
        assertEquals("APP", t.kick);
        assertEquals("YouTube", t.name);
    }

    @Test
    public void titleBlockNamesGamesFromEitherRow() {
        assertEquals("Sekiro", HomeText.forTag("gm:sekiro", LOOKUP).name);
        assertEquals("Sekiro", HomeText.forTag("cw:sekiro", LOOKUP).name);
        assertEquals("GAME", HomeText.forTag("cw:fav:sekiro", LOOKUP).kick);
    }

    @Test
    public void tonightTilesSayTheirRowAndNoName() {
        HomeText.Title t = HomeText.forTag("tn:2", LOOKUP);
        assertEquals("TONIGHT", t.kick);
        assertEquals("", t.name);
    }

    @Test
    public void otherTagsLeaveTheBlockAlone() {
        assertNull(HomeText.forTag("hero:play", LOOKUP));
        assertNull(HomeText.forTag(null, LOOKUP));
    }

    @Test
    public void unknownNamesAreEmptyAndLongOnesAreCut() {
        assertEquals("", HomeText.forTag("app:nope", LOOKUP).name);
        String cut = HomeText.clip("A very long game title that goes on and on and on");
        assertEquals(true, cut.length() <= HomeText.MAX_NAME);
        assertEquals(true, cut.endsWith("..."));
    }

    @Test
    public void stepTextIsSizeAndRateThenMbps() {
        assertEquals("1080p 60", HomeText.resolutionText(STEP));
        assertEquals("20 Mbps", HomeText.bitrateText(STEP));
        assertEquals("3.5 Mbps", HomeText.bitrateText(new StreamPlan.Step(540, 30, 3500, StreamPlan.Shape.STANDARD)));
        assertEquals("", HomeText.resolutionText(null));
    }

    @Test
    public void statPillsListPcResolutionBitrateAndLastDevice() {
        assertEquals(Arrays.asList("PC online", "MY-LAPTOP", "1080p 60", "20 Mbps", "Last on S24"),
                HomeText.statPills(true, "MY-LAPTOP", STEP, "S24"));
        assertEquals(Arrays.asList("PC asleep"), HomeText.statPills(false, null, null, " "));
    }

    @Test
    public void pingTextCoversMeasuringAnsweredAndFailed() {
        assertEquals("Measuring", HomeText.pingText(HomeText.PING_PENDING));
        assertEquals("No answer", HomeText.pingText(HomeText.PING_FAILED));
        assertEquals("3 ms", HomeText.pingText(3));
        assertEquals("1 ms", HomeText.pingText(0));
    }

    @Test
    public void preflightChipsShowHostPingAndStep() {
        assertEquals(Arrays.asList("Host online", "3 ms", "1080p 60", "20 Mbps"), HomeText.preflightChips(true, 3, STEP));
        assertEquals(Arrays.asList("Host not ready", "No answer"),
                HomeText.preflightChips(false, HomeText.PING_FAILED, null));
        assertEquals("Starting on MY-LAPTOP", HomeText.preflightKick(" MY-LAPTOP "));
        assertEquals("Starting", HomeText.preflightKick(null));
    }
}
