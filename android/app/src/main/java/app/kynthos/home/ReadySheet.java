package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.Locale;

/**
 * "Can I stream right now?" (round 86): the state in words, then six small tiles with what the PC says about
 * itself (temperature, graphics memory, battery, streaming host, last saves backup, route). The numbers are
 * asked of the PC when the sheet opens and fill in when they arrive.
 */
final class ReadySheet {
    private ReadySheet() {}

    /** What the sheet's buttons do. */
    interface Actions {
        void onFix(LaptopStatus.Fix fix);

        void onSleep();
    }

    /** Opens the sheet. The fix button (Wake, Check again...) and Sleep the laptop run through {@code actions}. */
    static BottomSheetDialog open(Activity a, KynthosApi api, LaptopStatus.Info ready, Actions actions) {
        LinearLayout body = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, body);

        TextView title = KynthosUi.text(a, "Can I stream right now?", 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 2);
        body.addView(title, KynthosUi.matchWidth());
        TextView state = KynthosUi.text(a, ready.title + (ready.route.isEmpty() ? "" : " · " + ready.route + (ready.ms == null ? "" : " · " + ready.ms + " ms")), 13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2);
        LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
        sp.topMargin = KynthosUi.dp(a, 4);
        sp.bottomMargin = KynthosUi.dp(a, 14);
        body.addView(state, sp);

        TextView[] values = new TextView[6];
        String[] labels = {"Temperature", "Graphics memory", "Battery", "Streaming host", "Last saves backup", "Route"};
        String[] start = {"...", "...", "...", ready.tone == LaptopStatus.Tone.OK ? "Answering" : "-", "...", ready.route.isEmpty() ? "-" : ready.route};
        for (int row = 0; row < 3; row++) {
            LinearLayout line = new LinearLayout(a);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 2; col++) {
                int i = row * 2 + col;
                LinearLayout tile = new LinearLayout(a);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setBackground(PhoneTheme.isV79(a)
                        ? KynthosUi.glass(KynthosUi.SURFACE, KynthosUi.BORDER, KynthosUi.RADIUS_INNER, a)
                        : KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, KynthosUi.RADIUS_INNER, a));
                tile.setPadding(KynthosUi.dp(a, 12), KynthosUi.dp(a, 10), KynthosUi.dp(a, 12), KynthosUi.dp(a, 10));
                tile.addView(KynthosUi.text(a, labels[i].toUpperCase(Locale.US), 10, KynthosUi.MUTED, KynthosUi.Weight.MONO, 1));
                values[i] = KynthosUi.text(a, start[i], 16, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2);
                LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                vp.topMargin = KynthosUi.dp(a, 6);
                tile.addView(values[i], vp);
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col == 0) tp.rightMargin = KynthosUi.dp(a, 10);
                line.addView(tile, tp);
                KynthosMotion.enter(tile, i);
            }
            LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
            lp.bottomMargin = KynthosUi.dp(a, 10);
            body.addView(line, lp);
        }

        if (ready.fix != null && actions != null) {
            addButton(a, body, d, ready.fix.label, true, () -> actions.onFix(ready.fix));
        }
        if (ready.state == LaptopStatus.State.READY && actions != null) {
            addButton(a, body, d, "Sleep the PC", false, actions::onSleep);
        }
        d.show();

        if (ready.tone != LaptopStatus.Tone.BAD) {
            KynthosTasks.run(a, () -> {
                try {
                    return new KynthosApi.PcReady[]{api.ready()};
                } catch (Exception e) {
                    return new KynthosApi.PcReady[]{null};
                }
            }, r -> {
                if (!d.isShowing()) return;
                fill(values, r[0], ready);
                // The numbers arrive with a short fade-up instead of jumping in over the dots.
                for (TextView v : values) {
                    if (!KynthosMotion.enabledFor(v)) break;
                    v.setAlpha(0f);
                    v.setTranslationY(KynthosUi.dp(a, 4));
                    v.animate().alpha(1f).translationY(0f).setDuration(KynthosMotion.PRESS_MS * 2).start();
                }
            });
        } else {
            for (int i = 0; i < 3; i++) values[i].setText("-");
            values[4].setText("-");
        }
        return d;
    }

    private static void addButton(Activity a, LinearLayout body, BottomSheetDialog d, String label, boolean accent, Runnable run) {
        TextView b = KynthosUi.text(a, label, 15, accent ? KynthosUi.DAY_INK : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        b.setGravity(Gravity.CENTER);
        b.setBackground(KynthosUi.rounded(accent ? KynthosUi.DAY : Color.argb(31, 255, 255, 255), 0, 99, a));
        b.setPadding(0, KynthosUi.dp(a, 14), 0, KynthosUi.dp(a, 14));
        b.setOnClickListener(v -> {
            d.dismiss();
            run.run();
        });
        KynthosViews.focusable(b);
        KynthosMotion.press(b);
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(a, 8);
        body.addView(b, lp);
    }

    private static void fill(TextView[] v, KynthosApi.PcReady r, LaptopStatus.Info ready) {
        if (r == null) {
            for (int i : new int[]{0, 1, 2, 4}) v[i].setText("-");
            return;
        }
        Float hot = r.gpu_celsius != null ? r.gpu_celsius : r.cpu_celsius;
        v[0].setText(hot == null ? "-" : Math.round(hot) + " °C");
        v[1].setText(r.gpu_memory_used_mb == null || r.gpu_memory_total_mb == null ? "-"
                : String.format(Locale.US, "%.1f of %.0f GB", r.gpu_memory_used_mb / 1024f, r.gpu_memory_total_mb / 1024f));
        v[2].setText(r.battery_percent == null ? "No battery"
                : r.battery_percent + "%" + (Boolean.TRUE.equals(r.plugged_in) ? " · plugged in" : ""));
        v[3].setText(r.host_answering ? "Answering" : "Not answering");
        v[4].setText(backup(r.last_backup));
    }

    /** "Today 02:10", "Yesterday 02:10" or the date, from the PC's local time; "-" when there is no backup. */
    static String backup(String iso) {
        if (iso == null || iso.length() < 16) return "-";
        String day = iso.substring(0, 10);
        String time = iso.substring(11, 16);
        java.util.Calendar now = java.util.Calendar.getInstance();
        String today = String.format(Locale.US, "%04d-%02d-%02d", now.get(java.util.Calendar.YEAR), now.get(java.util.Calendar.MONTH) + 1,
                now.get(java.util.Calendar.DAY_OF_MONTH));
        now.add(java.util.Calendar.DAY_OF_MONTH, -1);
        String yesterday = String.format(Locale.US, "%04d-%02d-%02d", now.get(java.util.Calendar.YEAR), now.get(java.util.Calendar.MONTH) + 1,
                now.get(java.util.Calendar.DAY_OF_MONTH));
        if (day.equals(today)) return "Today " + time;
        if (day.equals(yesterday)) return "Yesterday " + time;
        return day + " " + time;
    }
}
