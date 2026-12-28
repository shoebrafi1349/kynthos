package app.kynthos.home;

import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The Tonight row's state (round 25), as one immutable value: which mode is shown (Watch or Play), the
 * last picks for each mode and when they were fetched, and whether a refresh is running. Every change
 * returns a new state. Cached picks show at once; they refresh in the background at most once an hour
 * and whenever Home opens after a stream. With no picks the row is hidden (also when the PC is off).
 * Watch is hidden when no apps can be read, and Play is then the default.
 */
final class TonightState {
    enum Mode {
        WATCH("watch"), PLAY("play");

        final String wire;

        Mode(String wire) {
            this.wire = wire;
        }

        static Mode fromWire(String s) {
            return "watch".equals(s) ? WATCH : PLAY;
        }
    }

    /** What the row looks like now. */
    enum Display { HIDDEN, SHOWING, REFRESHING }

    /** One suggestion: a title, a short reason, and about how many minutes it takes (0 when unknown). */
    static final class Pick {
        final String title;
        final String why;
        final int minutes;

        Pick(String title, String why, int minutes) {
            this.title = title == null ? "" : title;
            this.why = why == null ? "" : why;
            this.minutes = Math.max(0, minutes);
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Pick)) return false;
            Pick p = (Pick) o;
            return title.equals(p.title) && why.equals(p.why) && minutes == p.minutes;
        }

        @Override
        public int hashCode() {
            return title.hashCode() * 31 + why.hashCode() + minutes;
        }
    }

    /** Cached picks are asked for again no sooner than this (the PC keeps them for the same hour). */
    static final long REFRESH_MS = 3_600_000L;
    /** The most cards the row shows. */
    static final int MAX_CARDS = 5;

    final Mode mode;
    final boolean watchAvailable;
    private final List<Pick> watch;
    private final List<Pick> play;
    private final long watchAt;
    private final long playAt;
    /** The mode a refresh is running for, or null. */
    private final Mode refreshing;
    /** Titles the person turned down this session (never saved); the PC is asked to leave them out. */
    private final List<String> excluded;
    /** The title of the card being swapped for another pick right now, or null. */
    private final String replacing;

    private TonightState(Mode mode, boolean watchAvailable, List<Pick> watch, List<Pick> play,
                            long watchAt, long playAt, Mode refreshing, List<String> excluded, String replacing) {
        this.mode = mode;
        this.watchAvailable = watchAvailable;
        this.watch = watch;
        this.play = play;
        this.watchAt = watchAt;
        this.playAt = playAt;
        this.refreshing = refreshing;
        this.excluded = excluded;
        this.replacing = replacing;
    }

    static TonightState start(Mode wanted, boolean watchAvailable) {
        return new TonightState(wanted == null ? Mode.PLAY : wanted, watchAvailable,
                Collections.<Pick>emptyList(), Collections.<Pick>emptyList(), 0L, 0L, null,
                Collections.<String>emptyList(), null);
    }

    /** The mode in force: Watch needs readable apps, so without them it is Play. */
    Mode effectiveMode() {
        return mode == Mode.WATCH && !watchAvailable ? Mode.PLAY : mode;
    }

    /** The Watch / Play switch is drawn only when there is a choice. */
    boolean showSwitch() {
        return watchAvailable;
    }

    List<Pick> picks() {
        List<Pick> all = effectiveMode() == Mode.WATCH ? watch : play;
        return all.size() <= MAX_CARDS ? all : all.subList(0, MAX_CARDS);
    }

    long fetchedAt() {
        return effectiveMode() == Mode.WATCH ? watchAt : playAt;
    }

    Display display() {
        if (picks().isEmpty()) return Display.HIDDEN;
        return refreshing == effectiveMode() ? Display.REFRESHING : Display.SHOWING;
    }

    /**
     * Whether to ask the PC now: never while this mode is already being asked; yes when Home opens after
     * a stream; yes with nothing fetched yet; yes once the picks are an hour old (or the clock went back).
     */
    boolean shouldRefresh(long nowMs, boolean afterStream) {
        Mode m = effectiveMode();
        if (refreshing == m) return false;
        if (afterStream) return true;
        long at = fetchedAt();
        if (at <= 0L) return true;
        return nowMs < at || nowMs - at >= REFRESH_MS;
    }

    /** A new mode starts a new session of turned-down titles. */
    TonightState withMode(Mode next) {
        if (next == mode) return this;
        return new TonightState(next, watchAvailable, watch, play, watchAt, playAt, refreshing,
                Collections.<String>emptyList(), null);
    }

    TonightState withWatchAvailable(boolean available) {
        return new TonightState(mode, available, watch, play, watchAt, playAt, refreshing, excluded, replacing);
    }

    TonightState refreshStarted() {
        return new TonightState(mode, watchAvailable, watch, play, watchAt, playAt, effectiveMode(), excluded, replacing);
    }

    /** An answer for {@code answered}; {@code fetchedAtMs} is when the PC made it (now minus its age). */
    TonightState refreshed(Mode answered, List<Pick> picks, long fetchedAtMs) {
        List<Pick> copy = Collections.unmodifiableList(new ArrayList<>(picks));
        Mode still = refreshing == answered ? null : refreshing;
        if (answered == Mode.WATCH) {
            return new TonightState(mode, watchAvailable, copy, play, fetchedAtMs, playAt, still, excluded, replacing);
        }
        return new TonightState(mode, watchAvailable, watch, copy, watchAt, fetchedAtMs, still, excluded, replacing);
    }

    /** A 429, 502, 503 or any other failure: the row stays quiet and keeps whatever it already had. */
    TonightState refreshFailed() {
        return new TonightState(mode, watchAvailable, watch, play, watchAt, playAt, null, excluded, null);
    }

    /** When the PC made an answer it served {@code ageSeconds} after it was made. */
    static long madeAt(long nowMs, long ageSeconds) {
        return Math.max(0L, nowMs - Math.max(0L, ageSeconds) * 1000L);
    }

    /** True when the two states would draw the same row (so a background refresh need not redraw). */
    boolean sameRow(TonightState o) {
        return o != null && effectiveMode() == o.effectiveMode() && showSwitch() == o.showSwitch()
                && picks().equals(o.picks()) && display() == o.display()
                && java.util.Objects.equals(replacing, o.replacing);
    }

    // ---------------------------------------------------------------- Ask for another (hold OK on a card)

    /** The titles to leave out when asking the PC, in the order they were turned down. */
    List<String> excludedTitles() {
        return excluded;
    }

    /** The title of the card that is being swapped, or null. */
    String replacingTitle() {
        return replacing;
    }

    /** Hold OK is taken while a swap runs, and only on a card that is on show. */
    boolean canAskAnother(String title) {
        if (replacing != null || title == null) return false;
        for (Pick p : picks()) {
            if (p.title.equals(title)) return true;
        }
        return false;
    }

    /** The person turned {@code title} down: remember it for the session and mark its card as being swapped. */
    TonightState askingAnother(String title) {
        if (!canAskAnother(title)) return this;
        List<String> next = new ArrayList<>(excluded);
        if (!isExcluded(title)) next.add(title);
        return new TonightState(mode, watchAvailable, watch, play, watchAt, playAt, refreshing,
                Collections.unmodifiableList(next), title);
    }

    /**
     * The PC's answer to an ask for another: the first returned pick that is neither turned down nor
     * already on a card takes the place of {@code title}'s card; the other cards and the fetch time stay.
     * With nothing new the card stays as it was.
     */
    TonightState replaced(Mode answered, String title, List<Pick> fresh) {
        if (replacing == null || !replacing.equals(title)) return this;
        List<Pick> current = answered == Mode.WATCH ? watch : play;
        Pick chosen = null;
        for (Pick p : fresh) {
            if (!isExcluded(p.title) && !hasTitle(current, p.title)) {
                chosen = p;
                break;
            }
        }
        List<Pick> copy = new ArrayList<>(current);
        for (int i = 0; chosen != null && i < copy.size(); i++) {
            if (copy.get(i).title.equals(title)) {
                copy.set(i, chosen);
                break;
            }
        }
        List<Pick> out = Collections.unmodifiableList(copy);
        if (answered == Mode.WATCH) {
            return new TonightState(mode, watchAvailable, out, play, watchAt, playAt, refreshing, excluded, null);
        }
        return new TonightState(mode, watchAvailable, watch, out, watchAt, playAt, refreshing, excluded, null);
    }

    /** The swap failed (429, 502, offline): the card stays, and the title stays turned down. */
    TonightState replaceFailed() {
        return new TonightState(mode, watchAvailable, watch, play, watchAt, playAt, refreshing, excluded, null);
    }

    /** "Ask for another" card: every pick on show is turned down for the session, so the next set is all new. */
    TonightState withPicksExcluded() {
        List<String> next = new ArrayList<>(excluded);
        for (Pick p : picks()) {
            if (!isExcluded(p.title)) next.add(p.title);
        }
        return new TonightState(mode, watchAvailable, watch, play, watchAt, playAt, refreshing,
                Collections.unmodifiableList(next), null);
    }

    /** Home opened after a stream: the turned-down titles are forgotten. */
    TonightState withExcludedCleared() {
        if (excluded.isEmpty() && replacing == null) return this;
        return new TonightState(mode, watchAvailable, watch, play, watchAt, playAt, refreshing,
                Collections.<String>emptyList(), null);
    }

    private boolean isExcluded(String title) {
        for (String e : excluded) {
            if (e.equalsIgnoreCase(title)) return true;
        }
        return false;
    }

    private static boolean hasTitle(List<Pick> l, String title) {
        for (Pick p : l) {
            if (p.title.equalsIgnoreCase(title)) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- Saved copy (so a cold start shows the last picks)

    private static final class Saved {
        String mode;
        PickDto[] watch;
        PickDto[] play;
        long watchAt;
        long playAt;
    }

    private static final class PickDto {
        String title;
        String why;
        int minutes;
    }

    String toJson() {
        Saved s = new Saved();
        s.mode = mode.wire;
        s.watch = dtos(watch);
        s.play = dtos(play);
        s.watchAt = watchAt;
        s.playAt = playAt;
        return new Gson().toJson(s);
    }

    /** A saved copy back as a state; anything unreadable starts empty. */
    static TonightState fromJson(String json, Mode fallbackMode, boolean watchAvailable) {
        TonightState empty = start(fallbackMode, watchAvailable);
        if (json == null || json.isEmpty()) return empty;
        try {
            Saved s = new Gson().fromJson(json, Saved.class);
            if (s == null) return empty;
            Mode m = s.mode == null ? fallbackMode : Mode.fromWire(s.mode);
            return new TonightState(m, watchAvailable, picks(s.watch), picks(s.play),
                    Math.max(0L, s.watchAt), Math.max(0L, s.playAt), null, Collections.<String>emptyList(), null);
        } catch (RuntimeException e) {
            return empty;
        }
    }

    private static PickDto[] dtos(List<Pick> l) {
        PickDto[] out = new PickDto[l.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = new PickDto();
            out[i].title = l.get(i).title;
            out[i].why = l.get(i).why;
            out[i].minutes = l.get(i).minutes;
        }
        return out;
    }

    private static List<Pick> picks(PickDto[] d) {
        List<Pick> out = new ArrayList<>();
        if (d != null) {
            for (PickDto p : d) {
                if (p != null && p.title != null && !p.title.isEmpty()) out.add(new Pick(p.title, p.why, p.minutes));
            }
        }
        return Collections.unmodifiableList(out);
    }

    // ---------------------------------------------------------------- Small rules

    /** Free time to ask for by the hour of the day on the TV (0 to 23): later in the evening, less. */
    static int freeMinutes(int hourOfDay) {
        if (hourOfDay >= 23 || hourOfDay < 5) return 45;
        if (hourOfDay >= 21) return 90;
        return 120;
    }

    /** The minutes badge on a card: "40 MIN", "2 H", "1 H 30 M"; empty when unknown. */
    static String minutesBadge(int minutes) {
        if (minutes <= 0) return "";
        if (minutes < 60) return minutes + " MIN";
        int h = minutes / 60;
        int m = minutes % 60;
        return m == 0 ? h + " H" : h + " H " + m + " M";
    }

    /**
     * Which app a Watch pick opens a search in: the first app whose name the pick mentions, else the
     * first one. {@code appLabels} is in the order the TV shows them. -1 when there are none.
     */
    static int appForPick(String title, String why, List<String> appLabels) {
        if (appLabels == null || appLabels.isEmpty()) return -1;
        String text = ((title == null ? "" : title) + " " + (why == null ? "" : why)).toLowerCase(java.util.Locale.ROOT);
        for (int i = 0; i < appLabels.size(); i++) {
            String l = appLabels.get(i) == null ? "" : appLabels.get(i).toLowerCase(java.util.Locale.ROOT).trim();
            if (l.length() >= 3 && text.contains(l)) return i;
        }
        return 0;
    }
}
