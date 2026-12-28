package app.kynthos.home;

import android.animation.TimeInterpolator;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import app.kynthos.stream.R;

import java.util.ArrayList;
import java.util.List;

/**
 * The quick panel (round-9-stream-tools.html, frame 3), which replaces the old in-stream game
 * menu: a glass panel on the right with the quality slider, eight tiles, the More screen, and
 * Disconnect / Quit. Everything is a focusable button, so a finger, a TV remote, a gamepad (D-pad
 * moves the neon ring, A selects, B goes back) and a keyboard all work. The key handling that moves
 * the ring lives in StreamTools; this class builds the screens.
 */
final class StreamPanel extends FrameLayout {
    /** What the panel needs from the tools that own it. */
    interface Actions {
        void close();

        boolean pillOn();

        void setPillOn(boolean on);

        boolean pillExpanded();

        void setPillExpanded(boolean on);

        void reconnect();

        /** TV only: whether the stats badge stays on screen ("Show stats"). */
        boolean tvStatsOn();

        void setTvStatsOn(boolean on);

        /** TV only: whether the badge and the choppy toast appear by themselves when the stream struggles. */
        boolean tvWarnOn();

        void setTvWarnOn(boolean on);

        long streamSeconds();

        /** Whether this game's touch gamepad / on-screen keys are on (always false on a TV). */
        boolean touchLayerOn(TouchElement.Layer layer);

        void setTouchLayerOn(TouchElement.Layer layer, boolean on);

        /** Opens the editor of the gamepad, or the one of the keys. */
        void editTouchLayout(TouchElement.Layer layer);

        /** This game's touch controls, or null on a TV. */
        TouchTools touchTools();

        void fixStream();

        boolean canFixStream();

        /** The last second of the stream's real numbers, or null before the first one. */
        StreamStats.Snapshot lastStats();

        /** The last 60 seconds of speed and loss (phone, Connection details). */
        StreamTrace trace();

        /** The quality choice the running stream started with (round 89: what "used from the next start" compares to). */
        StreamPlan.Preset startedPreset();
    }

    enum Screen { QUICK, MORE, CLIPBOARD, SERVER_COMMANDS, QUALITY, TV_CUSTOM, DETAILS, STREAM_SETTINGS, PAD_SETTINGS, KEYS_SETTINGS }

    private final StreamHost host;
    private final StreamStyle st;
    private final Actions actions;
    private final List<StreamHost.Option> deviceOptions;
    private final StreamMore more;
    private final LinearLayout column;
    private final ScrollView scroll;
    private final FrameLayout card;

    private Screen screen = Screen.QUICK;
    /** The phone's quick screen while it shows, so a new second of stream numbers can refresh its ring. */
    private StreamPhoneQuick phoneQuick;

    /** One second of the stream's real numbers, while the panel is open. */
    void onStats(StreamStats.Snapshot s) {
        if (screen == Screen.QUICK && phoneQuick != null) phoneQuick.update(s);
        if (screen == Screen.DETAILS && details != null) details.update();
    }

    /** The phone's Connection details while it shows. */
    private StreamDetails details;
    /** Round 89: the Stream settings screen (kept so its Later choice survives a redraw). */
    private StreamSettingsScreen streamSettings;
    /** Where back goes from Connection details: Stream settings when it was opened from there. */
    private Screen detailsBack = Screen.QUICK;
    /** The card's layout, so Connection details can make it wider. */
    private FrameLayout.LayoutParams phoneCardParams;

    private void applyPhoneWidth() {
        if (st.tv || phoneCardParams == null) return;
        int m = KynthosUi.dp(host.activity(), 12);
        int wide = screen == Screen.DETAILS ? PHONE_WIDE_DP : PHONE_NORMAL_DP;
        int w = Math.min(KynthosUi.dp(host.activity(), wide), st.screenWidth() - 2 * m);
        if (phoneCardParams.width != w) {
            phoneCardParams.width = w;
            card.setLayoutParams(phoneCardParams);
        }
    }

    private static final int PHONE_NORMAL_DP = 340;
    /** Connection details draws a route across the card, so it takes more room (round 80). */
    private static final int PHONE_WIDE_DP = 520;

    StreamPanel(StreamHost host, StreamStyle st, Actions actions,
                   List<StreamHost.Option> deviceOptions) {
        super(host.activity());
        this.host = host;
        this.st = st;
        this.actions = actions;
        this.deviceOptions = deviceOptions;
        this.more = new StreamMore(host, st, actions, this);

        // The scrim: dims the game; a tap on it closes the panel.
        setBackgroundColor(Color.argb(115, 7, 6, 9));
        setClickable(true);
        setOnClickListener(v -> actions.close());

        card = new FrameLayout(host.activity());
        card.setClickable(true);
        scroll = new ScrollView(host.activity());
        scroll.setVerticalScrollBarEnabled(false);
        column = new LinearLayout(host.activity());
        column.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(column, new ScrollView.LayoutParams(-1, -2));
        if (st.tv) {
            int panelW = Math.min(st.cq(40f), st.screenWidth() * 92 / 100);
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{StreamStyle.withAlpha(st.surface, 232), StreamStyle.withAlpha(PhoneTheme.mix(st.surface, Color.BLACK, 0.4f), 240)});
            card.setBackground(bg);
            scroll.setFillViewport(true);
            column.setClipChildren(false); // the selected row grows past its place
            column.setClipToPadding(false);
            column.setPadding(st.cq(2.2f), st.cq(1.8f), st.cq(2.2f), st.cq(1.6f));
            card.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
            View edge = new View(host.activity());
            edge.setBackgroundColor(st.glassLine);
            card.addView(edge, new FrameLayout.LayoutParams(Math.max(1, st.cq(0.08f)), -1, Gravity.START));
            addView(card, new FrameLayout.LayoutParams(panelW, -1, Gravity.END));
        } else {
            // Round 80: a floating dark glass card at the right, as tall as its content, with a lit top edge.
            int m = KynthosUi.dp(host.activity(), 12);
            int panelW = Math.min(KynthosUi.dp(host.activity(), PHONE_NORMAL_DP), st.screenWidth() - 2 * m);
            card.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{Color.argb(236, 26, 26, 32), Color.argb(244, 12, 12, 16)}) {
                {
                    setCornerRadius(KynthosUi.dp(host.activity(), KynthosUi.RADIUS_OUTER));
                    setStroke(Math.max(1, KynthosUi.dp(host.activity(), 1)), Color.argb(46, 255, 255, 255));
                }
            });
            card.setClipToOutline(true);
            int pad = KynthosUi.dp(host.activity(), 14);
            column.setPadding(pad, pad, pad, pad);
            card.addView(scroll, new FrameLayout.LayoutParams(-1, -2));
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(panelW, -2, Gravity.END | Gravity.CENTER_VERTICAL);
            cp.setMargins(m, m, m, m);
            phoneCardParams = cp;
            addView(card, cp);
        }

        render();
    }

    /** A touch hides the neon ring, which belongs to keys; the touch itself goes on to the buttons. */
    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN && st.keyNav) {
            st.keyNav = false;
            st.refreshFocus(this);
        }
        return false;
    }

    /** Slides the panel in from the right edge. */
    void animateIn() {
        card.setTranslationX(st.cq(20f));
        card.setAlpha(0f);
        card.animate().translationX(0).alpha(1f).setDuration(140)
                .setInterpolator((TimeInterpolator) new android.view.animation.DecelerateInterpolator()).start();
    }

    /** Slides the panel back out to the right edge (shorter than it came in), then runs {@code done}. */
    void animateOut(Runnable done) {
        if (!KynthosMotion.enabledFor(this)) {
            done.run();
            return;
        }
        setClickable(false);
        animate().alpha(0f).setDuration(160).start();
        card.animate().translationX(st.cq(14f)).alpha(0f).setDuration(160)
                .setInterpolator(new android.view.animation.PathInterpolator(0.55f, 0f, 1f, 0.45f))
                .withEndAction(done).start();
    }

    Screen screen() {
        return screen;
    }

    /** Back from a sub-screen to the panel; false when already on the panel itself. */
    boolean back() {
        if (screen == Screen.QUICK) return false;
        // The TV's Custom screen opens from Quality, so back returns there. Stream settings opens from More.
        if (screen == Screen.TV_CUSTOM) screen = Screen.QUALITY;
        else if (screen == Screen.STREAM_SETTINGS || screen == Screen.PAD_SETTINGS || screen == Screen.KEYS_SETTINGS) screen = Screen.MORE;
        else if (screen == Screen.DETAILS) screen = detailsBack;
        else screen = Screen.QUICK;
        scroll.scrollTo(0, 0);
        render();
        return true;
    }

    /** The first button, or the one that was focused before a redraw. */
    void focusFirst() {
        View v = firstFocusable(column);
        if (v != null) v.requestFocus();
    }

    private static View firstFocusable(ViewGroup g) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.isFocusable() && c.getVisibility() == View.VISIBLE) return c;
            if (c instanceof ViewGroup) {
                View f = firstFocusable((ViewGroup) c);
                if (f != null) return f;
            }
        }
        return null;
    }

    private static View findByKey(ViewGroup g, CharSequence key) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.isFocusable() && key.equals(c.getContentDescription())) return c;
            if (c instanceof ViewGroup) {
                View f = findByKey((ViewGroup) c, key);
                if (f != null) return f;
            }
        }
        return null;
    }

    /** Redraws the current screen, keeping the focus on the same button when there is one. */
    void render() {
        View focused = column.findFocus();
        CharSequence key = focused == null ? null : focused.getContentDescription();
        boolean hadFocus = focused != null;
        column.removeAllViews();
        applyPhoneWidth();
        switch (screen) {
            case DETAILS:
                if (details == null) details = new StreamDetails(this, st, host, actions);
                details.build(column);
                break;
            case MORE:
                more.build(column, deviceOptions);
                break;
            case STREAM_SETTINGS:
                if (streamSettings == null) streamSettings = new StreamSettingsScreen(this, st, host, actions);
                streamSettings.build(column);
                break;
            case PAD_SETTINGS:
                new TouchSettingsScreen(this, st, actions, actions.touchTools(), TouchElement.Layer.GAMEPAD).build(host.activity(), column);
                break;
            case KEYS_SETTINGS:
                new TouchSettingsScreen(this, st, actions, actions.touchTools(), TouchElement.Layer.KEYS).build(host.activity(), column);
                break;
            case CLIPBOARD:
                buildClipboard();
                break;
            case SERVER_COMMANDS:
                buildServerCommands();
                break;
            case QUALITY:
                buildTvQuality();
                break;
            case TV_CUSTOM:
                StreamTvCustom.build(this, st, host, column, () -> {
                    actions.close();
                    actions.reconnect();
                });
                break;
            default:
                buildQuick();
                break;
        }
        if (hadFocus) {
            View again = key == null ? null : findByKey(column, key);
            if (again == null) again = firstFocusable(column);
            if (again != null) again.requestFocus();
        }
    }

    void go(Screen s) {
        tvQualityPicked = false; // a new visit starts with no pick
        detailsBack = s == Screen.DETAILS && screen == Screen.STREAM_SETTINGS ? Screen.STREAM_SETTINGS : Screen.QUICK;
        screen = s;
        scroll.scrollTo(0, 0);
        column.removeAllViews();
        render();
        if (st.keyNav) focusFirst();
    }

    // ------------------------------------------------------------------ quick panel

    private void buildQuick() {
        if (st.tv) {
            StreamTvScreens.buildMain(this, st, host, actions, column, StreamProfile.startStep(host.activity()));
            return;
        }
        phoneQuick = new StreamPhoneQuick(this, st, host, actions);
        phoneQuick.build(column);
    }

    private boolean tileOn(PanelItems.Tile t) {
        return (t == PanelItems.Tile.PAN_ZOOM && host.isPanZoom())
                || (t == PanelItems.Tile.STATS_PILL && actions.pillOn());
    }

    /** The tiles the phone's five-icon dock leaves out (More shows them), in rows of four. */
    View toolsGrid() {
        PanelItems.Capabilities caps = new PanelItems.Capabilities(host.canRotate(), host.hasTouchscreen(),
                host.canChangeMouseMode(), host.canToggleTouchGamepad());
        List<View> views = new ArrayList<>();
        for (PanelItems.Tile t : PanelItems.tiles(caps)) {
            if (t == PanelItems.Tile.KEYBOARD || t == PanelItems.Tile.PAN_ZOOM || t == PanelItems.Tile.ROTATE) continue;
            views.add(tile(t));
        }
        LinearLayout grid = new LinearLayout(host.activity());
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = null;
        int gap = st.cq(0.35f);
        for (int i = 0; i < views.size(); i++) {
            if (i % 4 == 0) {
                row = new LinearLayout(host.activity());
                LinearLayout.LayoutParams rp = StreamStyle.match();
                if (i > 0) rp.topMargin = gap * 2;
                grid.addView(row, rp);
            }
            row.addView(views.get(i), st.weight(gap));
        }
        for (int i = views.size(); row != null && i % 4 != 0; i++) {
            row.addView(new View(host.activity()), st.weight(gap));
        }
        return grid;
    }

    private View tile(PanelItems.Tile t) {
        boolean on = tileOn(t);
        LinearLayout v = new LinearLayout(host.activity());
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER);
        v.setPadding(st.cq(0.3f), st.cq(0.9f), st.cq(0.3f), st.cq(0.9f));
        int color = on ? st.shine : st.text;
        v.addView(st.glyph(t.glyph, 1.9f, color));
        TextView l = st.text(t.label, 1.05f, color, KynthosUi.Weight.REGULAR);
        l.setGravity(Gravity.CENTER);
        l.setMaxLines(2);
        LinearLayout.LayoutParams lp = StreamStyle.wrap();
        lp.topMargin = st.cq(0.35f);
        v.addView(l, lp);
        GradientDrawable bg = st.round(on ? st.accentDim : st.surface2, on ? StreamStyle.withAlpha(st.accent, 100) : st.border, 1.1f);
        if (t == PanelItems.Tile.ROTATE) {
            st.holdableButton(v, bg, 1.1f, () -> {
                actions.close();
                host.flipLandscape();
            }, () -> {
                actions.close();
                host.togglePortrait();
            }, 550);
        } else {
            st.button(v, bg, 1.1f, () -> tileClicked(t));
        }
        v.setContentDescription("tile-" + t.name());
        return v;
    }

    private void tileClicked(PanelItems.Tile t) {
        switch (t) {
            case CLIPBOARD:
                go(Screen.CLIPBOARD);
                return;
            case SERVER_COMMANDS:
                go(Screen.SERVER_COMMANDS);
                return;
            case STATS_PILL:
                actions.setPillOn(!actions.pillOn());
                render();
                return;
            case PAN_ZOOM:
                actions.close();
                host.togglePanZoom();
                return;
            case KEYBOARD:
                actions.close();
                host.toggleKeyboard();
                return;
            case PC_KEYBOARD:
                actions.close();
                host.toggleFullKeyboard();
                return;
            case ROTATE:
                actions.close();
                host.rotate();
                return;
            default:
                actions.close();
                host.sendKeys(StreamKeys.taskManager());
        }
    }

    // ------------------------------------------------------------------ TV quality

    /** A card was picked on the TV Quality screen during this visit (see StreamQualityText.applyOffered). */
    private boolean tvQualityPicked;

    private void buildTvQuality() {
        android.content.Context c = host.activity();
        boolean pending = StreamQualityText.applyOffered(StreamProfile.startStep(c), StreamQuality.runningStep(), tvQualityPicked);
        StreamTvScreens.buildQuality(this, st, host, column, pending, () -> {
            tvQualityPicked = true;
            render();
        }, () -> {
            actions.close();
            actions.reconnect();
        });
    }

    // ------------------------------------------------------------------ sub-screens

    void buildSubHeader(String title) {
        buildSubHeader(title, st.tv ? "‹ Stream tools" : "‹ Quick panel");
    }

    /** As above, with the words of the back link (a screen that returns to another sub-screen names it). */
    void buildSubHeader(String title, String backLabel) {
        TextView back = st.text(backLabel, 1.2f, st.muted, KynthosUi.Weight.REGULAR);
        // On a TV the ring is drawn around it, so the arrow needs room; the margin keeps the words in line.
        int lead = st.tv ? st.cq(0.8f) : 0;
        back.setPadding(lead, st.cq(st.tv ? 0.4f : 0.3f), st.cq(1f), st.cq(st.tv ? 0.4f : 0.5f));
        st.button(back, st.round(Color.TRANSPARENT, 0, 1f), 1f, this::back);
        back.setContentDescription("back");
        LinearLayout.LayoutParams bp = StreamStyle.wrap();
        bp.setMarginStart(-lead);
        column.addView(back, bp);
        TextView t = st.text(title, 1.8f, st.text, KynthosUi.Weight.BOLD);
        LinearLayout.LayoutParams tp = StreamStyle.wrap();
        tp.topMargin = st.cq(0.4f);
        tp.bottomMargin = st.cq(0.8f);
        column.addView(t, tp);
    }

    private void buildClipboard() {
        buildSubHeader("Clipboard");
        column.addView(rowButton("Send clipboard to the PC", "›", "clip-send", () -> {
            actions.close();
            host.sendClipboard();
        }), StreamStyle.match());
        LinearLayout.LayoutParams p = StreamStyle.match();
        p.topMargin = st.cq(0.5f);
        column.addView(rowButton("Get clipboard from the PC", "›", "clip-get", () -> {
            actions.close();
            host.fetchClipboard();
        }), p);
        if (st.keyNav) focusFirst();
    }

    private void buildServerCommands() {
        buildSubHeader("Server commands");
        List<String> cmds = host.serverCommands();
        if (cmds == null || cmds.isEmpty()) {
            TextView none = st.text(host.activity().getString(R.string.game_dialog_message_server_cmd_empty), 1.3f, st.muted, KynthosUi.Weight.REGULAR);
            none.setLineSpacing(0, 1.2f);
            none.setFocusable(true);
            none.setContentDescription("no-commands");
            column.addView(none, StreamStyle.match());
            return;
        }
        for (int i = 0; i < cmds.size(); i++) {
            int index = i;
            LinearLayout.LayoutParams p = StreamStyle.match();
            if (i > 0) p.topMargin = st.cq(0.5f);
            column.addView(rowButton("> " + cmds.get(i), "", "cmd-" + i, () -> {
                actions.close();
                host.runServerCommand(index);
            }), p);
        }
    }

    // ------------------------------------------------------------------ pieces

    /** A full-width button with a label and a value or chevron on the right. */
    View rowButton(String label, String right, String key, Runnable click) {
        LinearLayout row = new LinearLayout(host.activity());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(st.cq(1f), st.cq(0.8f), st.cq(1f), st.cq(0.8f));
        row.addView(st.text(label, 1.3f, st.text, KynthosUi.Weight.REGULAR), new LinearLayout.LayoutParams(0, -2, 1f));
        if (!right.isEmpty()) row.addView(st.text(right, 1.3f, st.muted, KynthosUi.Weight.REGULAR), StreamStyle.wrap());
        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, click);
        row.setContentDescription(key);
        return row;
    }

}
