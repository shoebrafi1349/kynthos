package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import app.kynthos.stream.nvstream.jni.MoonBridge;
import app.kynthos.stream.utils.TrafficStatsHelper;

import java.io.FileNotFoundException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Keeps a running stream inside what the link carries: once a second it feeds {@link BitrateGovernor} and tells
 * the PC the new rate ({@code /bitrate}, Vibepollo 2.x). It also notices early that the PC ended the stream: the
 * PC gives up after about 5 s without an answer, the stream engine only after 10 s more.
 * A host without the command keeps its fixed rate, as before.
 *
 * <p>A change needs a connection, and on a full link a new one takes seconds, so one is always kept open and ready.
 *
 * <p>Main thread only, except the connections themselves.
 */
public final class LiveBitrate {
    private static final String TAG = "LiveBitrate";
    private static final String PREFS = "kynthos_live_bitrate";
    private static final String KEY_WORKS = "works_";
    private static final String KEY_GOOD = "good_";

    private static final long TICK_MS = 1_000;
    /** Loss figures older than this say nothing about now. */
    private static final long STATS_FRESH_MS = 2_000;
    /** The numbers do not count while a change waits for a connection, but not for longer than this. */
    private static final long WAITING_MS = 4_000;
    private static final long RETRY_MS = 1_000;
    /** The PC closes a connection that stays silent for 5 s; a fresh one takes over before that. */
    private static final long LINE_MS = 4_000;
    /** From this round trip on, full pictures are asked for once per round trip and not with every lost one. */
    private static final int SLOW_RTT_MS = 300;
    private static final int MAX_PACE_MS = 4_000;
    /** At the lowest rate with this much queued for this long, only a lighter picture and a fresh start help. */
    private static final int STUCK_RTT_MS = 1_000;
    private static final int STUCK_SECONDS = 8;
    /** Refusals in a row before this stream stops asking. */
    private static final int MAX_REFUSALS = 5;
    /** Streams shorter than this say nothing about the network. */
    private static final long MIN_LEARN_MS = 30_000;
    /** Bytes in a video packet; the stream engine itself uses small ones away from home. */
    private static final int HOME_PACKET = 1392;
    private static final int AWAY_PACKET = 1024;
    /** How old the measured speed of a full link may be to choose a picture by it. */
    private static final long MEASURED_MS = 60_000;
    /** Below this share of the plan the picture is too big for the rate. */
    private static final float COPING_SHARE = 0.4f;
    private static final long AFTER_DROP_MS = 120_000;
    /** No advice about the connection for this long after a rejoin. */
    private static final long REJOIN_QUIET_MS = 30_000;
    /** A smaller picture that a bad moment taught is forgotten after this: networks get better too. */
    static final long FORGET_MS = 300_000;
    private static final String KEY_LEARNED_AT = "learned_at_";
    /** At full rate for this long, the next start gets its full picture back. */
    private static final int FULL_SECONDS = 20;

    /** Opens a connection to the PC that carries one change. Both calls block. */
    public interface Opener {
        Line open() throws Exception;
    }

    public interface Line {
        void send(int encoderKbps) throws Exception;

        void close();
    }

    // What the start of the stream decided, for the stream that follows (one stream at a time).
    private static int plannedCapKbps;
    private static int afterDropKbps;
    private static long afterDropAt;
    private static volatile boolean coping;

    private final Context context;
    private final Opener opener;
    private final LongSupplier lastFrameAt;
    private final BooleanSupplier canRejoin;
    private final Runnable onPcGone;
    private final Runnable onGoodAgain;
    private final BitrateGovernor governor;
    private final String pcId;
    private final String netKey;
    private final int capKbps;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newCachedThreadPool();
    private final PcGone gone = new PcGone();
    private final long startedAt = SystemClock.uptimeMillis();

    private boolean running = true;
    private boolean dropped;
    private boolean supported = true;
    private int sentKbps;
    private Line line;
    private long lineAt;
    private boolean opening;
    private long waitingSince;
    private long retryAt;
    private int fullSeconds;
    private int stuckSeconds;
    private int refusals;
    private float lossPercent = -1;
    private long statsAt;
    private long lastRxBytes = -1;
    private long lastTickAt;

    /**
     * The rate to start this stream with, at most {@code capKbps}. Away from home it starts low and climbs, but only
     * with a PC that is known to take changes: without them a low start would stay low.
     */
    static int planStart(Context c, int stepKbps, int profileKbps) {
        // A smaller picture may still use the whole profile's rate, so it looks as good as the link allows.
        int capKbps = works(c) ? Math.max(stepKbps, profileKbps) : stepKbps;
        plannedCapKbps = capKbps;
        if (afterDropAt > 0 && SystemClock.uptimeMillis() - afterDropAt < AFTER_DROP_MS && works(c)) {
            return Math.min(capKbps, afterDropKbps);
        }
        if (!works(c)) return stepKbps;
        int good = prefs(c).getInt(KEY_GOOD + StreamChoice.currentNetKey(c), 0);
        return BitrateGovernor.startKbps(StreamProfile.atHome(c) || KynthosTv.isTv(c), capKbps, good);
    }

    /**
     * Forgets a smaller picture learned in a bad moment more than {@link #FORGET_MS} ago. Only for a PC that takes
     * changes: there the rate itself follows the link, so the picture need not stay small to be safe.
     */
    static void forgetOldTrouble(Context c, String profile) {
        if (!works(c)) return;
        long age = System.currentTimeMillis() - prefs(c).getLong(KEY_LEARNED_AT + profile, 0);
        if (age >= 0 && age < FORGET_MS) return;
        if (StreamChoice.learned(c, profile) != null) StreamChoice.setLearned(c, profile, null);
    }

    /** A smaller picture was just learned for this profile. */
    static void markLearned(Context c, String profile) {
        prefs(c).edit().putLong(KEY_LEARNED_AT + profile, System.currentTimeMillis()).apply();
    }

    /** No plan: the stream engine's own settings are used. */
    static void clearPlan() {
        plannedCapKbps = 0;
    }

    /** True while the rate still has room to go down, so nobody needs to be told to pick a smaller picture. */
    static boolean isCoping() {
        // Right after a rejoin the lighter picture is already the answer to the trouble.
        boolean justRejoined = afterDropAt > 0 && SystemClock.uptimeMillis() - afterDropAt < REJOIN_QUIET_MS;
        return coping || justRejoined;
    }

    private static boolean works(Context c) {
        return prefs(c).getBoolean(KEY_WORKS + KynthosPcs.inUseId(c), false);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * Starts watching a stream that just came up.
     *
     * @param startKbps   what the stream was started with
     * @param fps         the stream's frame rate
     * @param lastFrameAt uptime of the last picture that arrived, 0 before the first
     * @param canRejoin   the stream may be joined again by itself; without it a slow stream is left running
     * @param onPcGone    the stream has to be joined again: the PC has ended it, or the link needs a lighter picture
     * @param onGoodAgain the link carries the full rate again, but the picture is still the small one of a bad moment
     */
    public LiveBitrate(Context c, int startKbps, int fps, Opener opener, LongSupplier lastFrameAt,
                       BooleanSupplier canRejoin, Runnable onPcGone, Runnable onGoodAgain) {
        this.context = c.getApplicationContext();
        this.opener = opener;
        this.lastFrameAt = lastFrameAt;
        this.canRejoin = canRejoin;
        this.onPcGone = onPcGone;
        this.onGoodAgain = onGoodAgain;
        this.pcId = KynthosPcs.inUseId(c);
        this.netKey = StreamChoice.currentNetKey(c);
        this.capKbps = Math.max(startKbps, plannedCapKbps);
        this.governor = new BitrateGovernor(startKbps, capKbps,
                BitrateGovernor.floorKbps(fps, "home".equals(netKey) ? HOME_PACKET : AWAY_PACKET));
        // The PC already streams at this rate. With an unknown PC one request finds out whether it takes changes.
        this.sentKbps = works(c) ? startKbps : 0;
        Log.i(TAG, "start " + startKbps + " of " + capKbps + " kbps on " + netKey + " known=" + works(c));
        main.postDelayed(ticker, TICK_MS);
    }

    /** One second of the stream's own numbers. */
    public void onStats(StreamStats.Snapshot s) {
        lossPercent = s.lossPercent;
        statsAt = SystemClock.uptimeMillis();
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            tick();
            if (running) main.postDelayed(this, TICK_MS);
        }
    };

    private void tick() {
        long now = SystemClock.uptimeMillis();
        long frameAt = lastFrameAt.getAsLong();
        long frameAge = frameAt > 0 ? now - frameAt : 0;
        long rx = TrafficStatsHelper.getPackageRxBytes(Process.myUid());
        int receivedKbps = -1;
        if (rx >= 0 && lastRxBytes >= 0 && now > lastTickAt) {
            receivedKbps = (int) ((rx - lastRxBytes) * 8 / (now - lastTickAt));
        }
        lastRxBytes = rx;
        lastTickAt = now;

        if (gone.isGone(frameAge, rx)) {
            Log.w(TAG, "no picture and no data for " + frameAge + " ms: the PC ended the stream");
            onPcGone.run();
            return;
        }
        int rtt = (int) (MoonBridge.getEstimatedRttInfo() >> 32);
        MoonBridge.paceFullPictures(rtt >= SLOW_RTT_MS ? Math.min(rtt * 5 / 4, MAX_PACE_MS) : 0);
        if (!supported || frameAt == 0) return;

        boolean waiting = waitingSince > 0 && now - waitingSince < WAITING_MS;
        if (!waiting) {
            int before = governor.targetKbps();
            float loss = now - statsAt <= STATS_FRESH_MS ? lossPercent : -1;
            int target = governor.tick(now, rtt, loss, frameAge, receivedKbps);
            if (target != before) {
                Log.i(TAG, before + " -> " + target + " kbps (rtt " + rtt + " ms, loss " + loss + "%, picture "
                        + frameAge + " ms ago, received " + receivedKbps + " kbps)");
            }
        }
        coping = governor.targetKbps() > capKbps * COPING_SHARE;
        fullSeconds = governor.targetKbps() >= capKbps ? fullSeconds + 1 : 0;
        if (fullSeconds == FULL_SECONDS) fullAgain();
        boolean stuck = !governor.canGoLower() && rtt >= STUCK_RTT_MS;
        stuckSeconds = stuck ? stuckSeconds + 1 : 0;
        if (stuckSeconds == STUCK_SECONDS && canRejoin.getAsBoolean() && learnSmallerPicture()) {
            Log.w(TAG, "the lowest rate is still too much: joining again with a lighter picture");
            onPcGone.run();
            return;
        }
        sendIfNeeded();
        keepLineReady(now);
    }

    private void fullAgain() {
        afterDropAt = 0;
        String profile = StreamProfile.qualityKey(context);
        Log.i(TAG, "full rate again, learned " + StreamChoice.learned(context, profile) + ", smaller picture "
                + StreamQuality.runsBelowCap());
        if (StreamChoice.learned(context, profile) == null) return;
        StreamChoice.setLearned(context, profile, null);
        if (StreamQuality.runsBelowCap()) onGoodAgain.run();
    }

    private boolean needsSending() {
        int target = governor.targetKbps();
        return Math.abs(target - sentKbps) * 25 >= Math.max(1, sentKbps) || (target == capKbps && sentKbps != capKbps);
    }

    private void sendIfNeeded() {
        long now = SystemClock.uptimeMillis();
        if (!needsSending()) {
            waitingSince = 0;
            return;
        }
        if (waitingSince == 0) waitingSince = now;
        if (now < retryAt) return;
        if (line == null) {
            openLine();
            return;
        }
        final Line use = line;
        line = null;
        final int target = governor.targetKbps();
        final long sentAt = now;
        sentKbps = target; // what is on its way; a failure sets it back
        waitingSince = 0;
        worker.execute(() -> {
            Exception failure = null;
            try {
                use.send(BitrateGovernor.encoderKbps(target));
            } catch (Exception e) {
                failure = e;
            }
            final Exception result = failure;
            main.post(() -> onAnswer(target, sentAt, result));
        });
    }

    /**
     * Once a link is full not even a new connection gets through (measured 2026-12-23: 8 s and no answer), so the one
     * for the first cut has to be there before the trouble.
     */
    private void keepLineReady(long now) {
        if (line != null && now - lineAt >= LINE_MS) {
            final Line old = line;
            line = null;
            worker.execute(old::close);
        }
        if (works(context) && line == null && now >= retryAt) openLine();
    }

    private void openLine() {
        if (opening) return;
        opening = true;
        worker.execute(() -> {
            Line opened = null;
            Exception failure = null;
            try {
                opened = opener.open();
            } catch (Exception e) {
                failure = e;
            }
            final Line result = opened;
            final Exception error = failure;
            if (!main.post(() -> onLine(result, error)) && result != null) result.close();
        });
    }

    private void onLine(Line opened, Exception failure) {
        opening = false;
        if (!running) {
            if (opened != null) new Thread(opened::close).start();
            return;
        }
        if (failure != null) {
            Log.w(TAG, "no connection for changes: " + failure);
            retryAt = SystemClock.uptimeMillis() + RETRY_MS;
            return;
        }
        line = opened;
        lineAt = SystemClock.uptimeMillis();
        // The newest rate goes out, whatever it was when the connection was asked for.
        if (supported) sendIfNeeded();
    }

    private void onAnswer(int target, long sentAt, Exception failure) {
        if (!running) return;
        long now = SystemClock.uptimeMillis();
        if (failure == null) {
            Log.i(TAG, "PC took " + target + " kbps, answered after " + (now - sentAt) + " ms");
            refusals = 0;
            if (!works(context)) prefs(context).edit().putBoolean(KEY_WORKS + pcId, true).apply();
            return;
        }
        Log.w(TAG, "PC did not take " + target + " kbps: " + failure);
        if (sentKbps == target) sentKbps = 0;
        retryAt = now + RETRY_MS;
        boolean missing = failure instanceof FileNotFoundException;
        boolean refused = missing || failure instanceof app.kynthos.stream.nvstream.http.HostHttpResponseException;
        // A slow or lost request says nothing about the PC; the next second tries again with the newest rate.
        if (!refused) return;
        if (missing || ++refusals >= MAX_REFUSALS) {
            supported = false;
            coping = false;
            prefs(context).edit().remove(KEY_WORKS + pcId).apply();
        }
    }

    /** The stream ended. Remembers what this network carried, for the next start. */
    public void stop() {
        if (!running) return;
        running = false;
        coping = false;
        MoonBridge.resetFullPicturePace();
        main.removeCallbacks(ticker); // a connection still being opened reports back and is closed
        final Line last = line;
        line = null;
        if (last != null) worker.execute(last::close);
        worker.shutdown();
        long lasted = SystemClock.uptimeMillis() - startedAt;
        int target = governor.targetKbps();
        Log.i(TAG, "end at " + target + " of " + capKbps + " kbps after " + lasted / 1000 + " s");
        if (dropped || !supported || lasted < MIN_LEARN_MS) return;
        prefs(context).edit().putInt(KEY_GOOD + netKey, target).apply();
        if (governor.everCut() && target < capKbps * COPING_SHARE) learnSmallerPicture();
    }

    /**
     * The connection was lost: the rejoin starts at half the rate that failed, with a picture that fits what the link
     * was seen to carry. The numbers of a stream this short never reach the automatic quality.
     */
    public void onDropped() {
        dropped = true;
        afterDropKbps = Math.max(BitrateGovernor.FLOOR_KBPS, governor.targetKbps() / 2);
        afterDropAt = SystemClock.uptimeMillis();
        prefs(context).edit().putInt(KEY_GOOD + netKey, afterDropKbps).apply();
        learnSmallerPicture();
    }

    /** True when the next start will use a lighter picture than this one. */
    private boolean learnSmallerPicture() {
        int measured = governor.measuredKbps(SystemClock.uptimeMillis(), MEASURED_MS);
        if (measured <= 0) return false; // not a full link: a smaller picture would not have helped
        StreamPlan.Step next = StreamQuality.learnForRate(context, StreamProfile.qualityKey(context), measured);
        if (next == null) return false;
        Log.i(TAG, "the link carried " + measured + " kbps, next start " + next);
        return true;
    }

    /** The rule for "the PC has gone": no picture and next to no data for a while (sound alone is about 12 KB/s). */
    static final class PcGone {
        static final long SILENT_MS = 6_000;
        static final long MAX_BYTES = 4_096;
        private static final long QUIET_FROM_MS = 1_000;
        private long bytesWhenQuiet = -1;

        /** @param rxBytes everything the app received so far, or below 0 when Android cannot say */
        boolean isGone(long frameAgeMs, long rxBytes) {
            if (rxBytes < 0 || frameAgeMs < QUIET_FROM_MS) {
                bytesWhenQuiet = -1;
                return false;
            }
            if (bytesWhenQuiet < 0) bytesWhenQuiet = rxBytes;
            return frameAgeMs >= SILENT_MS && rxBytes - bytesWhenQuiet < MAX_BYTES;
        }
    }
}
