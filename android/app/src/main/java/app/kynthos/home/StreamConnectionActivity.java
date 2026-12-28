package app.kynthos.home;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.TimeZone;

/**
 * The Connection page (Round 81, #s-detail): the network the phone is on, the speed, delay and loss that streams on
 * it really measured, what that means in plain words, and the last streams. The numbers come from the local history
 * the stream keeps (StreamHistory); a number that was never measured says so instead of showing a guess.
 */
public class StreamConnectionActivity extends Activity {
    private static final int LAST_STREAMS = 5;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        render();
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, this));
        int p = KynthosBlocks.cqw(this, 3.4f);
        c.setPadding(p, p, p, p);
        return c;
    }

    private void render() {
        LinearLayout body = SetBlocks.body(this);
        String netKey = StreamChoice.currentNetKey(this);
        List<StreamHistory.Entry> all = StreamHistory.load(this);
        StreamHistory.Summary sum = StreamHistory.summary(all, netKey);
        boolean vpn = StreamNoticeBox.vpnAtHome(this);

        LinearLayout c1 = card();
        c1.addView(KynthosBlocks.text(this, StreamResolver.networkDisplayName(netKey), 4.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        c1.addView(KynthosBlocks.text(this, subForNet(netKey, vpn), 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        LinearLayout stats = KynthosUi.row(this);
        stats.setPadding(0, KynthosBlocks.cqw(this, 3.5f), 0, KynthosBlocks.cqw(this, 1f));
        stats.addView(statCol("Stream speed",StreamHistory.speedText(sum.rate)), KynthosUi.grow());
        stats.addView(statCol("Delay", StreamHistory.delayText(sum.rtt)), KynthosUi.grow());
        stats.addView(statCol("Lost", StreamHistory.lossText(sum.loss)), KynthosUi.grow());
        c1.addView(stats, KynthosUi.matchWidth());
        if (sum.streams == 0) {
            c1.addView(KynthosBlocks.text(this, "Play a stream on this network and its numbers appear here.", 3f, KynthosUi.MUTED,
                    KynthosUi.Weight.REGULAR));
        }
        body.addView(c1, KynthosUi.matchWidth());

        LinearLayout c2 = card();
        c2.addView(KynthosBlocks.text(this, "What this means", 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        TextView means = KynthosBlocks.text(this, meansText(netKey, vpn, sum.loss), 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        means.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams mp = KynthosUi.matchWidth();
        mp.topMargin = KynthosBlocks.cqw(this, 1.5f);
        c2.addView(means, mp);
        body.addView(c2, SubPage.top(this, 3f));

        body.addView(lastStreams(all, netKey), SubPage.top(this, 3f));
        SetBlocks.show(this, "Connection", body);
    }

    private LinearLayout lastStreams(List<StreamHistory.Entry> all, String netKey) {
        LinearLayout c3 = card();
        c3.addView(KynthosBlocks.text(this, "Last streams", 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        List<StreamHistory.Entry> rows = StreamHistory.forNet(all, netKey, LAST_STREAMS);
        if (rows.isEmpty()) {
            LinearLayout.LayoutParams ep = KynthosUi.matchWidth();
            ep.topMargin = KynthosBlocks.cqw(this, 2f);
            c3.addView(KynthosBlocks.text(this, "No streams yet on this network.", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR), ep);
            return c3;
        }
        LinearLayout hist = new LinearLayout(this);
        hist.setOrientation(LinearLayout.VERTICAL);
        hist.addView(histRow("When", "Picture", "Lost", "Delay", true));
        long now = System.currentTimeMillis();
        for (StreamHistory.Entry e : rows) {
            hist.addView(histRow(StreamHistory.whenText(e.whenMs, now, TimeZone.getDefault()), e.picture,
                    e.loss < 0 ? "-" : StreamHistory.lossText(e.loss), e.rtt < 0 ? "-" : StreamHistory.delayText(e.rtt), false));
        }
        LinearLayout.LayoutParams hp = KynthosUi.matchWidth();
        hp.topMargin = KynthosBlocks.cqw(this, 2f);
        c3.addView(hist, hp);
        return c3;
    }

    private View statCol(String label, String value) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(KynthosBlocks.text(this, label, 2.9f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        TextView v = KynthosBlocks.text(this, value, 4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        v.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(v);
        return col;
    }

    private View histRow(String c1, String c2, String c3, String c4, boolean header) {
        LinearLayout row = KynthosUi.row(this);
        row.setPadding(0, KynthosBlocks.cqw(this, 1.6f), 0, KynthosBlocks.cqw(this, 1.6f));
        int color = header ? KynthosUi.MUTED : KynthosUi.TEXT;
        KynthosUi.Weight weight = header ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR;
        float sz = header ? 2.9f : 3.2f;
        String[] cells = {c1, c2, c3, c4};
        for (String cell : cells) row.addView(KynthosBlocks.text(this, cell, sz, color, weight), KynthosUi.grow());
        return row;
    }

    private String subForNet(String netKey, boolean vpnAtHome) {
        if (vpnAtHome && "home".equals(netKey)) return "Tailscale is on, using the home route instead";
        if ("home".equals(netKey)) return "Straight to your PC, nothing in between";
        if ("away".equals(netKey)) return "Through the private tunnel to your home";
        if ("mobile".equals(netKey)) return "Through the tunnel over your mobile network";
        return "Direct local network connection";
    }

    private String meansText(String netKey, boolean vpnAtHome, float loss) {
        String special = StreamNotice.means(netKey, vpnAtHome, loss);
        if (special != null) return special;
        if ("home".equals(netKey)) {
            return "Best case. The phone talks to the PC directly over your home Wi-Fi, so Auto can use the top picture.";
        }
        if ("away".equals(netKey)) {
            return "Works well, but the picture is limited by your home upload speed and the distance. Auto stays cautious here.";
        }
        if ("mobile".equals(netKey)) {
            return "Mobile data is slow and uneven. Auto keeps the picture small so it does not stall.";
        }
        return "The stream is connected directly over your local network.";
    }
}
