package app.kynthos.home;

/**
 * Where Up and Down go on the Family home (pure rules, unit tested). Up from the first apps row reaches the player
 * (when one shows) or the top bar; Up from the player reaches the bar; Down from the bar returns to the player or the
 * first row. A focus on anything else (sketch card, weather) is treated like the bar's neighbours so a key never dies.
 */
final class FamilyNav {
    enum Where { ROW, PLAYER, BAR, OTHER }

    enum Target { ROW_ABOVE, ROW_BELOW, FIRST_ROW, PLAYER, BAR, STAY }

    private FamilyNav() {}

    static Target up(Where where, int row, boolean playerShown) {
        switch (where) {
            case ROW:
                if (row > 0) return Target.ROW_ABOVE;
                return playerShown ? Target.PLAYER : Target.BAR;
            case PLAYER:
            case OTHER:
                return Target.BAR;
            default:
                return Target.STAY;
        }
    }

    static Target down(Where where, boolean playerShown) {
        switch (where) {
            case ROW:
                return Target.ROW_BELOW;
            case PLAYER:
                return Target.FIRST_ROW;
            case BAR:
            case OTHER:
                return playerShown ? Target.PLAYER : Target.FIRST_ROW;
            default:
                return Target.STAY;
        }
    }
}
