package app.kynthos.home;

import android.app.Activity;
import android.animation.ValueAnimator;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * The PC's power sheet (round 57 pcpower): the PC's name, then Lock (sign-in screen), Sleep (wake it from here later),
 * Shut down (asks first) and Restart (asks first). Restart and Shut down ask the PC first: it answers with what would be
 * interrupted and a token, and only the second call (with the token) acts.
 */
final class PowerSheet {
    private PowerSheet() {}

    static BottomSheetDialog open(Activity a, KynthosApi api, String pcName) {
        LinearLayout body = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, body);
        TextView title = KynthosBlocks.text(a, pcName.isEmpty() ? "PC" : pcName, 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        LinearLayout.LayoutParams tp = KynthosUi.matchWidth();
        tp.bottomMargin = KynthosBlocks.cqw(a, 1.5f);
        body.addView(title, tp);
        LinearLayout rows = KynthosBlocks.rows(a);
        KynthosBlocks.row(a, rows, "Lock", null, KynthosBlocks.value(a, "sign-in screen")).setOnClickListener(v -> {
            d.dismiss();
            KynthosTasks.run(a, () -> api.power("lock", null), r -> KynthosTasks.toast(a, "PC locked"));
        });
        KynthosBlocks.row(a, rows, "Sleep", null, KynthosBlocks.value(a, "wake it from here later")).setOnClickListener(v -> {
            d.dismiss();
            KynthosTasks.run(a, () -> api.power("sleep", null), r -> KynthosTasks.toast(a, "The PC is going to sleep"));
        });
        addHoldRow(a, api, rows, "Shut down", "shutdown", d);
        addHoldRow(a, api, rows, "Restart", "restart", d);
        body.addView(rows, KynthosUi.matchWidth());
        LinearLayout extra = new LinearLayout(a);
        extra.setOrientation(LinearLayout.VERTICAL);
        body.addView(extra, KynthosUi.matchWidth());
        loadExtras(a, api, extra);
        d.show();
        return d;
    }

    /** Shut down and Restart are press-and-hold (1.2 s) instead of a question: a red fill shows the hold. */
    private static void addHoldRow(Activity a, KynthosApi api, LinearLayout rows, String label, String action,
                                   BottomSheetDialog d) {
        LinearLayout row = KynthosBlocks.row(a, rows, label, null, KynthosBlocks.value(a, "hold to confirm"));
        ClipDrawable fill = new ClipDrawable(new ColorDrawable(Color.argb(90, 251, 113, 133)), Gravity.START, ClipDrawable.HORIZONTAL);
        fill.setLevel(0);
        row.setBackground(fill);
        ValueAnimator hold = ValueAnimator.ofInt(0, 10000);
        hold.setDuration(KynthosHardware.HOLD_MS);
        hold.setInterpolator(new android.view.animation.LinearInterpolator());
        hold.addUpdateListener(an -> fill.setLevel((int) an.getAnimatedValue()));
        boolean[] finished = {false};
        hold.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (!finished[0]) return;
                d.dismiss();
                run(a, api, action);
            }
        });
        row.setContentDescription(label + ", hold to confirm");
        row.setOnClickListener(v -> KynthosTasks.toast(a, "Hold " + label.toLowerCase(java.util.Locale.US) + " for a moment to confirm"));
        row.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    finished[0] = false;
                    hold.start();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (hold.isRunning()) {
                        hold.cancel();
                        fill.setLevel(0);
                        if (e.getActionMasked() == MotionEvent.ACTION_UP) v.performClick();
                    }
                    return true;
                default:
                    return true;
            }
        });
        hold.addUpdateListener(an -> {
            if (an.getAnimatedFraction() >= 1f) finished[0] = true;
        });
    }

    /** The PC asks nothing back after a deliberate hold: the first call returns the token, the second one acts. */
    private static void run(Activity a, KynthosApi api, String action) {
        KynthosTasks.run(a, () -> {
            KynthosApi.PowerResponse first = api.power(action, null);
            if (first.done || first.confirm == null) return first;
            return api.power(action, first.confirm);
        }, r -> KynthosTasks.toast(a, r.warning != null ? r.warning : "restart".equals(action) ? "Restarting" : "Shutting down"));
    }

    /** The power plan and "Stay awake while streaming", shown only when this PC reports a plan. */
    private static void loadExtras(Activity a, KynthosApi api, LinearLayout extra) {
        String pc = KynthosPcs.inUseId(a);
        boolean laptop = PcWord.isLaptopInUse(a);
        KynthosTasks.runQuiet(a, () -> HardwareClient.get(api, pc, laptop), h -> {
            if (h == null || h.power == null || h.power.plan == null || a.isFinishing()) return;
            extra.addView(SetBlocks.groupLabel(a, "Power plan"), KynthosUi.matchWidth());
            java.util.List<String> ids = KynthosHardware.planIds(h);
            String[] labels = new String[ids.size()];
            int sel = 0;
            for (int i = 0; i < labels.length; i++) {
                labels[i] = KynthosHardware.planLabel(ids.get(i));
                if (ids.get(i).equalsIgnoreCase(h.power.plan)) sel = i;
            }
            LinearLayout seg = KynthosBlocks.seg(a, labels, sel, i -> {
                java.util.Map<String, Object> m = new java.util.HashMap<>();
                m.put("plan", ids.get(i));
                KynthosTasks.run(a, () -> HardwareClient.post(api, pc, laptop, "/pc/power/plan", m), fresh -> {
                    extra.removeAllViews();
                    loadExtras(a, api, extra);
                });
            });
            extra.addView(seg, SubPage.top(a, 1));
            LinearLayout rows = KynthosBlocks.rows(a);
            KynthosBlocks.row(a, rows, "Stay awake while streaming", "Windows will not sleep mid-game",
                    KynthosBlocks.toggle(a, h.power.stay_awake_streaming, on -> {
                        java.util.Map<String, Object> m = new java.util.HashMap<>();
                        m.put("enabled", on);
                        KynthosTasks.run(a, () -> HardwareClient.post(api, pc, laptop, "/pc/power/stay-awake", m), fresh -> { });
                    }));
            extra.addView(rows, SubPage.top(a, 2));
        }, null);
    }
}
