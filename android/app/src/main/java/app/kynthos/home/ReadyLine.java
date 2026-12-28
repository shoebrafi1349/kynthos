package app.kynthos.home;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * Ready check on the phone's game page (round 128): a small line under Play, and the sheet it opens. The line
 * first says what the phone already knows; tapping it runs the check ({@link ReadyCheck}) and offers one fix.
 * It never blocks Play.
 */
final class ReadyLine {
    /** What the page does for the sheet. */
    interface Page {
        void wake();
    }

    private final Activity a;
    private final KynthosApi api;
    private final Page page;
    /** The page's Play button: "Play now" in the sheet does exactly what it does. */
    private View playButton;
    private BottomSheetDialog sheet;
    private LinearLayout body;
    /** Raised by every new run and every stop, so an old run's answer is thrown away. */
    private volatile int run;
    private ReadyLogic.Facts facts;
    private ReadyLogic.Verdict checked;
    private String appUuid;
    private boolean pcAsleep;
    private TextView lineText;
    private View lineDot;
    private TextView lineHint;
    private boolean guideOpen;

    ReadyLine(Activity a, KynthosApi api, Page page) {
        this.a = a;
        this.api = api;
        this.page = page;
    }

    void pageButton(View play) {
        playButton = play;
    }

    /** The line for a freshly drawn page. {@code asleep} is what the page itself found when it loaded. */
    View line(String appUuid, boolean asleep) {
        this.appUuid = appUuid;
        if (asleep != pcAsleep) checked = null; // the PC woke or slept: an older result no longer holds
        this.pcAsleep = asleep;
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(KynthosUi.dp(a, 6), KynthosUi.dp(a, 12), KynthosUi.dp(a, 6), KynthosUi.dp(a, 8));
        lineDot = new View(a);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 8), KynthosUi.dp(a, 8));
        dp.setMarginEnd(KynthosUi.dp(a, 8));
        row.addView(lineDot, dp);
        lineText = KynthosUi.text(a, "", 13, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM, 2);
        row.addView(lineText, KynthosUi.grow());
        lineHint = KynthosUi.text(a, "", 11.5f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        row.addView(lineHint, KynthosUi.wrap());
        row.setContentDescription("Ready check");
        row.setOnClickListener(v -> open());
        KynthosViews.focusable(row);
        KynthosMotion.press(row);
        draw(checked != null ? checked : quick());
        return row;
    }

    /** Play was pressed or the page is going: the check stops and its sheet closes. */
    void stop() {
        run++;
        if (sheet != null && sheet.isShowing()) sheet.dismiss();
        sheet = null;
    }

    private ReadyLogic.Verdict quick() {
        ReadyLogic.Facts f = ReadyCheck.local(a, appUuid);
        if (pcAsleep) {
            f.pc = ReadyLogic.Pc.SILENT;
            f.canWake = KynthosPcState.asleep(false, KynthosWake.canWake(a), KynthosWake.canReachForWake(a));
        }
        return ReadyLogic.decide(f);
    }

    private void draw(ReadyLogic.Verdict v) {
        if (lineText == null) return;
        lineText.setText(v.line);
        lineHint.setText(checked == null ? "10-second check  ›" : "Check again  ›");
        lineDot.setBackground(dot(v.tone));
    }

    private static GradientDrawable dot(ReadyLogic.Tone tone) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color(tone));
        return d;
    }

    private static int color(ReadyLogic.Tone tone) {
        return tone == ReadyLogic.Tone.OK ? KynthosUi.OK : tone == ReadyLogic.Tone.WARN ? KynthosUi.WARN : KynthosUi.ACCENT;
    }

    private void open() {
        stop();
        body = new LinearLayout(a);
        sheet = KynthosBlocks.sheet(a, body);
        // Closed by Back, a swipe or a button: whatever is still measuring gives up.
        sheet.setOnDismissListener(d -> {
            if (sheet == d) {
                run++;
                sheet = null;
            }
        });
        start();
        sheet.show();
    }

    private void start() {
        int mine = ++run;
        checked = null;
        guideOpen = false;
        checking(0);
        String game = appUuid;
        new Thread(() -> {
            ReadyLogic.Facts f = ReadyCheck.run(a, api, game, () -> run != mine,
                    step -> a.runOnUiThread(() -> {
                        if (run == mine) checking(step);
                    }));
            a.runOnUiThread(() -> {
                if (run != mine || f == null || a.isFinishing() || a.isDestroyed()) return;
                facts = f;
                checked = ReadyLogic.decide(f);
                draw(checked);
                result();
            });
        }, "kynthos-ready-check").start();
    }

    /** Keeps the grab handle and writes the title again. */
    private void head(String under) {
        while (body.getChildCount() > 1) body.removeViewAt(1);
        body.addView(KynthosUi.text(a, "Ready check", 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1), KynthosUi.matchWidth());
        TextView t = KynthosUi.text(a, under, 13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2);
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(a, 4);
        lp.bottomMargin = KynthosUi.dp(a, 10);
        body.addView(t, lp);
    }

    private void checking(int step) {
        head("Checking, about 10 seconds. You can still play.");
        String[] names = {"Your connection", "The PC", "The picture you will get"};
        for (int i = 0; i < names.length; i++) {
            add(new ReadyLogic.Row(names[i], ReadyLogic.Tone.OK, i < step ? "Done" : i == step ? "Checking..." : "Waiting", ""),
                    i < step ? KynthosUi.OK : KynthosUi.MUTED);
        }
        button("Play now", true, this::play);
        button("Cancel check", false, () -> sheet.dismiss());
    }

    private void result() {
        if (sheet == null) return;
        ReadyLogic.Verdict v = checked;
        head(v.line);
        add(v.connection, color(v.connection.tone));
        add(v.pc, color(v.pc.tone));
        add(v.picture, color(v.picture.tone));
        if (guideOpen) {
            TextView guide = KynthosUi.text(a, guide(v.fix), 13, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 0);
            guide.setLineSpacing(0, 1.25f);
            LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
            lp.topMargin = KynthosUi.dp(a, 10);
            body.addView(guide, lp);
        }
        TextView main = null;
        switch (v.fix) {
            case PLAY:
                main = button(v.fix.label, true, this::play);
                break;
            case WAKE:
                main = button(v.fix.label, true, () -> {
                    stop();
                    page.wake();
                });
                break;
            case LIGHTER:
                main = button(v.fix.label, true, this::lighter);
                break;
            case SWITCH_5G:
            case MOVE_CLOSER:
                main = button(guideOpen ? "Check again" : v.fix.label, true, () -> {
                    if (guideOpen) {
                        start();
                    } else {
                        guideOpen = true;
                        result();
                    }
                });
                break;
            default:
                main = button(v.fix.label, true, this::start);
                break;
        }
        if (v.offersLighter(facts)) button(ReadyLogic.Fix.LIGHTER.label, false, this::lighter);
        if (v.fix != ReadyLogic.Fix.PLAY) button("Play anyway", false, this::play);
        button("Close", false, () -> sheet.dismiss());
        main.requestFocus();
    }

    /** Where to go, in words, for the fixes only the person can do. */
    static String guide(ReadyLogic.Fix fix) {
        return fix == ReadyLogic.Fix.SWITCH_5G
                ? "1. Open this device's Wi-Fi settings.\n2. Pick your home network whose name ends in 5G, if there is one.\n3. Come back and check again."
                : "1. Move closer to the Wi-Fi router, or leave fewer walls in between.\n2. Then check again.";
    }

    private void lighter() {
        String said = ReadyCheck.useLighter(a, appUuid);
        if (said != null) KynthosBlocks.toast(a, said);
        start();
    }

    private void play() {
        stop();
        if (playButton != null) playButton.performClick();
    }

    private void add(ReadyLogic.Row r, int color) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.addView(KynthosUi.text(a, r.key, 14, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2), KynthosUi.grow());
        top.addView(KynthosUi.text(a, r.result, 13, color, KynthosUi.Weight.MEDIUM, 1), KynthosUi.wrap());
        box.addView(top, KynthosUi.matchWidth());
        if (!r.detail.isEmpty()) {
            TextView detail = KynthosUi.text(a, r.detail, 12.5f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 0);
            LinearLayout.LayoutParams dp = KynthosUi.matchWidth();
            dp.topMargin = KynthosUi.dp(a, 2);
            box.addView(detail, dp);
        }
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(a, 10);
        body.addView(box, lp);
    }

    private TextView button(String label, boolean primary, Runnable action) {
        TextView b = KynthosBlocks.button(a, label, primary);
        b.setOnClickListener(v -> action.run());
        KynthosViews.focusable(b);
        KynthosMotion.press(b);
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(a, primary ? 16 : 8);
        body.addView(b, lp);
        return b;
    }
}
