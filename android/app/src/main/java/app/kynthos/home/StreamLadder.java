package app.kynthos.home;

import app.kynthos.home.StreamPlan.Step;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The quick panel's ladder (round-15-stream-plan-l3r3.html, section 3): one row per step, best
 * first. Which rows can be chosen, which is in use and which is the person's cap are decided here,
 * apart from the views, so they are unit tested. Rows are immutable.
 */
final class StreamLadder {
    private StreamLadder() {}

    /** One row of the ladder. A dimmed row cannot be chosen. */
    static final class Row {
        final Step step;
        final boolean enabled;
        final boolean isNow;
        final boolean isCap;
        /** The bitrate shown: the plan's, except on the "now" row, which shows what was really sent. */
        final int kbps;

        Row(Step step, boolean enabled, boolean isNow, boolean isCap, int kbps) {
            this.step = step;
            this.enabled = enabled;
            this.isNow = isNow;
            this.isCap = isCap;
            this.kbps = kbps;
        }

        /** "3.5 Mb/s now", "5 Mb/s cap", "15 Mb/s": the right side of the row. */
        String right() {
            String s = StreamQualityText.mbps(kbps) + " Mb/s";
            if (isNow && isCap) return s + " now · cap";
            if (isNow) return s + " now";
            return isCap ? s + " cap" : s;
        }
    }

    /**
     * The rows for a ladder. A step is dimmed when it is better than the cap, or does not fit the
     * link. The cap and the step in use stay choosable: choosing the cap puts the plan back to the
     * person's own choice. A custom cap that is not on the ladder gets a row of its own.
     */
    static List<Row> rows(List<Step> ladder, Step cap, Step running, int downlinkKbps) {
        return rows(ladder, cap, running, downlinkKbps, 0);
    }

    /**
     * As above; the step in use shows {@code sentKbps}, the bitrate really asked for (a game's own
     * ceiling or 120 fps change it), when that is known (above 0).
     */
    static List<Row> rows(List<Step> ladder, Step cap, Step running, int downlinkKbps, int sentKbps) {
        List<Step> steps = new ArrayList<>(ladder);
        if (!steps.contains(cap)) {
            int at = 0;
            while (at < steps.size() && steps.get(at).kbps >= cap.kbps) at++;
            steps.add(at, cap);
        }
        List<Row> rows = new ArrayList<>();
        for (Step s : steps) {
            boolean isCap = s.equals(cap);
            boolean isNow = s.equals(running);
            boolean enabled = isCap || isNow
                    || (StreamPlan.isNoBetter(s, cap) && StreamPlan.fitsLink(s, downlinkKbps));
            rows.add(new Row(s, enabled, isNow, isCap, isNow && sentKbps > 0 ? sentKbps : s.kbps));
        }
        return Collections.unmodifiableList(rows);
    }

    /** The step to lock for a tap on a row: the cap itself means no lock. */
    static Step lockFor(Step chosen, Step cap) {
        return isBackToChoice(chosen, cap) ? null : chosen;
    }

    /**
     * A tap on the cap row goes back to the person's own choice: the lock AND what Auto quality
     * learned are dropped (StreamChoice.returnToChoice), so the next start is the cap. Clearing
     * only the lock would leave the learned step in charge and change nothing.
     */
    static boolean isBackToChoice(Step chosen, Step cap) {
        return chosen.equals(cap);
    }

    /** True when "Lock this step" can do something: a lock to release, or a leaner step in use to keep. */
    static boolean canToggleLock(Step locked, Step running, Step cap) {
        return locked != null || (running != null && StreamPlan.isLeaner(running, cap));
    }

    /** What "Lock this step" saves: nothing when a lock exists (it is released), else the step in use. */
    static Step toggleLock(Step locked, Step running, Step cap) {
        if (locked != null || !canToggleLock(null, running, cap)) return null;
        return running;
    }
}
