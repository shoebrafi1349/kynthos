package app.kynthos.home;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.kynthos.home.StreamPlan.Preset;

import static app.kynthos.home.StreamTools.bannerGate;

import java.util.Locale;

/**
 * The TV's stream tools screens (round-13-tv-stream-tools.html, frames 3 and 4, and round-15 section
 * 4), drawn into the panel's column: the main list (Quality, Show stats, Reconnect, then PC, then
 * Disconnect and Quit) and the Quality screen (Smooth, Balanced, Sharp with the recommended badge
 * and the auto switch). The cards set the TV's preset in the stream plan. The phone never uses
 * this class.
 */
final class StreamTvScreens {
    /** The four profile choices, in order from leanest to richest. */
    enum Choice {
        VERY_POOR("Very poor", Preset.VERY_POOR, "Keeps going on the worst links."),
        POOR("Poor", Preset.POOR, "Fewest freezes. A little softer."),
        OK("OK", Preset.OK, "Good picture on most home Wi-Fi."),
        GOOD("Good", Preset.GOOD, "Best picture. Needs strong Wi-Fi.");

        final String label;
        final Preset preset;
        final String blurb;

        Choice(String label, Preset preset, String blurb) {
            this.label = label;
            this.preset = preset;
            this.blurb = blurb;
        }

        /** The TV ladder step this choice means (the plan owns the numbers). */
        StreamPlan.Step step() {
            return StreamPlan.presetStep(preset, true, null);
        }

        String rate() {
            return StreamQualityText.mbps(step().kbps) + " Mb/s";
        }

        /** "1080p · 60 · 8 Mb/s": what the card says it sends. */
        String detail() {
            return step().label() + " · " + rate();
        }
    }

    private StreamTvScreens() {}

    /** The card of a saved preset; null for Custom, which the TV does not offer. */
    static Choice choiceOf(Preset p) {
        for (Choice c : Choice.values()) if (c.preset == p) return c;
        return null;
    }

    /**
     * The card to recommend: the best one whose step fits the link, or the leanest when none does.
     * Null while the link speed is not known, because nothing honest can be said then.
     */
    static Choice recommended(int downlinkKbps) {
        if (downlinkKbps <= 0) return null;
        Choice[] all = Choice.values();
        for (int i = all.length - 1; i >= 0; i--) {
            if (all[i] != Choice.VERY_POOR && StreamPlan.fitsLink(all[i].step(), downlinkKbps)) return all[i];
        }
        return Choice.POOR;
    }

    /** "OK · 24 Mb/s" for the Quality row of the main list; says so when Auto quality lowered it. */
    static String qualityValue(Choice chosen, StreamPlan.Step next) {
        if (chosen == null) return next.label() + " · " + StreamQualityText.mbps(next.kbps) + " Mb/s";
        if (chosen.step().equals(next)) return chosen.label + " · " + chosen.rate();
        return chosen.label + " · " + StreamQualityText.mbps(next.kbps) + " Mb/s, lowered";
    }

    /** The plain-words note under the auto switch; empty when there is nothing to explain. */
    static String autoNote(boolean auto, StreamPlan.Step learned, StreamPlan.Step cap) {
        if (!auto) return "Kynthos always starts at the quality you chose.";
        if (learned != null && StreamPlan.isLeaner(learned, cap)) {
            return String.format(Locale.US, "Why not %d? The last stream struggled, so Kynthos lowered the next start to %s "
                            + "at %s Mb/s to protect it. Choose Good to override, or switch the automatic fix off.",
                    cap.kbps / 1000, learned.label(), StreamQualityText.mbps(learned.kbps));
        }
        return "If a stream keeps stuttering, the next one may start lower, one step at a time. "
                + "It goes back up after a few clean streams.";
    }

    // ------------------------------------------------------------------ main list

    static void buildMain(StreamPanel panel, StreamStyle st, StreamHost host, StreamPanel.Actions actions,
                          LinearLayout column, StreamPlan.Step next) {
        TextView title = st.text("Stream tools", 2.1f, st.text, KynthosUi.Weight.BOLD);
        column.addView(title, StreamStyle.wrap());
        TextView sub = st.text(host.gameName() + " · " + KynthosText.duration(actions.streamSeconds()) + " · connected",
                1.2f, st.muted, KynthosUi.Weight.REGULAR);
        LinearLayout.LayoutParams sp = StreamStyle.wrap();
        sp.topMargin = st.cq(0.4f);
        sp.bottomMargin = st.cq(0.9f);
        column.addView(sub, sp);

        Choice chosen = choiceOf(StreamChoice.preset(host.activity(), StreamPlan.Network.TV));
        if (actions.canFixStream() && bannerGate.visible()) {
            row(panel, column, "Fix my stream", "lowers picture one step ›", "fix", actions::fixStream, false, st);
        }
        row(panel, column, "Quality", qualityValue(chosen, next) + " ›", "quality", () -> panel.go(StreamPanel.Screen.QUALITY), false, st);
        row(panel, column, "Show stats", (actions.tvStatsOn() ? "On" : "Off") + " ›", "stats", () -> {
            actions.setTvStatsOn(!actions.tvStatsOn());
            panel.render();
        }, false, st);
        row(panel, column, "Warn when stream struggles", (actions.tvWarnOn() ? "On" : "Off") + " ›", "warn", () -> {
            actions.setTvWarnOn(!actions.tvWarnOn());
            panel.render();
        }, false, st);
        row(panel, column, "Reconnect", "fixes freezes ›", "reconnect", () -> {
            actions.close();
            actions.reconnect();
        }, false, st);

        section(st, column, "PC");
        row(panel, column, "Send clipboard to the PC", "›", "clip-send", () -> {
            actions.close();
            host.sendClipboard();
        }, false, st);
        row(panel, column, "Get clipboard from the PC", "›", "clip-get", () -> {
            actions.close();
            host.fetchClipboard();
        }, false, st);
        row(panel, column, "Run on the PC", "›", "server-commands", () -> panel.go(StreamPanel.Screen.SERVER_COMMANDS), false, st);

        section(st, column, "End");
        row(panel, column, "Disconnect", "game keeps running", "disconnect", () -> {
            actions.close();
            host.disconnect();
        }, false, st);
        row(panel, column, "Quit game", "›", "quit", () -> {
            actions.close();
            host.quit();
        }, true, st);
    }

    // ------------------------------------------------------------------ quality

    static void buildQuality(StreamPanel panel, StreamStyle st, StreamHost host, LinearLayout column,
                             boolean pending, Runnable onChange, Runnable apply) {
        android.content.Context c = host.activity();
        StreamPlan.Network tv = StreamPlan.Network.TV;
        panel.buildSubHeader("Quality");
        int downlink = StreamChoice.downlinkKbps(c);
        String link = StreamQualityText.tvLinkLine(downlink);
        if (link != null) column.addView(muted(st, link, 1.25f), below(st, 0f));
        column.addView(muted(st, "Pick how the picture is sent. A change takes effect the next time the stream starts, "
                + "so Kynthos reconnects you.", 1.25f), below(st, link == null ? 0f : 0.5f));

        int gap = st.cq(0.35f);
        Choice current = choiceOf(StreamChoice.preset(c, tv));
        Choice recommended = recommended(downlink);
        Choice[] allChoices = Choice.values();
        for (int rowStart = 0; rowStart < allChoices.length; rowStart += 2) {
            LinearLayout cards = new LinearLayout(c);
            for (int i = rowStart; i < Math.min(rowStart + 2, allChoices.length); i++) {
                Choice ch = allChoices[i];
                cards.addView(card(st, c, ch, ch == current, ch == recommended, () -> {
                    StreamChoice.choose(c, tv, ch.preset);
                    onChange.run();
                }), st.weight(gap));
            }
            LinearLayout.LayoutParams cardsP = StreamStyle.match();
            cardsP.topMargin = st.cq(rowStart == 0 ? 1f : 0.45f);
            column.addView(cards, cardsP);
        }

        // Right under the cards, so it is on screen with them and is the next focus after a choice.
        if (pending) {
            LinearLayout.LayoutParams ap = StreamStyle.match();
            ap.topMargin = st.cq(0.9f);
            column.addView(panel.rowButton("Apply and reconnect", "about 5 seconds", "apply", apply), ap);
        }

        addSteps(panel, st, c, column, pending, onChange);

        boolean auto = StreamQuality.isAuto(c);
        LinearLayout.LayoutParams rowP = StreamStyle.match();
        rowP.topMargin = st.cq(1f);
        column.addView(panel.rowButton("Fix choppy streams by myself", auto ? "On" : "Off", "auto", () -> {
            StreamQuality.setAuto(c, !auto);
            onChange.run();
        }), rowP);

        column.addView(muted(st, autoNote(auto, StreamChoice.learned(c, StreamProfile.qualityKey(c)),
                StreamProfile.cap(c)), 1.1f), below(st, 0.8f));
    }

    /**
     * The ladder's steps under the cards (round-27): every real step of the TV ladder, dimmed when the link
     * cannot carry it, then Custom. A pick locks that step for the next start, like the phone's quick panel.
     */
    private static void addSteps(StreamPanel panel, StreamStyle st, android.content.Context c,
                                 LinearLayout column, boolean pending, Runnable onChange) {
        StreamPlan.Network tv = StreamPlan.Network.TV;
        StreamPlan.Step cap = StreamProfile.cap(c);
        StreamPlan.Step sent = StreamQuality.sentStep();
        TextView eyebrow = st.text(pending ? "Steps · reconnect to apply" : "Steps · dimmed need more than the link carries",
                1.05f, st.muted, KynthosUi.Weight.MEDIUM);
        column.addView(eyebrow, below(st, 1.1f));
        for (StreamLadder.Row r : StreamLadder.rows(StreamProfile.ladder(c), cap, StreamQuality.runningStep(),
                StreamChoice.downlinkKbps(c), sent == null ? 0 : sent.kbps)) {
            column.addView(StreamPanelQuality.stepRow(st, c, tv, cap, r, onChange), below(st, 0.35f));
        }
        column.addView(panel.rowButton("Custom...", "resolution, fps, Mb/s", "custom",
                () -> panel.go(StreamPanel.Screen.TV_CUSTOM)), below(st, 0.35f));
    }

    /** One card: the choice, what it sends, its blurb and, when it fits the link best, the recommended badge. */
    private static View card(StreamStyle st, android.content.Context c, Choice ch, boolean on, boolean recommended,
                             Runnable pick) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(st.cq(0.9f), st.cq(1f), st.cq(0.9f), st.cq(1f));
        card.addView(st.text(ch.label, 1.6f, on ? st.shine : st.text, KynthosUi.Weight.BOLD), StreamStyle.wrap());
        card.addView(st.text(ch.detail(), 1.1f, on ? st.shine : st.muted, KynthosUi.Weight.MEDIUM), below(st, 0.3f));
        card.addView(st.text(ch.blurb, 1.05f, st.muted, KynthosUi.Weight.REGULAR), below(st, 0.5f));
        if (recommended) {
            TextView badge = st.text("recommended", 1.05f, st.ok, KynthosUi.Weight.SEMIBOLD);
            badge.setPadding(st.cq(0.6f), st.cq(0.2f), st.cq(0.6f), st.cq(0.2f));
            badge.setBackground(st.round(StreamStyle.withAlpha(st.ok, 30), StreamStyle.withAlpha(st.ok, 77), 3f));
            LinearLayout.LayoutParams bp = StreamStyle.wrap();
            bp.topMargin = st.cq(0.6f);
            card.addView(badge, bp);
        }
        st.button(card, st.round(on ? st.accentDim : st.surface2, on ? StreamStyle.withAlpha(st.accent, 120) : st.border, 1.1f), 1.1f, pick);
        card.setContentDescription("q-" + ch.name().toLowerCase(Locale.US));
        return card;
    }

    private static TextView muted(StreamStyle st, String text, float size) {
        TextView t = st.text(text, size, st.muted, KynthosUi.Weight.REGULAR);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private static LinearLayout.LayoutParams below(StreamStyle st, float cq) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = st.cq(cq);
        return p;
    }

    // ------------------------------------------------------------------ pieces

    private static void row(StreamPanel panel, LinearLayout column, String label, String right, String key,
                            Runnable click, boolean danger, StreamStyle st) {
        View v = panel.rowButton(label, right, key, click);
        if (danger && v instanceof LinearLayout && ((LinearLayout) v).getChildCount() > 0
                && ((LinearLayout) v).getChildAt(0) instanceof TextView) {
            ((TextView) ((LinearLayout) v).getChildAt(0)).setTextColor(st.danger);
        }
        LinearLayout.LayoutParams p = StreamStyle.match();
        p.topMargin = st.cq(0.45f);
        column.addView(v, p);
    }

    private static void section(StreamStyle st, LinearLayout column, String label) {
        TextView t = st.text(label, 1.05f, st.muted, KynthosUi.Weight.MEDIUM);
        t.setGravity(Gravity.START);
        LinearLayout.LayoutParams p = StreamStyle.wrap();
        p.topMargin = st.cq(1.1f);
        p.bottomMargin = st.cq(0.1f);
        column.addView(t, p);
    }
}
