package app.kynthos.home;

import app.kynthos.home.KynthosPcState.Act;
import app.kynthos.home.KynthosPcState.Page;

import java.util.TimeZone;

/**
 * The words and decisions for the phone's PC-off pages of round 17 (frames 2a, 2b, 2c), with no Android
 * in them so they are unit tested: the saved Downloads rows, the menu's section header and dimmed rows,
 * and the one card a PC-only menu page shows when the PC did not answer.
 */
final class OfflinePages {
    private OfflinePages() {}

    // ---------------------------------------------------------------- 2b Menu

    static final String ALWAYS_WORKS = "always works";
    static final String NEEDS_PC = "needs the PC";
    static final String SETTINGS_HINT = "look and notifications";
    private static final String PC_HEADER = "Your PC";
    private static final String PC_HEADER_NOT_ANSWERING = "Your PC · not answering";

    /** The PC section's header: the PC's name once known, "Your PC", or "Your PC · not answering". */
    static String menuHeader(boolean notAnswering, String hostName) {
        if (notAnswering) return PC_HEADER_NOT_ANSWERING;
        return hostName == null || hostName.trim().isEmpty() ? PC_HEADER : hostName.trim();
    }

    /** The hint on a PC-only row when the PC did not answer; null leaves the row's own hint. */
    static String pcRowHint(boolean notAnswering) {
        return notAnswering ? NEEDS_PC : null;
    }

    static boolean pcRowDimmed(boolean notAnswering) {
        return notAnswering;
    }

    /** Whether a failed call means the PC itself did not answer (not an HTTP error from an awake PC). */
    static boolean didNotAnswer(Throwable failure) {
        return KynthosPcState.reach(failure) == KynthosPcState.Reach.UNREACHABLE;
    }

    // ---------------------------------------------------------------- 2c PC-only pages

    /** Every menu page but Streaming needs the PC; Streaming always shows its local card. */
    static boolean needsPc(String page) {
        return !PcActivity.STREAMING.equals(page);
    }

    static String pageName(String page) {
        switch (page) {
            case PcActivity.LIVE: return "Live";
            case PcActivity.DISPLAY: return "Display and sound";
            case PcActivity.FILES: return "Files";
            case PcActivity.POWER: return "Power";
            case PcActivity.STREAMING: return "Streaming and pairing";
            default: return "Updates";
        }
    }

    /** The one card of a PC-only page when the PC did not answer; Wake only when waking is possible. */
    static Page pcPage(String page, boolean canWake) {
        return pcPage(page, canWake, false);
    }

    /** cannotWake: the PC said it cannot be woken; the page says so and offers only Try again. */
    static Page pcPage(String page, boolean canWake, boolean cannotWake) {
        String name = pageName(page);
        if (cannotWake) {
            return new Page("😴", "The PC did not answer", name + " controls need your PC. " + KynthosPcState.WAKE_CANNOT, Act.RETRY);
        }
        String body = canWake
                ? name + " controls need your PC. Wake it from here, or try again."
                : name + " controls need your PC. Try again in a moment.";
        return canWake
                ? new Page("😴", "The PC did not answer", body, Act.WAKE, Act.RETRY)
                : new Page("😴", "The PC did not answer", body, Act.RETRY);
    }
}
