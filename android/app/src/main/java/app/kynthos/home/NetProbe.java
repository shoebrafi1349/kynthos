package app.kynthos.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import app.kynthos.home.StreamPlan.Preset;

import java.util.Arrays;

/**
 * Lightweight pre-launch and settings network probe against the PC API (/status).
 * Runs 5 quick requests on a background thread bounded under 2 seconds total,
 * measuring RTT and failure rate to suggest Good, OK, or Poor.
 */
final class NetProbe {
    static final int PROBE_COUNT = 5;
    static final int MAX_TOTAL_MS = 1800;
    private static final int CONNECT_TIMEOUT_MS = 650;

    interface Callback {
        void onResult(Result result);
    }

    static final class Result {
        final Preset tier;
        final int rttMs;
        final int lossPercent;
        final int failures;
        final boolean measured;

        Result(Preset tier, int rttMs, int lossPercent, int failures, boolean measured) {
            this.tier = tier;
            this.rttMs = rttMs;
            this.lossPercent = lossPercent;
            this.failures = failures;
            this.measured = measured;
        }

        String statsLine() {
            if (!measured) return "Not measured yet";
            if (rttMs < 0) return "-- ms, " + lossPercent + "% loss";
            return rttMs + " ms, " + lossPercent + "% loss";
        }
    }

    private NetProbe() {}

    /**
     * Pure tier classification:
     * GOOD: RTT < 15 ms and 0 failures
     * OK:   RTT < 45 ms and failures <= 1
     * POOR: everything else
     */
    static Preset classify(long rttMs, int failures) {
        if (rttMs < 0) return Preset.POOR;
        if (rttMs < 15 && failures == 0) return Preset.GOOD;
        if (rttMs < 45 && failures <= 1) return Preset.OK;
        return Preset.POOR;
    }

    /** Pure aggregation of probe RTT samples (negative entry = failed request). */
    static Result summarize(long[] samplesMs, int totalAttempts) {
        int attempts = Math.max(1, totalAttempts);
        long[] valid = new long[attempts];
        int okCount = 0;
        if (samplesMs != null) {
            for (int i = 0; i < Math.min(samplesMs.length, attempts); i++) {
                if (samplesMs[i] >= 0) {
                    valid[okCount++] = samplesMs[i];
                }
            }
        }
        int failures = attempts - okCount;
        int lossPercent = Math.round(failures * 100f / attempts);
        if (okCount == 0) {
            return new Result(Preset.POOR, -1, lossPercent, failures, true);
        }
        Arrays.sort(valid, 0, okCount);
        int medianRtt = (int) valid[okCount / 2];
        Preset tier = classify(medianRtt, failures);
        return new Result(tier, medianRtt, lossPercent, failures, true);
    }

    /** Returns last persisted probe result, or an unmeasured default for the current network. */
    static Result lastOrDefault(Context c) {
        int rtt = StreamChoice.lastProbeRttMs(c);
        int loss = StreamChoice.lastProbeLossPercent(c);
        Preset tier = StreamChoice.lastProbeTier(c);
        if (tier != null && loss >= 0) {
            int failures = Math.round(loss * PROBE_COUNT / 100f);
            return new Result(tier, rtt, loss, failures, true);
        }
        Preset fallback = StreamPlan.defaultPreset(StreamChoice.network(c));
        return new Result(fallback, -1, 0, 0, false);
    }

    /** Blocking probe executing up to 5 connection attempts capped under 2 seconds total. Never runs on UI thread. */
    static Result measureBlocking(Context c, KynthosApi optionalApi) {
        KynthosConfig config = KynthosConfig.load(c);
        KynthosApi probeApi = config != null ? KynthosApi.withConnectMillis(config, CONNECT_TIMEOUT_MS) : optionalApi;
        if (probeApi == null) {
            return lastOrDefault(c);
        }
        long[] samples = new long[PROBE_COUNT];
        Arrays.fill(samples, -1L);
        long batchStartNs = System.nanoTime();
        long budgetNs = MAX_TOTAL_MS * 1_000_000L;

        try {
            probeApi.status(); // finds the address that answers from here; its own time includes the PC's work
        } catch (Exception ignored) {
            // The attempts below count the failures.
        }
        batchStartNs = System.nanoTime();
        for (int i = 0; i < PROBE_COUNT; i++) {
            if (System.nanoTime() - batchStartNs >= budgetNs) {
                break;
            }
            long t0 = System.nanoTime();
            try {
                probeApi.touch(CONNECT_TIMEOUT_MS);
                long elapsedMs = Math.max(1L, Math.round((System.nanoTime() - t0) / 1_000_000.0));
                samples[i] = elapsedMs;
            } catch (Exception ignored) {
                samples[i] = -1L;
            }
        }

        Result res = summarize(samples, PROBE_COUNT);
        if (res.tier == Preset.GOOD && Hotspot.onPcHotspot(c)) {
            res = new Result(Preset.VERY_GOOD, res.rttMs, res.lossPercent, res.failures, res.measured);
        }
        StreamChoice.saveLastProbe(c, res.rttMs, res.lossPercent, res.tier);
        return res;
    }

    /** Runs {@link #measureBlocking} off the main thread and posts the result back on the main thread. */
    static void run(Context c, KynthosApi optionalApi, Callback callback) {
        Context app = c.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            Result r = measureBlocking(app, optionalApi);
            main.post(() -> callback.onResult(r));
        }, "kynthos-net-probe").start();
    }
}
