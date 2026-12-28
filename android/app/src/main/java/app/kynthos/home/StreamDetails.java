package app.kynthos.home;

import android.content.Context;
import android.graphics.Color;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.kynthos.home.StreamRoute.State;

/**
 * The Connection details screen of the phone's panel (round 80): opened from the connection tile, with a Route tab
 * (the hops from this phone to the laptop, the slowest one tagged, one plain sentence) and a Speed tab (the live
 * 60-second strip and the Picture, Delay, Speed and Lost tiles). Everything shown is a number the stream already
 * measures; nothing extra is sent.
 */
final class StreamDetails {
    private final StreamPanel panel;
    private final StreamStyle st;
    private final StreamHost host;
    private final StreamPanel.Actions actions;

    /** The tab stays as the person left it while the panel is open. */
    private boolean speedTab;

    private LinearLayout content;
    private StreamRouteView routeView;
    private TextView sentence;
    private StreamStripView strip;
    private TextView pictureValue;
    private TextView delayValue;
    private TextView speedValue;
    private TextView lossValue;
    private TextView unmeasured;
    private StreamRoute route;

    StreamDetails(StreamPanel panel, StreamStyle st, StreamHost host, StreamPanel.Actions actions) {
        this.panel = panel;
        this.st = st;
        this.host = host;
        this.actions = actions;
    }

    private Context ctx() {
        return host.activity();
    }

    private int dp(float v) {
        return KynthosUi.dp(ctx(), v);
    }

    void build(LinearLayout column) {
        route = StreamRoute.of(StreamChoice.currentNetKey(ctx()), StreamRoute.wifiLabel(wifiMhz()));
        column.addView(header(), StreamStyle.match());
        content = new LinearLayout(ctx());
        content.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = StreamStyle.match();
        cp.topMargin = dp(10);
        column.addView(content, cp);
        fillContent();
    }

    private int wifiMhz() {
        try {
            WifiManager wm = (WifiManager) ctx().getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wm == null ? null : wm.getConnectionInfo();
            return info == null ? 0 : info.getFrequency();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ header

    private View header() {
        LinearLayout row = new LinearLayout(ctx());
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = KynthosUi.text(ctx(), "‹", 18, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 1);
        back.setGravity(Gravity.CENTER);
        st.button(back, KynthosUi.rounded(Color.argb(24, 255, 255, 255), KynthosUi.BORDER, 99, ctx()), 99, panel::back);
        back.setContentDescription("back");
        row.addView(back, new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView title = KynthosUi.text(ctx(), "Connection", 14, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1f);
        tp.setMarginStart(dp(10));
        row.addView(title, tp);
        row.addView(tabs(), new LinearLayout.LayoutParams(dp(150), -2));
        return row;
    }

    private View tabs() {
        LinearLayout seg = new LinearLayout(ctx());
        seg.setBackground(KynthosUi.rounded(Color.argb(15, 255, 255, 255), KynthosUi.BORDER, 99, ctx()));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        seg.addView(tab("Route", false), new LinearLayout.LayoutParams(0, -2, 1f));
        seg.addView(tab("Speed", true), new LinearLayout.LayoutParams(0, -2, 1f));
        return seg;
    }

    private View tab(String label, boolean speed) {
        boolean on = speedTab == speed;
        TextView t = KynthosUi.text(ctx(), label, 11, on ? Color.WHITE : KynthosUi.MUTED, on ? KynthosUi.Weight.BOLD : KynthosUi.Weight.MEDIUM, 1);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(7), 0, dp(7));
        t.setContentDescription("details-" + (speed ? "speed" : "route"));
        st.button(t, on ? KynthosUi.rounded(Color.argb(46, 255, 255, 255), Color.argb(40, 255, 255, 255), 99, ctx()) : null, 99, () -> {
            speedTab = speed;
            panel.render();
        });
        return t;
    }

    // ------------------------------------------------------------------ tabs

    private void fillContent() {
        if (speedTab) fillSpeed();
        else fillRoute();
        update();
    }

    private void fillRoute() {
        routeView = new StreamRouteView(ctx(), st.ok, st.warn, st.danger);
        content.addView(routeView, StreamStyle.match());
        sentence = KynthosUi.text(ctx(), "", 12, Color.argb(235, 230, 226, 240), KynthosUi.Weight.REGULAR, 0);
        sentence.setPadding(dp(4), 0, dp(4), 0);
        LinearLayout.LayoutParams sp = StreamStyle.match();
        sp.topMargin = dp(4);
        content.addView(sentence, sp);
    }

    private void fillSpeed() {
        LinearLayout tile = new LinearLayout(ctx());
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackground(KynthosUi.rounded(Color.argb(18, 255, 255, 255), KynthosUi.BORDER, 18, ctx()));
        tile.setPadding(dp(10), dp(8), dp(10), dp(6));
        strip = new StreamStripView(ctx(), st.danger);
        tile.addView(strip, StreamStyle.match());
        LinearLayout legend = new LinearLayout(ctx());
        legend.setGravity(Gravity.CENTER_VERTICAL);
        legend.addView(legendItem("Stream speed", st.ok));
        legend.addView(legendItem("Target", Color.argb(128, 255, 255, 255)));
        legend.addView(legendItem("Lost", st.danger));
        TextView span = KynthosUi.text(ctx(), "60 s", 9.5f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        span.setGravity(Gravity.END);
        legend.addView(span, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams lp = StreamStyle.match();
        lp.topMargin = dp(2);
        tile.addView(legend, lp);
        content.addView(tile, StreamStyle.match());

        LinearLayout stats = new LinearLayout(ctx());
        pictureValue = statTile(stats, "Picture", 0);
        delayValue = statTile(stats, "Delay", 5);
        speedValue = statTile(stats, "Stream speed", 5);
        lossValue = statTile(stats, "Lost", 5);
        LinearLayout.LayoutParams sp = StreamStyle.match();
        sp.topMargin = dp(8);
        content.addView(stats, sp);

        unmeasured = KynthosUi.text(ctx(), "A dash means this has not been measured yet.", 10, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 0);
        LinearLayout.LayoutParams np = StreamStyle.match();
        np.topMargin = dp(6);
        content.addView(unmeasured, np);
    }

    private View legendItem(String name, int color) {
        LinearLayout item = new LinearLayout(ctx());
        item.setGravity(Gravity.CENTER_VERTICAL);
        View bar = new View(ctx());
        bar.setBackground(KynthosUi.rounded(color, 0, 2, ctx()));
        item.addView(bar, new LinearLayout.LayoutParams(dp(8), dp(3)));
        TextView t = KynthosUi.text(ctx(), name, 9.5f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        LinearLayout.LayoutParams tp = StreamStyle.wrap();
        tp.setMarginStart(dp(4));
        tp.setMarginEnd(dp(10));
        item.addView(t, tp);
        return item;
    }

    private TextView statTile(LinearLayout row, String name, float startMarginDp) {
        LinearLayout tile = new LinearLayout(ctx());
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackground(KynthosUi.rounded(Color.argb(15, 255, 255, 255), 0, 14, ctx()));
        tile.setPadding(dp(8), dp(6), dp(8), dp(6));
        tile.addView(KynthosUi.text(ctx(), name.toUpperCase(java.util.Locale.US), 8.5f, KynthosUi.MUTED, KynthosUi.Weight.MONO, 1));
        TextView value = KynthosUi.text(ctx(), "-", 12, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        tile.addView(value, StreamStyle.wrap());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMarginStart(dp(startMarginDp));
        row.addView(tile, lp);
        return value;
    }

    // ------------------------------------------------------------------ live numbers

    /** Redraws the numbers from the stream's latest second (called as each one arrives). */
    void update() {
        StreamStats.Snapshot s = actions.lastStats();
        State state = StreamRoute.state(s);
        int color = state == State.GREAT ? st.ok : state == State.OKAY ? st.warn : st.danger;
        if (routeView != null) {
            routeView.set(route, state);
            sentence.setText(route.sentence(state));
        }
        if (strip != null) {
            strip.set(actions.trace(), targetMbps(), color);
            fillTiles(s);
        }
    }

    private float targetMbps() {
        StreamPlan.Step running = StreamQuality.runningStep();
        return running == null ? 0f : running.kbps / 1000f;
    }

    private void fillTiles(StreamStats.Snapshot s) {
        StreamPlan.Network n = StreamChoice.network(ctx());
        pictureValue.setText(StreamQualityText.presetLabel(StreamChoice.preset(ctx(), n)));
        boolean hasRtt = s != null && s.rttMs >= 0;
        boolean hasRate = s != null && s.bitrateMbps >= 0;
        delayValue.setText(hasRtt ? s.rttMs + " ms" : "-");
        speedValue.setText(hasRate ? StreamHistory.speedText(s.bitrateMbps) : "-");
        lossValue.setText(hasRtt ? StreamHistory.lossText(s.lossPercent) : "-");
        unmeasured.setVisibility(hasRtt && hasRate ? View.GONE : View.VISIBLE);
    }
}
