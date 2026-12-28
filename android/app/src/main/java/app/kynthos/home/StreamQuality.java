package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import app.kynthos.home.StreamPlan.Step;

import java.util.List;

/**
 * Auto quality (round-9-stream-tools.html, frame 5) on top of the stream plan (StreamPlan), kept
 * conservative: the protocol cannot change a running stream, so this only decides the step (height,
 * frame rate and bitrate together) the NEXT stream starts at.
 * <ul>
 * <li>A stream that kept losing frames (or missing its frame rate) learns one rung leaner along
 * the ladder. The phone says so once, with Undo.</li>
 * <li>Three clean streams in a row, or one long clean stream, step the learned step one rung back
 * up, never above the cap (the chosen preset).</li>
 * <li>A step locked on the quick panel's ladder wins over all of it (see StreamChoice).</li>
 * </ul>
 * Learned steps are kept per network key (StreamChoice), because each network has its own cap.
 */
public final class StreamQuality {
    /** The lowest bitrate a step may carry: low enough to show the plan's leanest rungs (1.2, 2.5 and 3.5 Mb/s) truthfully. */
    static final int MIN_KBPS = 1_000;
    static final int MAX_KBPS = 80_000;
    static final int ROUND_KBPS = 500;
    /** A window of this many one-second samples is judged for a step down. */
    static final int WINDOW = 30;
    /** A window with this many struggling seconds steps down. */
    static final int DOWN_AT = 10;
    /** A stream needs this many clean seconds, and none struggling, to step up. */
    static final int UP_AFTER = 180;
    /** Loss above this share, or under 80 % of the arrived frames shown, is struggling. */
    static final float LOSS_STRUGGLE_PERCENT = 2f;
    static final float FPS_STRUGGLE_SHARE = 0.8f;
    /** The first seconds of a stream are not judged (start-up is rough on any link). */
    static final int WARMUP_SECONDS = 10;

    /** A game's own quality choices (GameQuality): Smooth and Balanced; Sharp is the TV ladder's best rung. */
    static final int SMOOTH_KBPS = 8_000;
    static final int BALANCED_KBPS = 15_000;
    /** A learned step moves one rung back up after this many clean streams in a row. */
    static final int CLEAN_STREAMS_TO_STEP_UP = 3;
    /** A stream this long with no struggling second counts as clean. */
    static final int CLEAN_STREAM_SECONDS = 60;

    private static final String PREFS = "kynthos_stream_quality";
    private static final String KEY_VERSION = "app_version";
    private static final String KEY_CLEAN = "clean_";
    private static final String KEY_AUTO = "auto";

    private StreamQuality() {}

    public enum Verdict { HOLD, DOWN, UP }

    /**
     * What the stream that started last ran at: its plan step, the cap that step came from and what
     * was really asked of the host (a game's own ceiling and 120 fps change the bitrate and rate).
     */
    private static final class Run {
        final Step step;
        final Step cap;
        final Step sent;
        final boolean batterySaverActive;
        final int normalFps;

        Run(Step step, Step cap, Step sent, boolean batterySaverActive, int normalFps) {
            this.step = step;
            this.cap = cap;
            this.sent = sent;
            this.batterySaverActive = batterySaverActive;
            this.normalFps = normalFps;
        }
    }

    private static volatile Run run;

    // ------------------------------------------------------------ pure logic

    /** Struggling: one rung leaner than the step the stream ran at (the same step at the bottom). */
    static Step learnDown(List<Step> ladder, Step running) {
        return StreamPlan.lowerStep(ladder, running);
    }

    /**
     * One rung back up from a learned step; null when that reaches the cap, or when the next rung
     * would pass it (a custom cap between rungs), so there is nothing left to learn.
     */
    static Step learnUp(List<Step> ladder, Step learned, Step cap) {
        Step up = StreamPlan.higherStep(ladder, learned, cap);
        return !up.equals(learned) && StreamPlan.isLeaner(up, cap) ? up : null;
    }

    /** Learned steps are kept per app version: a new build starts fresh. */
    static boolean versionChanged(String saved, String current) {
        return saved == null || !saved.equals(current);
    }

    /** The count of clean streams in a row after this one ends. A struggling stream resets it. */
    static int cleanStreak(int before, boolean clean) {
        return clean ? before + 1 : 0;
    }

    static boolean shouldStepUp(int cleanStreak) {
        return cleanStreak >= CLEAN_STREAMS_TO_STEP_UP;
    }

    /** What one finished stream does to the learned step and the clean count. */
    static final class End {
        final int streak;
        final boolean stepUp;

        End(int streak, boolean stepUp) {
            this.streak = streak;
            this.stepUp = stepUp;
        }
    }

    /**
     * The one decision at the end of a stream: a long clean stream (verdict UP) or the third clean
     * stream in a row moves a learned step up, but never both, so it is at most one rung per stream.
     * Stepping up restarts the clean count; with nothing learned there is nothing to step up.
     */
    static End endOfStream(Verdict verdict, int streakBefore, boolean clean, boolean hasLearned) {
        int streak = cleanStreak(streakBefore, clean);
        boolean up = hasLearned && (verdict == Verdict.UP || shouldStepUp(streak));
        return new End(up ? 0 : streak, up);
    }

    /** Auto quality learns only when it is on and no step is locked on the quick panel. */
    static boolean canLearn(boolean auto, Step locked) {
        return auto && locked == null;
    }

    static int clamp(int kbps) {
        return Math.max(MIN_KBPS, Math.min(MAX_KBPS, kbps));
    }

    /**
     * Is this second of the stream struggling in a way a lower bitrate can help? Frames the host
     * never sent (a frame limiter under the requested rate) are not: only loss, frames the screen
     * dropped after they arrived, or nothing arriving at all.
     */
    static boolean isStruggling(StreamStats.Snapshot s) {
        return isNetworkStruggling(s) || StreamStats.renderedShare(s) < FPS_STRUGGLE_SHARE;
    }

    /** The part of {@link #isStruggling} that a lower bitrate answers by itself; a device too slow for the picture is not. */
    static boolean isNetworkStruggling(StreamStats.Snapshot s) {
        return s.lossPercent >= LOSS_STRUGGLE_PERCENT || StreamStats.stalled(s);
    }

    /** Struggling in a way that needs advice or a smaller picture; {@code coping} = the rate still has room to go down. */
    static boolean needsHelp(StreamStats.Snapshot s, boolean coping) {
        return isStruggling(s) && !(coping && isNetworkStruggling(s));
    }

    /**
     * Collects one second of the stream at a time and says when to step down (mid-stream, on a
     * full window) or up (at the end, after a long clean stream). Not thread safe: UI thread only.
     */
    static final class Tracker {
        private final boolean[] window = new boolean[WINDOW];
        private int windowCount;
        private int total;
        private int struggling;
        private final int warmupSeconds;

        Tracker() {
            this(WARMUP_SECONDS);
        }

        Tracker(int warmupSeconds) {
            this.warmupSeconds = warmupSeconds;
        }

        /**
         * Adds a second. Returns DOWN when the latest full window struggled, else HOLD. The first seconds of a
         * stream (decoder and link starting up) never count as struggling: they made a good home link learn a
         * leaner step from its very first stream (S24, 2026-11-28).
         */
        Verdict record(boolean isStruggling) {
            if (total < warmupSeconds) isStruggling = false;
            total++;
            if (isStruggling) struggling++;
            window[windowCount++] = isStruggling;
            if (windowCount < WINDOW) return Verdict.HOLD;
            int bad = 0;
            for (boolean b : window) if (b) bad++;
            windowCount = 0;
            return bad >= DOWN_AT ? Verdict.DOWN : Verdict.HOLD;
        }

        /** What the whole stream says about the next start; call once at the end. */
        Verdict finish() {
            return total >= UP_AFTER && struggling == 0 ? Verdict.UP : Verdict.HOLD;
        }

        int seconds() {
            return total;
        }

        /** Long enough to judge, and not one struggling second. */
        boolean isClean() {
            return total >= CLEAN_STREAM_SECONDS && struggling == 0;
        }
    }

    // ------------------------------------------------------------ saved state

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean isAuto(Context c) {
        StreamMigration.run(c);
        return prefs(c).getBoolean(KEY_AUTO, true);
    }

    /** True when this stream may teach Auto quality: it is on, and nothing is locked on the quick panel. */
    static boolean canLearn(Context c) {
        return canLearn(isAuto(c), StreamChoice.locked(c, StreamChoice.network(c)));
    }

    static void setAuto(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_AUTO, on).apply();
    }

    /** Forgets every learned step when the app version is not the one that learned them. */
    static void syncVersion(Context c) {
        String now = appVersion(c);
        SharedPreferences p = prefs(c);
        if (!versionChanged(p.getString(KEY_VERSION, null), now)) return;
        SharedPreferences.Editor e = p.edit().putString(KEY_VERSION, now);
        for (String k : p.getAll().keySet()) {
            if (k.startsWith(KEY_CLEAN)) e.remove(k);
        }
        e.apply();
        SharedPreferences choice = StreamChoice.prefs(c);
        SharedPreferences.Editor ce = choice.edit();
        for (String k : choice.getAll().keySet()) {
            if (k.startsWith(StreamChoice.KEY_LEARNED)) ce.remove(k);
        }
        ce.apply();
    }

    private static String appVersion(Context c) {
        try {
            android.content.pm.PackageInfo i = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return i.versionName + "/" + androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(i);
        } catch (Exception e) {
            return "unknown";
        }
    }

    // ------------------------------------------------------------ starting and judging a stream

    /**
     * The step a stream starts at under this cap. Auto quality adds the learned step and the link
     * limit; a step locked on the quick panel always counts. With Auto off, only the cap and the lock.
     */
    static Step start(Context c, String profile, boolean isTv, Step cap) {
        boolean auto = isAuto(c);
        Step locked = StreamChoice.locked(c, StreamChoice.network(c));
        Step learned = auto ? StreamChoice.learned(c, profile) : null;
        int downlink = auto ? StreamChoice.downlinkKbps(c) : 0;
        return StreamPlan.startStep(StreamProfile.ladder(c), cap, learned, locked, downlink);
    }

    /** Remembers the step the stream just started at (and what was really sent), for the verdict at its end. */
    static void remember(Step step, Step cap, Step sent) {
        remember(step, cap, sent, false, sent != null ? sent.fps : 60);
    }

    /** Remembers the step plus whether battery saver throttled the stream and its normal FPS ceiling. */
    static void remember(Step step, Step cap, Step sent, boolean batterySaverActive, int normalFps) {
        run = new Run(step, cap, sent, batterySaverActive, normalFps);
    }

    /** True when the running stream has a leaner picture than its profile, and not because of the battery saver. */
    static boolean runsBelowCap() {
        Run r = run;
        return r != null && !r.batterySaverActive && r.cap != null && StreamPlan.isLeaner(r.step, r.cap);
    }

    public static boolean wasBatterySaverActive() {
        Run r = run;
        return r != null && r.batterySaverActive;
    }

    public static int normalFps() {
        Run r = run;
        return r != null && r.normalFps > 0 ? r.normalFps : 60;
    }

    /**
     * The stream shown on an external display is asked for that display's size and refresh rate
     * (Game.java), not the plan's: this records what was really asked for after that override, so the pill
     * and the ladder's "now" row name the real size. Does nothing before a stream was remembered.
     */
    public static void rememberActualSize(int height, int fps) {
        Run r = run;
        if (r == null || r.sent == null) return;
        run = new Run(r.step, r.cap, withActualSize(r.sent, height, fps), r.batterySaverActive, r.normalFps);
    }

    /** The same step at another height and frame rate (bitrate and shape stay). Ignores sizes that are not real. */
    static Step withActualSize(Step sent, int height, int fps) {
        if (height <= 0 || fps <= 0) return sent;
        return new Step(height, fps, sent.kbps, sent.shape);
    }

    /** The step the running stream started at, or null before any stream. For "next start" text. */
    static Step runningStep() {
        Run r = run;
        return r == null ? null : r.step;
    }

    /**
     * What the running stream really asked for: its height, frame rate and bitrate after a game's
     * ceiling and 120 fps, or null before any stream. Names what the pill and the ladder's "now"
     * row show.
     */
    static Step sentStep() {
        Run r = run;
        return r == null ? null : r.sent;
    }

    /**
     * Judges a finished stream for the next start: moves a learned step at most one rung up (after a
     * long clean stream or the third clean one in a row) and keeps the clean count. Nothing happens
     * while a step is locked. Returns true when the learned step went up.
     */
    static boolean endStream(Context c, String profile, Verdict verdict, boolean clean) {
        syncVersion(c);
        if (!canLearn(c)) return false;
        SharedPreferences p = prefs(c);
        End end = endOfStream(verdict, p.getInt(KEY_CLEAN + profile, 0), clean,
                StreamChoice.learned(c, profile) != null);
        p.edit().putInt(KEY_CLEAN + profile, end.streak).apply();
        if (end.stepUp) stepUp(c, profile);
        return end.stepUp;
    }

    /**
     * Learns one rung leaner for the next start, mid-stream, after a struggling window. Returns the
     * step the next start will use, or null when nothing changed (Auto off, a step locked, or already
     * at the leanest). Stepping up happens only at the end of a stream, in {@link #endStream}.
     */
    static Step applyVerdict(Context c, String profile, Verdict v) {
        if (v != Verdict.DOWN || !canLearn(c)) return null;
        Run r = run;
        if (r == null) return null;
        Step lower = learnDown(StreamProfile.ladder(c), r.step);
        if (lower.equals(r.step)) return null;
        StreamChoice.setLearned(c, profile, lower);
        LiveBitrate.markLearned(c, profile);
        return lower;
    }

    /**
     * The picture for a link that carries {@code linkKbps}. The rate follows the link by itself, so the picture may be
     * planned a little above it; what matters is the frame rate, which sets the least a stream can send.
     */
    static Step stepForRate(List<Step> ladder, int linkKbps) {
        for (Step s : ladder) if (s.kbps <= linkKbps * 17 / 10) return s;
        return ladder.get(ladder.size() - 1);
    }

    /** Learns {@link #stepForRate} for the next start when it is leaner than what ran; null when it is not. */
    static Step learnForRate(Context c, String profile, int linkKbps) {
        Run r = run;
        if (r == null || !canLearn(c)) return null;
        Step next = stepForRate(StreamProfile.ladder(c), linkKbps);
        if (!StreamPlan.isLeaner(next, r.step)) return null;
        StreamChoice.setLearned(c, profile, next);
        LiveBitrate.markLearned(c, profile);
        return next;
    }

    /** Moves the learned step one rung up; null when there is none to move. */
    private static Step stepUp(Context c, String profile) {
        Step learned = StreamChoice.learned(c, profile);
        Run r = run;
        if (learned == null || r == null) return null;
        Step up = learnUp(StreamProfile.ladder(c), learned, r.cap);
        StreamChoice.setLearned(c, profile, up);
        return up == null ? r.cap : up;
    }
}
