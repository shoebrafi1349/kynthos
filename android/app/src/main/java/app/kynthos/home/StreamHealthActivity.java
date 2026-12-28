package app.kynthos.home;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Stream health (round 57 SCREENS.health): one paragraph about the last stream, its three numbers, and the older
 * streams as plain rows with their verdict. The same reports are logged on the PC in logs\streams\.
 */
public class StreamHealthActivity extends Activity {
    private static final int RECENT = 20;
    /** The PC slot of the tab bar. */
    private static final int PC_SLOT = 3;
    private LinearLayout body;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        body = SubPage.body(this);
        setContentView(SubPage.wrap(this, "Stream health", body, PC_SLOT));
    }

    @Override
    protected void onResume() {
        super.onResume();
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) {
            message("Pair Kynthos with your PC first.");
            return;
        }
        KynthosApi api = new KynthosApi(config);
        KynthosTasks.run(this, () -> {
            try {
                return api.streamReports(RECENT);
            } catch (java.io.IOException e) {
                return null;
            }
        }, this::show);
    }

    private void show(List<KynthosApi.StreamReport> reports) {
        body.removeAllViews();
        if (reports == null) {
            message("The PC is out of reach.");
            return;
        }
        if (reports.isEmpty()) {
            message("No streams reported yet. Each one shows here when it ends.");
            return;
        }
        KynthosApi.StreamReport last = reports.get(0);
        body.addView(SubPage.para(this, "Last stream: " + title(last) + ", " + endedBy(last) + ". "
                + (reports.size() > 1 ? "Older streams under More details." : "")));
        // The prototype's page is that paragraph; the numbers and the older streams wait behind one row.
        LinearLayout extra = SetBlocks.more(this, body, "More details");
        LinearLayout nums = KynthosUi.row(this);
        nums.addView(number(String.format(Locale.US, "%.0f", last.avg_fps), "avg fps"), KynthosUi.grow());
        nums.addView(number(String.format(Locale.US, "%.1f%%", last.dropped_pct), "dropped"), KynthosUi.grow());
        nums.addView(number(last.rtt_ms == null ? "-" : last.rtt_ms + " ms", "latency"), KynthosUi.grow());
        extra.addView(nums, SubPage.top(this, 4));
        if (reports.size() > 1) {
            extra.addView(KynthosBlocks.section(this, "Recent", null, null));
            LinearLayout rows = KynthosBlocks.rows(this);
            for (int i = 1; i < reports.size(); i++) {
                KynthosApi.StreamReport r = reports.get(i);
                String why = "you".equals(r.reason) ? "" : " · " + endedBy(r);
                KynthosBlocks.row(this, rows, title(r), clock(r.ended_at) + why, verdict(r));
            }
            extra.addView(rows, KynthosUi.matchWidth());
        }
        extra.addView(SubPage.para(this, "Also saved on the PC in logs\\streams\\."), SubPage.top(this, 3));
    }

    private View number(String value, String label) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(KynthosBlocks.text(this, value, 5f, KynthosUi.TEXT, KynthosUi.Weight.MONO));
        col.addView(KynthosBlocks.text(this, label, 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        return col;
    }

    private TextView verdict(KynthosApi.StreamReport r) {
        String v = r.verdict == null ? "healthy" : r.verdict;
        return PcBlocks.state(this, "healthy".equals(v) ? PcBlocks.State.ON : PcBlocks.State.WAIT, v);
    }

    /** "Wukong on TV, 42 min". */
    private static String title(KynthosApi.StreamReport r) {
        return r.app + " on " + r.device + ", " + (r.seconds < 60 ? r.seconds + " s" : KynthosText.duration(r.seconds));
    }

    private static String endedBy(KynthosApi.StreamReport r) {
        if ("pc".equals(r.reason)) return "the PC ended it";
        if ("lost".equals(r.reason)) return r.detail == null ? "connection lost" : "lost: " + r.detail;
        return "ended by you";
    }

    private void message(String text) {
        body.removeAllViews();
        body.addView(SubPage.para(this, text), SubPage.top(this, 4));
    }

    /** "HH:mm" in the phone's time zone, from the PC's UTC time. */
    private static String clock(String rfc3339) {
        if (rfc3339 == null || rfc3339.length() < 19) return "";
        SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        in.setTimeZone(TimeZone.getTimeZone("UTC"));
        try {
            Date d = in.parse(rfc3339.substring(0, 19));
            return new SimpleDateFormat("d MMM HH:mm", Locale.US).format(d);
        } catch (ParseException e) {
            return "";
        }
    }
}
