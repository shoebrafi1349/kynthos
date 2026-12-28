package app.kynthos.home;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * What hold OK offers on each kind of home tile (round-14 screens 3a, 3b and 5), with no Menu key
 * anywhere. Pure, so the lists and the wake rule are unit tested; the launcher turns each option
 * into a line of the options panel. Apps keep their own, longer panel (KynthosLauncherActivity.openAppPanel).
 */
final class HoldOptions {
    private HoldOptions() {}

    /** One line of an options panel. The glyphs are ones the TV font draws (see QuickMenu). */
    enum Option {
        WAKE_NOW("◉  Wake now"),
        PLAY("▶︎  Play"),
        PLAY_WAKES("▶︎  Play (wakes the PC)"),
        GAME_PAGE("ℹ  Game details"),
        STREAM_QUALITY("◐  Stream quality"),
        FAVORITE("★  Add to Favorites"),
        UNFAVORITE("★  Remove from Favorites"),
        HIDE_GAME("⌫  Hide from Games"),
        OPEN("▶︎  Open"),
        OPEN_SPOTIFY("▶︎  Open Spotify"),
        ALL_APPS("☰  All apps"),
        EDIT_ROW("▤  Edit this row…");

        final String label;

        Option(String label) {
            this.label = label;
        }
    }

    /**
     * Whether "Wake now" is offered: the PC did not answer, this TV knows an address to wake it
     * with, and it is on the home network (a wake packet goes nowhere from anywhere else).
     */
    static boolean wakeOffered(boolean pcAnswered, boolean canWake, boolean onHomeNetwork) {
        return !pcAnswered && canWake && onHomeNetwork;
    }

    /**
     * A game (carousel, Continue Watching or a game pinned to Favorites): Play, Game details, a stream
     * quality just for this game, Favorites, Hide. While the PC is asleep, Wake now leads and Play says
     * it wakes the PC.
     */
    static List<Option> forGame(boolean pcAsleep, boolean isFavorite) {
        return forGame(pcAsleep, isFavorite, false);
    }

    /**
     * As above; a game that sits in a row of the home screen (Continue Watching, Favorites) also
     * offers Edit this row, which the Menu key used to reach.
     */
    static List<Option> forGame(boolean pcAsleep, boolean isFavorite, boolean inRow) {
        return forGame(pcAsleep, isFavorite, inRow, true);
    }

    /**
     * As above; the per-game stream quality is kept under the game's streaming id, so a game
     * without one ({@code hasStreamId} false) cannot save a choice and does not offer the line.
     */
    static List<Option> forGame(boolean pcAsleep, boolean isFavorite, boolean inRow, boolean hasStreamId) {
        List<Option> out = new ArrayList<>();
        if (pcAsleep) out.add(Option.WAKE_NOW);
        out.add(pcAsleep ? Option.PLAY_WAKES : Option.PLAY);
        out.add(Option.GAME_PAGE);
        if (hasStreamId) out.add(Option.STREAM_QUALITY);
        out.add(isFavorite ? Option.UNFAVORITE : Option.FAVORITE);
        // The mock-up (round 16, 3d): Edit this row sits above the red Hide line, which stays last.
        if (inRow) out.add(Option.EDIT_ROW);
        out.add(Option.HIDE_GAME);
        return Collections.unmodifiableList(out);
    }

    /** A Spotify shortcut tile: Open it, open the Spotify app itself, edit the row. */
    static List<Option> forSpotify() {
        return Collections.unmodifiableList(Arrays.asList(Option.OPEN, Option.OPEN_SPOTIFY, Option.EDIT_ROW));
    }

    /** An app tile hold OK options: Open, All apps, and Edit this row. */
    static List<Option> forApp() {
        return Collections.unmodifiableList(Arrays.asList(Option.OPEN, Option.ALL_APPS, Option.EDIT_ROW));
    }
}
