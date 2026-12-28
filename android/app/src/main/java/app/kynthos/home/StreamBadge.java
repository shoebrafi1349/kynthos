package app.kynthos.home;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * The TV stats badge (round-13-tv-stream-tools.html, frame 2): fps, bitrate, delay and lost
 * frames in the top-right corner. Off by default; it shows by itself only while the stream is
 * struggling, with an amber or red dot. Every number is one the stream engine measured; a bitrate it
 * could not measure is left out.
 */
final class StreamBadge extends LinearLayout {
    /** Struggling seconds in a row before the badge appears by itself. */
    static final int SHOW_AFTER = 3;
    /** Calm seconds in a row before it goes away again. */
    static final int HIDE_AFTER = 10;
    /** The most seconds it stays up by itself, however the stream is doing. */
    static final int SHOW_MAX = 20;
    /** Seconds it stays away after that, so a stream that never recovers does not keep it on screen. */
    static final int QUIET_AFTER_MAX = 60;

    /**
     * Decides when the badge shows by itself, so one bad second does not flash it and one good
     * second does not hide it. Struggling is StreamQuality's rule (loss above 2 percent, or
     * under 80 percent of the target frame rate). It never stays up past SHOW_MAX seconds.
     */
    static final class Gate {
        private int bad;
        private int good;
        private int shown;
        private int quiet;
        private boolean visible;

        /** Adds a second. Returns true when the badge has just become visible. */
        boolean record(boolean struggling) {
            if (quiet > 0) {
                quiet--;
                bad = 0;
                good = 0;
                return false;
            }
            if (visible && ++shown >= SHOW_MAX) {
                visible = false;
                shown = 0;
                quiet = QUIET_AFTER_MAX;
                return false;
            }
            if (struggling) {
                bad++;
                good = 0;
                if (!visible && bad >= SHOW_AFTER) {
                    visible = true;
                    shown = 0;
                    return true;
                }
            } else {
                good++;
                bad = 0;
                if (visible && good >= HIDE_AFTER) {
                    visible = false;
                    shown = 0;
                }
            }
            return false;
        }

        boolean visible() {
            return visible;
        }
    }

    /** The dot colour word: "bad" (red) for a bad second, "warn" (amber) otherwise when struggling, else "ok". */
    static String state(StreamStats.Snapshot s) {
        if (StreamStats.health(s) == StreamStats.Health.BAD) return "bad";
        return StreamQuality.isStruggling(s) || StreamStats.health(s) == StreamStats.Health.WARN ? "warn" : "ok";
    }

    static String lostText(StreamStats.Snapshot s) {
        return String.format(Locale.US, "%.1f", s.lossPercent);
    }

    private final StreamStyle st;

    StreamBadge(Context c, StreamStyle st) {
        super(c);
        this.st = st;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(st.cq(1.6f), st.cq(0.9f), st.cq(1.6f), st.cq(0.9f));
        setVisibility(View.GONE);
    }

    void update(StreamStats.Snapshot s) {
        removeAllViews();
        String state = state(s);
        int dot = "bad".equals(state) ? st.danger : "warn".equals(state) ? st.warn : st.ok;
        setBackground(st.round(android.graphics.Color.argb(184, 10, 8, 12),
                "ok".equals(state) ? st.glassLine : StreamStyle.withAlpha(dot, 130), 1.2f));
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(dot);
        View sd = new View(getContext());
        sd.setBackground(d);
        LayoutParams dp = new LayoutParams(st.cq(1.3f), st.cq(1.3f));
        dp.setMarginEnd(st.cq(1.3f));
        addView(sd, dp);
        part(Math.round(s.fps) + "", "fps", true);
        if (s.bitrateMbps >= 0) part(String.format(Locale.US, "%.1f", s.bitrateMbps), "Mb/s", true);
        part(s.delayMs() + "", "ms", true);
        part(lostText(s), "% lost", false);
    }

    private void part(String value, String unit, boolean gap) {
        TextView v = st.text(value, 1.7f, st.text, KynthosUi.Weight.MONO);
        addView(v, wrap());
        TextView u = st.text(unit, 1.7f, st.muted, KynthosUi.Weight.MONO);
        LayoutParams up = wrap();
        up.setMarginStart(st.cq(0.3f));
        if (gap) up.setMarginEnd(st.cq(1.3f));
        addView(u, up);
    }

    private static LayoutParams wrap() {
        return new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }
}
