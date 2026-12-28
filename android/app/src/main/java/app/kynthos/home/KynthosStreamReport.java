package app.kynthos.home;

import android.content.Context;
import android.os.SystemClock;

import app.kynthos.stream.nvstream.jni.MoonBridge;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Stream health (round-3-phone.html): one report per stream, sent to the PC
 * when it ends, which logs it in logs\streams\ and lists it for the Stream
 * health screen. Game calls {@link #started}, {@link #ended} when the
 * connection is cut, and {@link #send} as the stream stops.
 */
public final class KynthosStreamReport {
    private long startedAt;
    /** "you" until the connection reports otherwise. */
    private String reason = "you";
    private String detail;
    private boolean sent;

    public void started() {
        startedAt = SystemClock.elapsedRealtime();
    }

    /** The connection ended on its own: the PC closed it, or it was lost. */
    public void ended(int errorCode) {
        if (!"you".equals(reason)) return;
        if (errorCode == MoonBridge.ML_ERROR_GRACEFUL_TERMINATION) {
            reason = "pc";
            return;
        }
        reason = "lost";
        switch (errorCode) {
            case MoonBridge.ML_ERROR_NO_VIDEO_TRAFFIC:
                detail = "no video arrived (network or firewall)";
                break;
            case MoonBridge.ML_ERROR_NO_VIDEO_FRAME:
                detail = "the PC sent no picture";
                break;
            case MoonBridge.ML_ERROR_UNEXPECTED_EARLY_TERMINATION:
                detail = "the PC stopped the stream early";
                break;
            default:
                detail = String.format(Locale.US, "connection error %d", errorCode);
                break;
        }
    }

    /**
     * The round trip time in ms from the native packed value (RTT in the upper 32 bits). The native layer
     * returns -1 when it has no estimate; shifting that gave 4294967295 ms in every stream log (found 2026-11-27).
     * Returns 0 for "no estimate".
     */
    static long rttMs(long rttInfo) {
        long rtt = rttInfo >>> 32;
        return rtt == 0xFFFFFFFFL ? 0 : rtt;
    }

    /** Sends the report once, in the background; streams that never started send nothing. */
    public void send(Context c, String app, String orientation, float avgFps, float droppedPct) {
        if (sent || startedAt == 0) return;
        sent = true;
        KynthosConfig config = KynthosConfig.load(c);
        if (config == null) return;
        long rttInfo = MoonBridge.getEstimatedRttInfo();
        Map<String, Object> body = new HashMap<>();
        body.put("app", app == null ? "Stream" : app);
        if (orientation != null) body.put("orientation", orientation);
        body.put("seconds", (SystemClock.elapsedRealtime() - startedAt) / 1000);
        body.put("avg_fps", avgFps);
        body.put("dropped_pct", droppedPct);
        long rtt = rttMs(rttInfo);
        if (rtt > 0) body.put("rtt_ms", rtt);
        body.put("reason", reason);
        if (detail != null) body.put("detail", detail);
        Context app0 = c.getApplicationContext();
        new Thread(() -> {
            try {
                KynthosApi.quick(KynthosConfig.load(app0)).reportStream(body);
            } catch (Exception ignored) {
                // The PC is out of reach; this stream goes unreported.
            }
        }, "kynthos-stream-report").start();
    }
}
