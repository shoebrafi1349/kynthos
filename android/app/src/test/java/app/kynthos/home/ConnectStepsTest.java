package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class ConnectStepsTest {

    @Test
    public void stepLabelsWithoutWakingHasThreeSteps() {
        List<String> steps = ConnectSteps.steps(false);
        assertEquals(3, steps.size());
        assertEquals("Finding the best route", steps.get(0));
        assertEquals("Starting game", steps.get(1));
        assertEquals("Opening your stream", steps.get(2));
    }

    @Test
    public void stepLabelsWithWakingHasFourSteps() {
        List<String> steps = ConnectSteps.steps(true);
        assertEquals(4, steps.size());
        assertEquals("Waking your PC", steps.get(0));
        assertEquals("Finding the best route", steps.get(1));
        assertEquals("Starting game", steps.get(2));
        assertEquals("Opening your stream", steps.get(3));
    }

    @Test
    public void stepLabelsWithCustomGameName() {
        List<String> steps = ConnectSteps.steps("Cyberpunk 2077", false);
        assertEquals(3, steps.size());
        assertEquals("Finding the best route", steps.get(0));
        assertEquals("Starting Cyberpunk 2077", steps.get(1));
        assertEquals("Opening your stream", steps.get(2));

        List<String> wakingSteps = ConnectSteps.steps("Hades", true);
        assertEquals(4, wakingSteps.size());
        assertEquals("Waking your PC", wakingSteps.get(0));
        assertEquals("Finding the best route", wakingSteps.get(1));
        assertEquals("Starting Hades", wakingSteps.get(2));
        assertEquals("Opening your stream", wakingSteps.get(3));
    }

    @Test
    public void stepLabelsWithNullOrBlankGameName() {
        assertEquals("Starting game", ConnectSteps.stepStartingGame(null));
        assertEquals("Starting game", ConnectSteps.stepStartingGame(""));
        assertEquals("Starting game", ConnectSteps.stepStartingGame("   "));
    }

    @Test
    public void stepForWithoutWakingInitialStages() {
        assertEquals(0, ConnectSteps.stepFor(null, false));
        assertEquals(0, ConnectSteps.stepFor("", false));
        assertEquals(0, ConnectSteps.stepFor("Handshake", false));
        assertEquals(0, ConnectSteps.stepFor("RTSP handshake", false));
        assertEquals(0, ConnectSteps.stepFor("Platform initialization", false));
        assertEquals(0, ConnectSteps.stepFor("Finding the best route", false));
        assertEquals(0, ConnectSteps.stepFor("Connecting", false));
    }

    @Test
    public void stepForWithoutWakingLaunchStages() {
        assertEquals(1, ConnectSteps.stepFor("app launch", false));
        assertEquals(1, ConnectSteps.stepFor("Starting app", false));
        assertEquals(1, ConnectSteps.stepFor("Control stream establishment", false));
        assertEquals(1, ConnectSteps.stepFor("Control stream start", false));
        assertEquals(1, ConnectSteps.stepFor("unlocking", false));
        assertEquals(1, ConnectSteps.stepFor("Cyberpunk 2077", false));
        assertEquals(1, ConnectSteps.stepFor("Steam", false));
    }

    @Test
    public void stepForWithoutWakingStreamStages() {
        assertEquals(2, ConnectSteps.stepFor("video stream", false));
        assertEquals(2, ConnectSteps.stepFor("Video stream establishment", false));
        assertEquals(2, ConnectSteps.stepFor("Video stream start", false));
        assertEquals(2, ConnectSteps.stepFor("audio stream", false));
        assertEquals(2, ConnectSteps.stepFor("Audio stream start", false));
        assertEquals(2, ConnectSteps.stepFor("input stream", false));
        assertEquals(2, ConnectSteps.stepFor("Input stream start", false));
        assertEquals(2, ConnectSteps.stepFor("Opening your stream", false));
    }

    @Test
    public void stepForWithWakingStages() {
        // Step 0: Waking your PC
        assertEquals(0, ConnectSteps.stepFor(null, true));
        assertEquals(0, ConnectSteps.stepFor("", true));
        assertEquals(0, ConnectSteps.stepFor("wake", true));
        assertEquals(0, ConnectSteps.stepFor("Waking your PC", true));

        // Step 1: Finding the best route
        assertEquals(1, ConnectSteps.stepFor("Handshake", true));
        assertEquals(1, ConnectSteps.stepFor("Platform initialization", true));
        assertEquals(1, ConnectSteps.stepFor("Finding the best route", true));
        assertEquals(1, ConnectSteps.stepFor("Connecting", true));

        // Step 2: Starting game
        assertEquals(2, ConnectSteps.stepFor("app launch", true));
        assertEquals(2, ConnectSteps.stepFor("Starting app", true));
        assertEquals(2, ConnectSteps.stepFor("Control stream establishment", true));
        assertEquals(2, ConnectSteps.stepFor("Control stream start", true));
        assertEquals(2, ConnectSteps.stepFor("Cyberpunk 2077", true));

        // Step 3: Opening your stream
        assertEquals(3, ConnectSteps.stepFor("video stream", true));
        assertEquals(3, ConnectSteps.stepFor("Video stream establishment", true));
        assertEquals(3, ConnectSteps.stepFor("audio stream", true));
        assertEquals(3, ConnectSteps.stepFor("input stream", true));
        assertEquals(3, ConnectSteps.stepFor("Opening your stream", true));
    }

    @Test
    public void instanceMethodsMatchStaticMethods() {
        ConnectSteps steps = new ConnectSteps("Hades", true);
        assertEquals(4, steps.getSteps().size());
        assertEquals(4, steps.steps().size());
        assertEquals("Starting Hades", steps.getSteps().get(2));
        assertEquals(0, steps.stepFor("wake"));
        assertEquals(1, steps.stepFor("Handshake"));
        assertEquals(2, steps.stepFor("app launch"));
        assertEquals(3, steps.stepFor("video stream"));
    }

    @Test
    public void noEmDashInStepStrings() {
        List<String> wakingSteps = ConnectSteps.steps("Test Game", true);
        for (String step : wakingSteps) {
            assertFalse(step.contains("\u2014")); // em dash
            assertFalse(step.contains("\u2013")); // en dash
        }
        List<String> normalSteps = ConnectSteps.steps("Test Game", false);
        for (String step : normalSteps) {
            assertFalse(step.contains("\u2014"));
            assertFalse(step.contains("\u2013"));
        }
    }
}
