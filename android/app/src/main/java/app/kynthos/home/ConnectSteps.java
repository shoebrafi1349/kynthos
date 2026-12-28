package app.kynthos.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure Java step mapping and labels for the connecting overlay (round 84).
 * Maps the stream engine connection stages to user-facing steps.
 */
public class ConnectSteps {
    public static final String STEP_WAKING = "Waking your PC";
    public static final String STEP_ROUTE = "Finding the best route";
    public static final String STEP_STREAM = "Opening your stream";

    private final String gameName;
    private final boolean waking;
    private final List<String> steps;

    public ConnectSteps(String gameName, boolean waking) {
        this.gameName = gameName;
        this.waking = waking;
        this.steps = steps(gameName, waking);
    }

    public ConnectSteps(boolean waking) {
        this(null, waking);
    }

    public static String stepStartingGame(String gameName) {
        String target = (gameName != null && !gameName.trim().isEmpty()) ? gameName.trim() : "game";
        return "Starting " + target;
    }

    public static List<String> steps(String gameName, boolean waking) {
        List<String> list = new ArrayList<>();
        if (waking) {
            list.add(STEP_WAKING);
        }
        list.add(STEP_ROUTE);
        list.add(stepStartingGame(gameName));
        list.add(STEP_STREAM);
        return Collections.unmodifiableList(list);
    }

    public static List<String> steps(boolean waking) {
        return steps(null, waking);
    }

    public static List<String> stepLabels(String gameName, boolean waking) {
        return steps(gameName, waking);
    }

    public static List<String> stepLabels(boolean waking) {
        return steps(null, waking);
    }

    public static int stepFor(String stage, boolean waking) {
        if (stage == null || stage.isEmpty()) {
            return 0;
        }
        String s = stage.toLowerCase(Locale.US);
        // "Waking your laptop" holds the letters "app", so the wake words are checked before the rest.
        if (s.contains("wake") || s.contains("waking")) {
            return 0;
        }
        if (s.contains("video") || s.contains("audio") || s.contains("input")
                || (s.contains("stream") && !s.contains("control"))) {
            return waking ? 3 : 2;
        }
        if (s.contains("launch") || s.contains("app") || s.contains("control")
                || s.contains("unlock") || s.contains("game") || s.contains("starting")) {
            return waking ? 2 : 1;
        }
        if (s.contains("route") || s.contains("handshake") || s.contains("platform")
                || s.contains("connect")) {
            return waking ? 1 : 0;
        }
        if (s.contains("wake")) {
            return 0;
        }
        return waking ? 2 : 1;
    }

    public List<String> getSteps() {
        return steps;
    }

    public List<String> steps() {
        return steps;
    }

    public int stepFor(String stage) {
        return stepFor(stage, waking);
    }

    public String getGameName() {
        return gameName;
    }

    public boolean isWaking() {
        return waking;
    }
}
