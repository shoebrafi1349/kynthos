package app.kynthos.home;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * What the phone says when a stream does not start (round 84): plain words, no ports or error codes.
 * Pure Java so it can be tested; {@link FailSheet} shows it.
 */
final class FailCopy {
    /** The sheet's second button: what it says and what it does. */
    enum Second {
        WAKE("Wake my PC"),
        OPEN_LAPTOP("Open it on the PC"),
        SHOW_HOW("Show me how");

        final String label;

        Second(String label) {
            this.label = label;
        }
    }

    final String title;
    final String body;
    final List<String> checks;
    final Second second;

    private FailCopy(String title, String body, List<String> checks, Second second) {
        this.title = title;
        this.body = body;
        this.checks = checks;
        this.second = second;
    }

    /** The same message worded for a laptop or a desktop. */
    FailCopy localized(boolean laptop) {
        List<String> words = new java.util.ArrayList<>();
        for (String c : checks) words.add(PcWord.apply(c, laptop));
        return new FailCopy(PcWord.apply(title, laptop), PcWord.apply(body, laptop), words, second);
    }

    /** Picks the message for a failed start: 403 means the phone is not approved, a missing answer means the laptop is out of reach. */
    static FailCopy forError(int errorCode, int portFlags, String stage, String gameName) {
        if (errorCode == 403) {
            return new FailCopy("This phone is not allowed yet",
                    "The PC has not approved this phone for starting games.",
                    Arrays.asList("Open Kynthos on the PC", "Choose Phones and TVs", "Approve this phone"), Second.SHOW_HOW);
        }
        String s = stage == null ? "" : stage.toLowerCase(Locale.US);
        boolean noAnswer = errorCode == -408 || portFlags != 0 || s.contains("resolution") || s.contains("handshake")
                || s.contains("platform") || s.contains("rtsp");
        if (noAnswer) {
            return new FailCopy("Your PC did not answer",
                    "We tried the usual ways. Check that:",
                    Arrays.asList("The PC is on and awake", "Your phone is on the home Wi-Fi", "Tailscale is on if you are away"), Second.WAKE);
        }
        String name = gameName == null || gameName.trim().isEmpty() ? "The game" : gameName.trim();
        return new FailCopy(name + " did not open",
                "The PC is on, but the game did not start. This sometimes passes on a second try.",
                Collections.<String>emptyList(), Second.OPEN_LAPTOP);
    }
}
