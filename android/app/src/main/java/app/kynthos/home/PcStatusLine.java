package app.kynthos.home;

/**
 * The words of the wall's PC status widget (round 65). The PC status the TV already knows is whether the PC
 * answers and which game it is running; the widget says that in one short line. Pure, so it is tested.
 */
final class PcStatusLine {
    private PcStatusLine() {}

    /**
     * {line, "up" or "down"}: "Playing Elden Ring" while a game runs, "PC on" when it answers with nothing running,
     * "PC asleep · Play wakes it" when it does not answer (the green dot is for "up").
     */
    static String[] line(boolean reachable, String runningGame) {
        if (!reachable) return new String[]{"PC asleep · Play wakes it", "down"};
        String game = TvEventsLogic.capText(runningGame, 40);
        return new String[]{game == null ? "PC on" : "Playing " + game, "up"};
    }
}
