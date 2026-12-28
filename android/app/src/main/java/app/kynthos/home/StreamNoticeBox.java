package app.kynthos.home;

import android.content.Context;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.widget.LinearLayout;
import android.widget.TextView;


/**
 * Puts the plain connection sentence (see {@link StreamNotice}) on a settings card, and reads the two facts it
 * needs from the phone: whether a VPN such as Tailscale is on, and the loss measured on this network.
 */
final class StreamNoticeBox {
    private StreamNoticeBox() {}

    /** A VPN is on while the phone is on the home network. */
    static boolean vpnAtHome(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (cm == null || !StreamProfile.atHome(c)) return false;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    /** The loss averaged over the latest streams on this network, or -1 when none measured it. */
    static float measuredLoss(Context c, String netKey) {
        return StreamHistory.summary(StreamHistory.load(c), netKey).loss;
    }

    /** The sentence for the network the phone is on, or null. */
    static StreamNotice current(Context c, String netKey) {
        return StreamNotice.of(netKey, vpnAtHome(c), measuredLoss(c, netKey));
    }

    /** Adds the sentence under a card's numbers, tinted by its tone; adds nothing when there is none. */
    static void add(Context c, LinearLayout card, String netKey) {
        StreamNotice n = current(c, netKey);
        if (n == null) return;
        int tone = n.tone == StreamNotice.Tone.BAD ? KynthosUi.DANGER : n.tone == StreamNotice.Tone.WARN ? KynthosUi.WARN : KynthosUi.OK;
        TextView t = KynthosUi.text(c, n.text, 12, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 0);
        t.setPadding(KynthosUi.dp(c, 12), KynthosUi.dp(c, 10), KynthosUi.dp(c, 12), KynthosUi.dp(c, 10));
        t.setBackground(KynthosUi.rounded(Color.argb(32, Color.red(tone), Color.green(tone), Color.blue(tone)),
                Color.argb(90, Color.red(tone), Color.green(tone), Color.blue(tone)), 14, c));
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(c, 12);
        card.addView(t, lp);
    }

}
