package app.kynthos.home;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.kynthos.home.StreamPlan.Network;
import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;

/**
 * The phone's quick panel in the round 80 layout: the game and LIVE, a connection card with a ring that fills with how
 * well the stream is doing (real delay, speed and loss), the picture choice for the next start, five quick controls in
 * one pill, a hint, and More / Disconnect / Quit game. The TV keeps its own screens (StreamTvScreens).
 */
final class StreamPhoneQuick {
    private final StreamPanel panel;
    private final StreamStyle st;
    private final StreamHost host;
    private final StreamPanel.Actions actions;

    private Ring ring;
    private TextView ringNumber;
    private TextView connLine;
    private TextView chip;

    StreamPhoneQuick(StreamPanel panel, StreamStyle st, StreamHost host, StreamPanel.Actions actions) {
        this.panel = panel;
        this.st = st;
        this.host = host;
        this.actions = actions;
    }

    private int dp(float v) {
        return KynthosUi.dp(host.activity(), v);
    }

    void build(LinearLayout column) {
        column.addView(header(), StreamStyle.match());
        column.addView(connectionCard(), top(10));
        column.addView(presetPicker(), top(10));
        // Fix my stream only when it can help: the stream is not doing great right now.
        StreamStats.Snapshot s = actions.lastStats();
        boolean great = s != null && StreamVerdict.of(s.rttMs, s.lossPercent).word == StreamVerdict.Word.GREAT;
        if (actions.canFixStream() && !great) column.addView(fixButton(), top(8));
        column.addView(dock(), top(10));
        TextView hint = KynthosUi.text(host.activity(), "Hold Gamepad or My keys to edit, hold Rotate for upright", 10, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2);
        hint.setGravity(Gravity.CENTER);
        column.addView(hint, top(6));
        column.addView(buttons(), top(10));
        update(actions.lastStats());
    }

    private LinearLayout.LayoutParams top(float marginDp) {
        LinearLayout.LayoutParams lp = StreamStyle.match();
        lp.topMargin = dp(marginDp);
        return lp;
    }

    // ------------------------------------------------------------------ header

    private View header() {
        LinearLayout top = new LinearLayout(host.activity());
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = KynthosUi.text(host.activity(), host.gameName(), 15, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView live = KynthosUi.text(host.activity(), "LIVE", 10, st.ok, KynthosUi.Weight.MONO, 1);
        live.setPadding(dp(8), dp(3), dp(8), dp(3));
        live.setBackground(KynthosUi.rounded(StreamStyle.withAlpha(st.ok, 30), StreamStyle.withAlpha(st.ok, 90), 99, host.activity()));
        top.addView(live, StreamStyle.wrap());
        return top;
    }

    // ------------------------------------------------------------------ connection

    private View connectionCard() {
        LinearLayout card = new LinearLayout(host.activity());
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        // Round 80: a tap on the connection tile opens Connection details.
        st.button(card, KynthosUi.rounded(Color.argb(18, 255, 255, 255), KynthosUi.BORDER, 18, host.activity()), 1.6f,
                () -> panel.go(StreamPanel.Screen.DETAILS));

        FrameLayout ringBox = new FrameLayout(host.activity());
        ring = new Ring(host.activity());
        ringBox.addView(ring, new FrameLayout.LayoutParams(dp(44), dp(44)));
        ringNumber = KynthosUi.text(host.activity(), "-", 13, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1);
        ringNumber.setGravity(Gravity.CENTER);
        ringBox.addView(ringNumber, new FrameLayout.LayoutParams(dp(44), dp(44)));
        card.addView(ringBox, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout names = new LinearLayout(host.activity());
        names.setOrientation(LinearLayout.VERTICAL);
        Network n = StreamChoice.network(host.activity());
        names.addView(KynthosUi.text(host.activity(), StreamQualityText.networkName(n, Hotspot.onPcHotspot(host.activity())), 13, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
        connLine = KynthosUi.text(host.activity(), "measuring...", 11, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        names.addView(connLine);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, -2, 1f);
        np.setMarginStart(dp(10));
        card.addView(names, np);

        chip = KynthosUi.text(host.activity(), "Waiting", 11, KynthosUi.MUTED, KynthosUi.Weight.SEMIBOLD, 1);
        chip.setPadding(dp(9), dp(4), dp(9), dp(4));
        card.addView(chip, StreamStyle.wrap());
        card.setContentDescription("connection");
        return card;
    }

    /** Fills the connection card from one second of the stream's real numbers (null: nothing measured yet). */
    void update(StreamStats.Snapshot s) {
        if (ring == null) return;
        int rtt = s == null ? -1 : s.rttMs;
        float loss = s == null ? 0f : s.lossPercent;
        StreamVerdict v = StreamVerdict.of(rtt, loss);
        int color = v.word == StreamVerdict.Word.POOR ? st.danger : v.word == StreamVerdict.Word.OKAY ? st.warn
                : v.word == StreamVerdict.Word.GREAT ? st.ok : KynthosUi.MUTED;
        ring.set(v.score / 100f, color);
        float mbps = s == null ? -1 : s.bitrateMbps;
        ringNumber.setText(mbps > 0 ? String.valueOf(Math.round(mbps)) : "-");
        connLine.setText(rtt < 0 ? "measuring..." : rtt + " ms" + (mbps > 0 ? " · " + Math.round(mbps) + " Mb/s" : "")
                + (loss > 0.05f ? " · " + String.format(java.util.Locale.US, "%.1f%% lost", loss) : ""));
        chip.setText(v.label());
        chip.setTextColor(color);
        chip.setBackground(KynthosUi.rounded(StreamStyle.withAlpha(color, 28), StreamStyle.withAlpha(color, 80), 99, host.activity()));
    }

    /** A thin track with an arc that fills clockwise from the top. */
    private static final class Ring extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private float fraction;

        Ring(android.content.Context c) {
            super(c);
            float w = KynthosUi.dp(c, 3.5f);
            track.setStyle(Paint.Style.STROKE);
            track.setStrokeWidth(w);
            track.setColor(Color.argb(40, 255, 255, 255));
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeWidth(w);
            arc.setStrokeCap(Paint.Cap.ROUND);
        }

        void set(float fraction, int color) {
            this.fraction = Math.max(0f, Math.min(1f, fraction));
            arc.setColor(color);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float half = track.getStrokeWidth() / 2f;
            box.set(half, half, getWidth() - half, getHeight() - half);
            c.drawOval(box, track);
            if (fraction > 0f) c.drawArc(box, -90f, 360f * fraction, false, arc);
        }
    }

    // ------------------------------------------------------------------ picture choice

    private static final Preset[] PRESETS = StreamSettingsLogic.ORDER;
    private static final String[] PRESET_NAMES = StreamSettingsLogic.LABELS;

    /** Very good to Very poor for the next start on this network. */
    private View presetPicker() {
        android.content.Context c = host.activity();
        Network n = StreamChoice.network(c);
        Preset now = StreamChoice.preset(c, n);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout seg = new LinearLayout(c);
        seg.setBackground(KynthosUi.rounded(Color.argb(15, 255, 255, 255), KynthosUi.BORDER, 99, c));
        int p = dp(3);
        seg.setPadding(p, p, p, p);
        for (int i = 0; i < PRESETS.length; i++) {
            Preset preset = PRESETS[i];
            boolean on = preset == now;
            TextView t = KynthosUi.text(c, PRESET_NAMES[i], 10, on ? Color.WHITE : KynthosUi.MUTED,
                    on ? KynthosUi.Weight.BOLD : KynthosUi.Weight.MEDIUM, 1);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(2), dp(7), dp(2), dp(7));
            t.setContentDescription("preset-" + preset.name());
            // The chosen one sits on a soft light chip (passed to button(), which owns the background).
            st.button(t, on ? KynthosUi.rounded(Color.argb(46, 255, 255, 255), Color.argb(40, 255, 255, 255), 99, c) : null, 99, () -> {
                StreamChoice.choose(c, n, preset);
                KynthosMotion.tick(t);
                panel.render();
            });
            seg.addView(t, new LinearLayout.LayoutParams(0, -2, StreamSettingsLogic.weight(i)));
        }
        box.addView(seg, StreamStyle.match());
        // Round 80: what the chosen picture means, from the same resolver the stream starts with.
        Step values = StreamQualityText.hasFixedValues(now) ? StreamResolver.startStepFor(c, now) : null;
        TextView valuesLine = KynthosUi.text(c, StreamQualityText.valuesLine(now, values), 11, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        valuesLine.setGravity(Gravity.CENTER);
        valuesLine.setContentDescription("preset-values");
        LinearLayout.LayoutParams vp = StreamStyle.match();
        vp.topMargin = dp(6);
        box.addView(valuesLine, vp);
        boolean pending = StreamQualityText.isPending(StreamProfile.startStep(c), StreamQuality.runningStep());
        TextView note = KynthosUi.text(c, pending ? "New picture from the next start. Reconnect to use it now." : "Used from the next start",
                10, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2);
        note.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = StreamStyle.match();
        lp.topMargin = dp(4);
        box.addView(note, lp);
        if (pending) {
            note.setTextColor(st.shine);
            note.setContentDescription("reconnect");
            st.button(note, null, 99, () -> {
                actions.close();
                actions.reconnect();
            });
        }
        return box;
    }

    private View fixButton() {
        TextView fix = KynthosUi.text(host.activity(), "Fix my stream", 12, st.shine, KynthosUi.Weight.SEMIBOLD, 1);
        fix.setGravity(Gravity.CENTER);
        fix.setPadding(0, dp(8), 0, dp(8));
        st.button(fix, KynthosUi.rounded(st.accentDim, StreamStyle.withAlpha(st.accent, 110), 99, host.activity()), 99, actions::fixStream);
        fix.setContentDescription("fix-stream");
        return fix;
    }

    // ------------------------------------------------------------------ the dock

    /** Six quick controls with their names: gamepad, my keys, mouse mode, rotate, pan and zoom, typing. */
    private View dock() {
        android.content.Context c = host.activity();
        LinearLayout pill = new LinearLayout(c);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(KynthosUi.rounded(Color.argb(15, 255, 255, 255), KynthosUi.BORDER, 20, c));
        pill.setPadding(dp(4), dp(4), dp(4), dp(4));
        if (host.hasTouchscreen() && host.canToggleTouchGamepad()) pill.addView(gamepad(), slot());
        if (host.hasTouchscreen()) pill.addView(layer(TouchElement.Layer.KEYS, "⌘", "My keys", "tile-KEYS"), slot());
        pill.addView(mouse(), slot());
        if (host.canRotate()) pill.addView(rotate(), slot());
        pill.addView(simple("⤢", "Zoom", host.isPanZoom(), "dock-zoom", () -> {
            actions.close();
            host.togglePanZoom();
        }), slot());
        pill.addView(simple("⌨", "Typing", false, "dock-keyboard", () -> {
            actions.close();
            host.toggleKeyboard();
        }), slot());
        return pill;
    }

    private LinearLayout.LayoutParams slot() {
        return new LinearLayout.LayoutParams(0, dp(54), 1f);
    }

    private FrameLayout icon(String glyph, String label, boolean on) {
        return named(st.glyph(glyph, 2.0f, on ? st.shine : KynthosUi.TEXT), label, on);
    }

    /** A picture with its name under it, so nobody has to guess what an icon does. */
    private FrameLayout named(View picture, String label, boolean on) {
        FrameLayout f = new FrameLayout(host.activity());
        f.addView(picture, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        ((FrameLayout.LayoutParams) picture.getLayoutParams()).topMargin = dp(7);
        TextView name = KynthosUi.text(host.activity(), label, 9.5f, on ? st.shine : KynthosUi.MUTED, KynthosUi.Weight.MEDIUM, 1);
        name.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        np.bottomMargin = dp(6);
        f.addView(name, np);
        return f;
    }

    private android.graphics.drawable.GradientDrawable slotBg(boolean on) {
        return KynthosUi.rounded(on ? st.accentDim : Color.TRANSPARENT, on ? StreamStyle.withAlpha(st.accent, 90) : 0, 16, host.activity());
    }

    private View simple(String glyph, String label, boolean on, String key, Runnable tap) {
        FrameLayout f = icon(glyph, label, on);
        f.setContentDescription(label);
        st.button(f, slotBg(on), 99, tap);
        return f;
    }

    private View gamepad() {
        return layer(TouchElement.Layer.GAMEPAD, "🎮", "Gamepad", "tile-GAMEPAD");
    }

    /** A touch layer: a tap shows or hides it, a hold opens its own editor. */
    private View layer(TouchElement.Layer layer, String glyph, String name, String key) {
        boolean on = actions.touchLayerOn(layer);
        FrameLayout f = icon(glyph, name, on);
        f.setContentDescription(key);
        st.holdableButton(f, slotBg(on), 99, () -> {
            boolean next = !actions.touchLayerOn(layer);
            actions.setTouchLayerOn(layer, next);
            if (next) actions.close();
            else panel.render();
        }, () -> {
            actions.setTouchLayerOn(layer, true);
            actions.close();
            actions.editTouchLayout(layer);
        }, 550);
        return f;
    }

    private View rotate() {
        FrameLayout f = icon("⟳", "Rotate", false);
        f.setContentDescription("tile-ROTATE");
        st.holdableButton(f, slotBg(false), 99, () -> {
            actions.close();
            host.flipLandscape();
        }, () -> {
            actions.close();
            host.togglePortrait();
        }, 550);
        return f;
    }

    private View mouse() {
        int mode = host.mouseMode();
        boolean off = MouseModeLogic.isOff(mode);
        // Round 80: each mode has its own picture; no number beside it.
        MouseModeIcon picture = new MouseModeIcon(host.activity(), KynthosUi.TEXT);
        picture.setMode(mode);
        FrameLayout f = named(picture, "Mouse", false);
        f.setAlpha(off ? 0.5f : 1f);
        f.setContentDescription("tile-MOUSE");
        if (host.canChangeMouseMode()) {
            st.button(f, slotBg(false), 99, () -> {
                host.cycleMouseMode();
                KynthosBlocks.toast(host.activity(), host.mouseModeName());
                panel.render();
            });
        }
        return f;
    }

    // ------------------------------------------------------------------ buttons

    private View buttons() {
        LinearLayout row = new LinearLayout(host.activity());
        row.addView(pill("More", KynthosUi.TEXT, "more", () -> panel.go(StreamPanel.Screen.MORE)), weight(0));
        row.addView(pill("Disconnect", KynthosUi.TEXT, "disconnect", () -> {
            actions.close();
            host.disconnect();
        }), weight(6));
        row.addView(pill(GameRunning.streamQuitLabel(KynthosLaunch.isDesktop(host.gameName())), st.danger, "quit", () -> {
            actions.close();
            host.quit();
        }), weight(6));
        return row;
    }

    private LinearLayout.LayoutParams weight(float startDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMarginStart(dp(startDp));
        return lp;
    }

    private View pill(String label, int color, String key, Runnable tap) {
        TextView t = KynthosUi.text(host.activity(), label, 12, color, KynthosUi.Weight.SEMIBOLD, 1);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(9), 0, dp(9));
        t.setContentDescription(key);
        st.button(t, KynthosUi.rounded(Color.argb(24, 255, 255, 255), color == st.danger ? StreamStyle.withAlpha(st.danger, 110) : KynthosUi.BORDER,
                99, host.activity()), 99, tap);
        return t;
    }
}
