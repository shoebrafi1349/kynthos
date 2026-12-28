package app.kynthos.home;

import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Arrays;
import java.util.TimeZone;

/**
 * The words and decisions for the phone's empty, offline and error pages (round 16, 2a to 2d), with no
 * Android in them so they are unit tested: which page the Library shows, when Wake is offered, and
 * every line of text. Plain words, never exception text.
 */
final class KynthosPcState {
    private KynthosPcState() {}

    // ---------------------------------------------------------------- Library

    enum Library { LOADING, EMPTY, GAMES, UNREACHABLE, LOAD_FAILED, KEY_CHANGED }

    /** What a failed request says about the PC. */
    enum Reach {
        /** Nothing came back (timeout, refused, unreachable): the PC may be asleep or off. */
        UNREACHABLE,
        /** The PC answered but the request failed (an HTTP error or an unreadable reply): it is awake. */
        ANSWERED_BUT_FAILED
    }

    /**
     * Which of the two a failure is. An {@link KynthosApi.ApiException} that carries an HTTP status, or a reply
     * that could not be read, came from a PC that is awake, so Wake is never offered for it. Only the
     * IOException style failures (timeout, refused, unreachable, TLS) mean the PC did not answer.
     */
    static Reach reach(Throwable failure) {
        if (failure instanceof KynthosApi.ApiException && ((KynthosApi.ApiException) failure).status > 0) {
            return Reach.ANSWERED_BUT_FAILED;
        }
        if (failure instanceof com.google.gson.JsonParseException) return Reach.ANSWERED_BUT_FAILED;
        return Reach.UNREACHABLE;
    }

    /**
     * Which Library page. Nothing is decided before the first answer ({@code loaded} false), so the
     * empty page never flashes. When the PC did not answer the saved games (if any) stay under it.
     * {@code loadFailed}: the PC answered but the list did not load (plain "Could not load", never Wake).
     */
    static Library library(boolean loaded, boolean answered, boolean loadFailed, int games, int apps) {
        return library(loaded, answered, loadFailed, false, games, apps);
    }

    /** {@code keyChanged}: the PC is there but shows a new certificate (see {@link KeyChange}); it wins over "not answering". */
    static Library library(boolean loaded, boolean answered, boolean loadFailed, boolean keyChanged, int games, int apps) {
        if (!loaded) return Library.LOADING;
        if (keyChanged) return Library.KEY_CHANGED;
        if (!answered) return Library.UNREACHABLE;
        if (loadFailed) return Library.LOAD_FAILED;
        return games + apps == 0 ? Library.EMPTY : Library.GAMES;
    }

    static Library library(boolean loaded, boolean answered, int games, int apps) {
        return library(loaded, answered, false, games, apps);
    }

    static final String LOAD_FAILED_TITLE = "Could not load";
    static final String LOAD_FAILED_BODY = "Your PC answered, but the list did not load. Try again in a moment.";

    /** The page over the saved games when the PC answered but the list did not load: Try again only. */
    static Page libraryLoadFailed() {
        return new Page("📡", LOAD_FAILED_TITLE, LOAD_FAILED_BODY, Act.RETRY);
    }

    /** The page when the PC shows a new security key: say so plainly and offer to pair again. */
    static Page keyChanged(String pcName) {
        return new Page("🔑", KeyChange.title(pcName), KeyChange.BODY, Act.PAIR_AGAIN);
    }

    /** The Home PC card when the PC answered but Home did not load: Try again only. */
    static Card homeLoadFailedCard() {
        return new Card(LOAD_FAILED_TITLE, "Your PC answered, but Home did not load", Act.RETRY);
    }

    /** A button on one of the pages. */
    enum Act {
        WAKE("Wake my PC"),
        RETRY("Try again"),
        PAIR_AGAIN(KeyChange.PAIR_AGAIN);

        final String label;

        Act(String label) {
            this.label = label;
        }
    }

    /** A page: a mark, a title, a line of text and its buttons. */
    static final class Page {
        final String mark;
        final String title;
        final String body;
        final List<Act> acts;

        Page(String mark, String title, String body, Act... acts) {
            this.mark = mark;
            this.title = title;
            this.body = body;
            this.acts = Collections.unmodifiableList(Arrays.asList(acts));
        }
    }

    static final String LOADING_LINE = "Loading your games...";
    static final String LOADING_LIST_LINE = "Loading the list...";
    static final String LOADING_HOME_LINE = "Loading...";

    static Page libraryEmpty() {
        return new Page("🎮", "No games on your PC yet",
                "Games you add on the PC show up here.", Act.RETRY);
    }

    /** The page over the dimmed saved games. */
    static Page libraryUnreachable(boolean asleep, boolean awayHint) {
        return libraryUnreachable(asleep, awayHint, false);
    }

    /** cannotWake: the PC said it cannot be woken, so the page says so and offers only Try again. */
    static Page libraryUnreachable(boolean asleep, boolean awayHint, boolean cannotWake) {
        if (cannotWake) return new Page("💤", "Your PC is not answering", WAKE_CANNOT, Act.RETRY);
        if (asleep) {
            return new Page("😴", "Your PC is asleep", "Wake it to see and play your games.", Act.WAKE, Act.RETRY);
        }
        String body = "It may be off, or not on this network." + (awayHint ? " " + WAKE_AWAY : "");
        return new Page("💤", "Your PC is not answering", body, Act.RETRY);
    }

    // ---------------------------------------------------------------- Waking

    static final String WAKE_AWAY = "Wake works on your home Wi-Fi.";
    /** The PC said it cannot be woken (GET /pc/info canWake is false): said instead of a Wake button. */
    static final String WAKE_CANNOT = "This PC can't be woken from the phone. Keep it awake or switch it on yourself.";
    static final String WAKE_NO_ADDRESS = "This phone does not know your PC's address yet. Open Kynthos while the PC is on.";
    static final String WAKING = "Waking your PC";
    static final String WAKE_STARTING_HOST = "Starting the host";
    static final String WAKE_READY = "Your PC is ready";
    static final String WAKE_FAILED = "Could not wake it. Check that Wake on LAN is on in Settings, Phone and TV, on the PC.";
    static final String WAKE_AND_PLAY = "Wake and play";
    static final String WAKE_SHEET_TEXT = "Your PC is asleep. Wake it, and the game starts when the PC is ready.";
    static final String NOT_ANSWERING_TOAST = "Your PC is not answering. Try again in a moment.";
    static final String STATUS_READY_TITLE = "Your PC is ready";
    static final String STATUS_READY_BODY = "Tap Play to start";
    static final String STATUS_ASLEEP_TITLE = "Your PC is asleep";
    static final String STATUS_ASLEEP_BODY = "We can wake it for you";

    /** Holds the bold title and muted body for the game page status card. */
    static final class StatusCopy {
        final String title;
        final String body;

        StatusCopy(String title, String body) {
            this.title = title;
            this.body = body;
        }
    }

    /** Returns the status copy for the game page status card. */
    static StatusCopy statusCopy(boolean asleep) {
        if (asleep) {
            return new StatusCopy(STATUS_ASLEEP_TITLE, STATUS_ASLEEP_BODY);
        }
        return new StatusCopy(STATUS_READY_TITLE, STATUS_READY_BODY);
    }

    /** Returns the bold status title for the game page status card. */
    static String statusTitle(boolean asleep) {
        return asleep ? STATUS_ASLEEP_TITLE : STATUS_READY_TITLE;
    }

    /** Returns the muted status body for the game page status card. */
    static String statusBody(boolean asleep) {
        return asleep ? STATUS_ASLEEP_BODY : STATUS_READY_BODY;
    }

    /**
     * Whether Wake is offered: the PC did not answer, this phone knows an address to wake it with, and it
     * is on the home network (a wake packet goes nowhere from anywhere else). The TV's rule.
     */
    static boolean asleep(boolean pcAnswered, boolean canWake, boolean onHomeNetwork) {
        return HoldOptions.wakeOffered(pcAnswered, canWake, onHomeNetwork);
    }

    /** True when Wake would work if the phone were on the home Wi-Fi: say so instead of offering it. */
    static boolean awayHint(boolean pcAnswered, boolean canWake, boolean onHomeNetwork) {
        return !pcAnswered && canWake && !onHomeNetwork;
    }

    enum WakeAction { NONE, WAKE, AWAY, NO_ADDRESS, CANNOT }

    /** What pressing Wake does. */
    static WakeAction wakeAction(boolean pcAnswered, boolean canWake, boolean onHomeNetwork) {
        return wakeAction(pcAnswered, canWake, onHomeNetwork, false);
    }

    /** As above; cannotWake (the PC said it cannot be woken) wins over every other answer. */
    static WakeAction wakeAction(boolean pcAnswered, boolean canWake, boolean onHomeNetwork, boolean cannotWake) {
        if (pcAnswered) return WakeAction.NONE;
        if (cannotWake) return WakeAction.CANNOT;
        if (!onHomeNetwork) return WakeAction.AWAY;
        return canWake ? WakeAction.WAKE : WakeAction.NO_ADDRESS;
    }

    /** The line shown for a wake that cannot start, or null when it can. */
    static String wakeRefusal(WakeAction action) {
        switch (action) {
            case AWAY: return WAKE_AWAY;
            case NO_ADDRESS: return WAKE_NO_ADDRESS;
            case CANNOT: return WAKE_CANNOT;
            default: return null;
        }
    }

    // ---------------------------------------------------------------- Home PC card

    /** The PC card when the PC did not answer: a title, a line under it, and its one button (null: none). */
    static final class Card {
        final String title;
        final String line;
        final Act act;

        Card(String title, String line, Act act) {
            this.title = title;
            this.line = line;
            this.act = act;
        }
    }

    static Card homeCard(boolean asleep, String lastSeen, boolean awayHint) {
        return homeCard(asleep, lastSeen, awayHint, false);
    }

    /** cannotWake: the PC said it cannot be woken, so the card says so instead of offering Wake. */
    static Card homeCard(boolean asleep, String lastSeen, boolean awayHint, boolean cannotWake) {
        String seen = lastSeen == null || lastSeen.isEmpty() ? "" : lastSeen;
        if (cannotWake) {
            return new Card("Your PC is not answering", (seen.isEmpty() ? "" : seen + ". ") + WAKE_CANNOT, Act.RETRY);
        }
        if (asleep) {
            return new Card("Your PC is asleep", seen.isEmpty() ? "Tap Wake to turn it on" : seen, Act.WAKE);
        }
        String line = seen.isEmpty() ? "It may be off, or not on this network" : seen;
        if (awayHint) line = line + ". " + WAKE_AWAY;
        return new Card("Your PC is not answering", line, Act.RETRY);
    }

    /** What the card's button says: the card is short, so Wake is one word. */
    static String cardButton(Act act) {
        return act == Act.WAKE ? "Wake" : act.label;
    }

    // ---------------------------------------------------------------- Last seen

    /**
     * "last seen 6:12 PM" (12-hour with AM or PM, in {@code zone}); on another day "last seen 13 Oct, 6:12 PM".
     * Empty when the PC was never seen.
     */
    static String lastSeen(long seenMs, long nowMs, TimeZone zone) {
        if (seenMs <= 0) return "";
        String time = KynthosClock.format(seenMs, zone);
        Calendar seen = Calendar.getInstance(zone);
        seen.setTimeInMillis(seenMs);
        Calendar now = Calendar.getInstance(zone);
        now.setTimeInMillis(nowMs);
        boolean sameDay = seen.get(Calendar.YEAR) == now.get(Calendar.YEAR)
                && seen.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR);
        if (sameDay) return "last seen " + time;
        String[] months = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
        return "last seen " + seen.get(Calendar.DAY_OF_MONTH) + " " + months[seen.get(Calendar.MONTH)] + ", " + time;
    }
}
