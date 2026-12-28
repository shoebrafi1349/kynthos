package app.kynthos.home;

/**
 * Round 63: what a game's page says when another game (or this one) already runs. Pure, so it is tested.
 * The TV hand-off wins over the PC's own session, as it does on the Play tab.
 */
public final class GameRunning {
    enum Mode {
        /**
         * Nothing in the way: the page is as before. Also when this same game runs on the TV: the phone can join
         * it with Play here, both screens show it and both take input.
         */
        NONE,
        /** Another game runs on the TV: join it here, or switch to this one. */
        OTHER_ON_TV,
        /** Another game runs on the laptop (here or detached): resume it or quit it. */
        OTHER_RUNNING
    }

    static final String QUIT_LABEL = "Quit the game on the PC";

    private GameRunning() {}

    /** The mode for the page of {@code thisUuid}; {@code tvUuid} and {@code sessionUuid} may be null. */
    static Mode mode(String thisUuid, String tvUuid, String sessionUuid) {
        String tv = tvUuid;
        if (tv != null && sessionUuid != null && !tv.equals(sessionUuid)) tv = null; // another game runs now: old hand-off is over
        if (tv != null) return tv.equals(thisUuid) ? Mode.NONE : Mode.OTHER_ON_TV;
        if (sessionUuid != null && !sessionUuid.equals(thisUuid)) return Mode.OTHER_RUNNING;
        return Mode.NONE;
    }

    /** The notice and the status card's title: "Elden Ring is still running". */
    static String stillRunning(String name) {
        return clean(name) + " is still running";
    }

    static String resumeLabel(String name) {
        return "Resume " + clean(name);
    }

    /** The main button while another game plays on the TV: "Join Elden Ring here". */
    static String joinLabel(String tvGame) {
        return "Join " + clean(tvGame) + " here";
    }

    /** The second button while another game plays on the TV: "Switch to Palworld". */
    static String switchLabel(String thisGame) {
        return "Switch to " + clean(thisGame);
    }

    static String switchTitle() {
        return "Switch games?";
    }

    static String switchBody(String tvGame, String thisGame) {
        return "This closes " + clean(tvGame) + " on the TV and the PC, then starts " + clean(thisGame)
                + " here. Anything not saved in " + clean(tvGame) + " is lost.";
    }

    static String statusBody(Mode mode) {
        return mode == Mode.OTHER_ON_TV ? "It is playing on the TV. Join it here, or switch games."
                : "Resume it, or quit it first";
    }

    static String quitTitle() {
        return "Are you sure?";
    }

    static String quitBody(String name) {
        return "This closes " + clean(name) + " on the PC. Anything not saved in the game is lost.";
    }

    /** The stream panel's red button: "End desktop" when the stream is the desktop, else "Quit game". */
    public static String streamQuitLabel(boolean desktop) {
        return desktop ? "End desktop" : "Quit game";
    }

    /** The phone's question before the stream's game or desktop is closed, in the app's own sheet. */
    public static void askQuit(android.app.Activity a, boolean desktop, Runnable onYes) {
        KynthosBlocks.confirm(a, streamQuitTitle(desktop), streamQuitBody(desktop), desktop ? "Keep it" : "Keep playing",
                streamQuitLabel(desktop), onYes).show();
    }

    /** The confirm title for the stream panel's red button. */
    public static String streamQuitTitle(boolean desktop) {
        return desktop ? "End the desktop?" : "Really want to quit?";
    }

    /** The confirm text; the desktop is not a game, so nothing is "lost" and the PC stays on. */
    public static String streamQuitBody(boolean desktop) {
        return desktop
                ? "This ends the desktop stream. Your PC stays on and its programs keep running."
                : "Please make sure you have no unsaved progress. Quitting the session will terminate your current running application.";
    }

    private static String clean(String name) {
        return name == null || name.trim().isEmpty() ? "The game" : name.trim();
    }
}
