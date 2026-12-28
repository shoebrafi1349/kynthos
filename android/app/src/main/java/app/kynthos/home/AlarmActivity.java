package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Kynthos TV Alarm Clock phone activity (round 82).
 * Displays TV status, missed alarm banners, next alarm summary with Skip Next action,
 * nap presets, alarm cards with WAITING TO SEND indicators, toggle switches, and editor sheet.
 */
public class AlarmActivity extends Activity {
    private static final long POLL_INTERVAL_MS = 6000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout rootFrame;
    private ScrollView scrollView;
    private LinearLayout contentBox;
    private TvRemote tvRemote;
    private TvRemote.Status currentTvStatus;
    private boolean isOffline;

    // Local ringing and snoozed states if active
    private Alarm ringingAlarm;
    private int snoozeCount;
    private Integer snoozedUntilMinutes;

    private final Runnable onAlarmsChanged = this::render;
    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            refreshTvStatus();
            flushOfflineQueue();
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    public static void open(Context c) {
        c.startActivity(new Intent(c, AlarmActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);

        tvRemote = TvRemotes.get(this);

        rootFrame = new FrameLayout(this);
        if (!PhoneTheme.look()) KynthosBlocks.page(rootFrame);

        scrollView = new ScrollView(this);
        scrollView.setVerticalScrollBarEnabled(false);
        contentBox = new LinearLayout(this);
        contentBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.setPadding(KynthosBlocks.cqw(this, 4), KynthosBlocks.cqw(this, 2), KynthosBlocks.cqw(this, 4), KynthosBlocks.cqw(this, 18));
        scrollView.addView(contentBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rootFrame.addView(scrollView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Floating Action Button: + New alarm
        View fab = buildFab();
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fabLp.gravity = Gravity.BOTTOM | Gravity.END;
        fabLp.setMargins(0, 0, KynthosBlocks.cqw(this, 4), KynthosBlocks.cqw(this, 4));
        rootFrame.addView(fab, fabLp);

        if (PhoneTheme.look()) {
            LinearLayout page = KynthosScreens.page(this);
            View header = SubPage.header(this, "Alarms");
            page.addView(header, KynthosUi.matchWidth());
            KynthosBlocks.scene(page, header, KynthosScene.Time.NIGHT);
            page.addView(rootFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            setContentView(page);
        } else {
            setContentView(rootFrame);
        }
        AlarmStore.setListener(onAlarmsChanged);
    }

    @Override
    protected void onResume() {
        super.onResume();
        AlarmStore.clearRung(this, System.currentTimeMillis());
        handler.post(pollTask);
        render();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(pollTask);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        AlarmStore.clearListener(onAlarmsChanged);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        AlarmEditorSheet.handleActivityResult(requestCode, resultCode, data);
    }

    private void refreshTvStatus() {
        if (tvRemote == null) return;
        tvRemote.status((status, problem) -> {
            currentTvStatus = status;
            isOffline = status == null || status.state == TvRemote.State.UNREACHABLE;
            render();
        });
    }

    private void flushOfflineQueue() {
        KynthosTasks.runQuietWith(this, () -> {
            KynthosConfig config = KynthosConfig.load(this);
            if (config == null) return 0;
            KynthosApi api = new KynthosApi(config);
            return AlarmStore.flushQueue(this, api);
        }, count -> {
            if (count != null && count > 0) {
                KynthosBlocks.toast(this, "Sent " + count + " change" + (count > 1 ? "s" : "") + " to the TV");
                render();
            }
        }, null);
    }

    private void render() {
        if (contentBox == null) return;
        contentBox.removeAllViews();

        List<Alarm> alarms = AlarmStore.load(this);
        List<Alarm> missed = AlarmStore.loadMissed(this);

        // Header: Back button and "Alarms" title
        if (!PhoneTheme.look()) contentBox.addView(buildHeader());

        // TV status tile
        contentBox.addView(buildTvStatusTile());

        // Conditional banners: Missed alarms
        for (int i = 0; i < missed.size(); i++) {
            contentBox.addView(buildMissedCard(missed.get(i), i));
        }

        // Active Ringing card
        if (ringingAlarm != null) {
            contentBox.addView(buildRingingCard());
        }

        // Snoozed card
        if (snoozedUntilMinutes != null) {
            contentBox.addView(buildSnoozedCard());
        }

        // Next alarm summary card
        contentBox.addView(buildNextAlarmCard(alarms));

        // Nap presets row
        contentBox.addView(buildNapPresets());

        // Alarms list heading
        LinearLayout listHead = KynthosUi.row(this);
        listHead.setGravity(Gravity.CENTER_VERTICAL);
        listHead.setPadding(0, KynthosBlocks.cqw(this, 3), 0, KynthosBlocks.cqw(this, 1.5f));
        TextView listTitle = KynthosBlocks.text(this, "Your alarms", 4.2f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        listHead.addView(listTitle, KynthosUi.grow());
        TextView countBadge = KynthosBlocks.text(this, String.valueOf(alarms.size()), 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        listHead.addView(countBadge, KynthosUi.wrap());
        contentBox.addView(listHead);

        // Alarm cards
        for (Alarm alarm : alarms) {
            contentBox.addView(buildAlarmCard(alarm));
        }
        KynthosMotion.pressAll(contentBox);
        if (!entered) {
            entered = true;
            KynthosMotion.enterChildren(contentBox);
        }
    }

    /** The cards settle in once when the screen opens, not again after each change. */
    private boolean entered;

    private View buildHeader() {
        LinearLayout row = KynthosUi.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 0, 0, KynthosBlocks.cqw(this, 2));

        View back = KynthosBlocks.iconButton(this, KynthosBlocks.icon(this, KynthosBlocks.Icon.BACK, 4.2f, KynthosUi.TEXT), "Back to TV page", v -> finish());
        row.addView(back);

        TextView title = KynthosBlocks.text(this, "Alarms", 6.5f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        LinearLayout.LayoutParams tp = KynthosUi.wrap();
        tp.setMarginStart(KynthosBlocks.cqw(this, 3));
        row.addView(title, tp);

        return row;
    }

    private View buildTvStatusTile() {
        LinearLayout tile = KynthosUi.row(this);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, this));
        int p = KynthosBlocks.cqw(this, 3);
        tile.setPadding(p, p, p, p);

        boolean isTvOn = currentTvStatus != null && currentTvStatus.state == TvRemote.State.ON;
        boolean isTvOff = currentTvStatus != null && currentTvStatus.state == TvRemote.State.OFF;

        // Dot indicator
        View dot = new View(this);
        int dotColor = isTvOn ? 0xFF4ADE80 : Color.argb(120, 255, 255, 255);
        dot.setBackground(KynthosBlocks.shape(dotColor, 0, 50, this));
        int ds = KynthosBlocks.cqw(this, 2.4f);
        tile.addView(dot, new LinearLayout.LayoutParams(ds, ds));

        // Texts
        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        String mainState;
        String subState;
        // Only what the TV really said: nothing is claimed before the TV answers.
        if (currentTvStatus == null && !isOffline) {
            mainState = "Checking the TV...";
            subState = "Alarms ring on the TV while it is on";
        } else if (isOffline) {
            mainState = "Can't reach the TV";
            subState = "Alarms are kept here and sent when the TV is back";
        } else if (isTvOff) {
            mainState = "TV is in standby";
            subState = "Alarms will not ring until the TV is on";
        } else {
            mainState = "TV is on";
            subState = "Alarms ring on the TV while it is on";
        }

        TextView mainTv = KynthosBlocks.text(this, mainState, 3.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        textCol.addView(mainTv);
        TextView subTv = KynthosBlocks.text(this, subState, 2.7f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        textCol.addView(subTv);

        LinearLayout.LayoutParams cp = KynthosUi.grow();
        cp.setMarginStart(KynthosBlocks.cqw(this, 2.5f));
        tile.addView(textCol, cp);

        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = KynthosBlocks.cqw(this, 2);
        tile.setLayoutParams(lp);
        return tile;
    }

    private View buildMissedCard(Alarm alarm, int index) {
        LinearLayout card = KynthosUi.row(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, Color.argb(128, 242, 184, 75), 4, this));
        int p = KynthosBlocks.cqw(this, 3);
        card.setPadding(p, p, p, p);

        TextView icon = KynthosBlocks.text(this, "🔔", 4f, Color.parseColor("#F2B84B"), KynthosUi.Weight.REGULAR);
        card.addView(icon);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        String title = "Missed: " + alarm.formatTime12() + " " + (alarm.label != null && !alarm.label.isEmpty() ? alarm.label : "Alarm");
        TextView head = KynthosBlocks.text(this, title, 3.2f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        textCol.addView(head);

        TextView sub = KynthosBlocks.text(this, "The TV was off, so it did not ring. Turn the TV on before bed to hear it.", 2.6f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        textCol.addView(sub);

        LinearLayout.LayoutParams cp = KynthosUi.grow();
        cp.setMarginStart(KynthosBlocks.cqw(this, 2.5f));
        card.addView(textCol, cp);

        TextView close = KynthosBlocks.text(this, "✕", 4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        close.setPadding(KynthosBlocks.cqw(this, 2), KynthosBlocks.cqw(this, 1), KynthosBlocks.cqw(this, 2), KynthosBlocks.cqw(this, 1));
        KynthosViews.focusable(close);
        close.setOnClickListener(v -> AlarmStore.dismissMissed(this, index));
        card.addView(close);

        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = KynthosBlocks.cqw(this, 2);
        card.setLayoutParams(lp);
        return card;
    }

    private View buildRingingCard() {
        LinearLayout card = KynthosUi.row(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, Color.argb(180, 125, 211, 252), 4, this));
        int p = KynthosBlocks.cqw(this, 3);
        card.setPadding(p, p, p, p);

        TextView icon = KynthosBlocks.text(this, "🔔", 4.5f, Color.parseColor("#7DD3FC"), KynthosUi.Weight.REGULAR);
        card.addView(icon);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView head = KynthosBlocks.text(this, "Ringing on the TV: " + ringingAlarm.formatTime12(), 3.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        textCol.addView(head);

        String snInfo = snoozeCount > 0 ? "Snoozed " + snoozeCount + " of " + ringingAlarm.maxSn : "Not snoozed yet";
        TextView sub = KynthosBlocks.text(this, snInfo, 2.7f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        textCol.addView(sub);

        LinearLayout btnRow = KynthosUi.row(this);
        btnRow.setPadding(0, KynthosBlocks.cqw(this, 1.5f), 0, 0);

        TextView snBtn = KynthosBlocks.text(this, "Snooze", 3f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        snBtn.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3, this));
        snBtn.setPadding(KynthosBlocks.cqw(this, 3), KynthosBlocks.cqw(this, 1), KynthosBlocks.cqw(this, 3), KynthosBlocks.cqw(this, 1));
        KynthosViews.focusable(snBtn);
        snBtn.setOnClickListener(v -> handlePhoneSnooze());
        btnRow.addView(snBtn);

        TextView dmBtn = KynthosBlocks.text(this, "Dismiss", 3f, KynthosUi.DAY_INK, KynthosUi.Weight.SEMIBOLD);
        dmBtn.setBackground(KynthosBlocks.shape(KynthosUi.DAY, 0, 3, this));
        dmBtn.setPadding(KynthosBlocks.cqw(this, 3), KynthosBlocks.cqw(this, 1), KynthosBlocks.cqw(this, 3), KynthosBlocks.cqw(this, 1));
        LinearLayout.LayoutParams dmp = KynthosUi.wrap();
        dmp.setMarginStart(KynthosBlocks.cqw(this, 2));
        KynthosViews.focusable(dmBtn);
        dmBtn.setOnClickListener(v -> handlePhoneDismiss());
        btnRow.addView(dmBtn, dmp);

        textCol.addView(btnRow);

        LinearLayout.LayoutParams cp = KynthosUi.grow();
        cp.setMarginStart(KynthosBlocks.cqw(this, 2.5f));
        card.addView(textCol, cp);

        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = KynthosBlocks.cqw(this, 2);
        card.setLayoutParams(lp);
        return card;
    }

    private View buildSnoozedCard() {
        LinearLayout card = KynthosUi.row(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, this));
        int p = KynthosBlocks.cqw(this, 3);
        card.setPadding(p, p, p, p);

        TextView icon = KynthosBlocks.text(this, "🔔", 4f, Color.parseColor("#F2B84B"), KynthosUi.Weight.REGULAR);
        card.addView(icon);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        String untilText = snoozedUntilMinutes != null ? Alarm.formatTime12(snoozedUntilMinutes) : "";
        TextView head = KynthosBlocks.text(this, "Snoozed until " + untilText, 3.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        textCol.addView(head);

        TextView sub = KynthosBlocks.text(this, ringingAlarm != null && ringingAlarm.label != null ? ringingAlarm.label : "Alarm", 2.7f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        textCol.addView(sub);

        LinearLayout.LayoutParams cp = KynthosUi.grow();
        cp.setMarginStart(KynthosBlocks.cqw(this, 2.5f));
        card.addView(textCol, cp);

        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = KynthosBlocks.cqw(this, 2);
        card.setLayoutParams(lp);
        return card;
    }

    private void handlePhoneSnooze() {
        if (ringingAlarm == null) return;
        AlarmDecision.SnoozeResult sr = AlarmDecision.snooze(ringingAlarm, snoozeCount);
        if (!sr.ok) {
            KynthosBlocks.toast(this, "No snoozes left. Dismiss it.");
            return;
        }
        snoozeCount = sr.newSnoozeCount;
        snoozedUntilMinutes = sr.newFireTimeMinutes;
        ringingAlarm = null;
        TvEvents.send(this, TvEvent.ALARM_SNOOZE, TvEvent.alarmActionData(0L, "snooze"), null, null);
        KynthosBlocks.toast(this, "Snoozed");
        render();
    }

    private void handlePhoneDismiss() {
        if (ringingAlarm != null) {
            AlarmDecision.dismiss(ringingAlarm);
            TvEvents.send(this, TvEvent.ALARM_DISMISS, TvEvent.alarmActionData(ringingAlarm.id, "dismiss"), null, null);
        }
        ringingAlarm = null;
        snoozedUntilMinutes = null;
        snoozeCount = 0;
        KynthosBlocks.toast(this, "Alarm dismissed");
        render();
    }

    private View buildNextAlarmCard(List<Alarm> alarms) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, this));
        int p = KynthosBlocks.cqw(this, 3.6f);
        card.setPadding(p, p, p, p);

        // Round 82: the label in small spaced capitals.
        TextView lbl = KynthosBlocks.text(this, "NEXT ALARM", 2.5f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
        lbl.setLetterSpacing(0.14f);
        card.addView(lbl);

        Calendar cal = Calendar.getInstance();
        int nowMinutes = Alarm.currentNowMinutes(cal);
        int todayIndex = Alarm.currentDayIndex(cal);

        Alarm bestAlarm = null;
        Integer bestMinutes = null;

        for (Alarm a : alarms) {
            if (!a.on) continue;
            Integer diff = a.untilMin(nowMinutes, todayIndex);
            if (diff != null && (bestMinutes == null || diff < bestMinutes)) {
                bestMinutes = diff;
                bestAlarm = a;
            }
        }

        String bigTimeStr = bestAlarm != null ? bestAlarm.formatTime12() : alarms.isEmpty() ? "No alarms yet" : "All off";
        TextView bigTime = KynthosBlocks.text(this, bigTimeStr, bestAlarm != null ? 10f : 7f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        bigTime.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        card.addView(bigTime);

        LinearLayout row = KynthosUi.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, KynthosBlocks.cqw(this, 1.5f), 0, 0);

        String subText;
        if (bestAlarm != null) {
            String until = Alarm.untilText(bestMinutes, nowMinutes, todayIndex);
            subText = until + " · " + (bestAlarm.label != null && !bestAlarm.label.isEmpty() ? bestAlarm.label : "Alarm");
        } else if (alarms.isEmpty()) {
            subText = "Tap New alarm, or start a nap timer below";
        } else {
            subText = "Switch one on below and it rings on the TV";
        }
        TextView subView = KynthosBlocks.text(this, subText, 3.1f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        row.addView(subView, KynthosUi.grow());

        if (bestAlarm != null) {
            final Alarm nextAlarm = bestAlarm;
            TextView skipBtn = KynthosBlocks.text(this, nextAlarm.skip ? "Undo skip" : "Skip next", 2.9f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
            skipBtn.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3, this));
            skipBtn.setPadding(KynthosBlocks.cqw(this, 2.5f), KynthosBlocks.cqw(this, 1), KynthosBlocks.cqw(this, 2.5f), KynthosBlocks.cqw(this, 1));
            KynthosViews.focusable(skipBtn);
            skipBtn.setOnClickListener(v -> {
                nextAlarm.skip = !nextAlarm.skip;
                commitAlarm(nextAlarm);
            });
            row.addView(skipBtn);
        }

        card.addView(row);

        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = KynthosBlocks.cqw(this, 2);
        card.setLayoutParams(lp);
        return card;
    }

    private View buildNapPresets() {
        LinearLayout row = KynthosUi.row(this);
        row.setPadding(0, 0, 0, KynthosBlocks.cqw(this, 2));

        int[] mins = {10, 30, 60};
        String[] labels = {"10 min", "30 min", "1 hour"};

        for (int i = 0; i < mins.length; i++) {
            final int m = mins[i];
            TextView btn = KynthosBlocks.text(this, labels[i], 3.2f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
            btn.setGravity(Gravity.CENTER);
            btn.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, this));
            btn.setMinHeight(KynthosBlocks.cqw(this, 9.5f));
            LinearLayout.LayoutParams bp = KynthosUi.grow();
            if (i > 0) bp.setMarginStart(KynthosBlocks.cqw(this, 1.5f));
            KynthosViews.focusable(btn);
            btn.setOnClickListener(v -> createNapAlarm(m));
            row.addView(btn, bp);
        }

        TextView customBtn = KynthosBlocks.text(this, "45 min", 3.2f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        customBtn.setGravity(Gravity.CENTER);
        customBtn.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, this));
        customBtn.setMinHeight(KynthosBlocks.cqw(this, 9.5f));
        LinearLayout.LayoutParams cp = KynthosUi.grow();
        cp.setMarginStart(KynthosBlocks.cqw(this, 1.5f));
        KynthosViews.focusable(customBtn);
        customBtn.setOnClickListener(v -> createNapAlarm(45));
        row.addView(customBtn, cp);

        return row;
    }

    private void createNapAlarm(int minutes) {
        Calendar cal = Calendar.getInstance();
        int now = Alarm.currentNowMinutes(cal);
        Alarm nap = new Alarm();
        nap.id = System.currentTimeMillis();
        nap.t = (now + minutes) % 1440;
        nap.label = "Nap";
        nap.days = new int[]{0, 0, 0, 0, 0, 0, 0};
        nap.on = true;
        nap.nap = true;
        nap.snd = new AlarmSound(AlarmSound.SRC_TONE, "Soft bells");
        nap.fb = "Soft bells";
        nap.gentle = 15;
        nap.snooze = 5;
        nap.maxSn = 1;
        nap.silence = 5;
        nap.skip = false;
        nap.q = false;

        commitAlarm(nap);
        KynthosBlocks.toast(this, "Nap alarm set for " + nap.formatTime12());
    }

    private View buildAlarmCard(Alarm alarm) {
        LinearLayout card = KynthosUi.row(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, this));
        int p = KynthosBlocks.cqw(this, 3.2f);
        card.setPadding(p, p, p, p);

        // Time display
        Alarm.Time12 t12 = Alarm.splitTime12(alarm.t);
        TextView timeView = KynthosBlocks.text(this, t12.h + ":" + t12.m + " " + t12.ap, 6.2f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        timeView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        if (!alarm.on) timeView.setAlpha(0.45f);
        card.addView(timeView);

        // Middle details: Label, Repeat, Sound, and WAITING TO SEND
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        if (!alarm.on) mid.setAlpha(0.45f);

        String labelText = alarm.label != null && !alarm.label.isEmpty() ? alarm.label : "Alarm";
        TextView lblView = KynthosBlocks.text(this, labelText, 3.5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        mid.addView(lblView);

        Calendar cal = Calendar.getInstance();
        Integer diff = alarm.on ? alarm.untilMin(Alarm.currentNowMinutes(cal), Alarm.currentDayIndex(cal)) : null;
        String rep = alarm.daysSummary()
                + (alarm.skip ? " · skipping next" : "")
                + (alarm.on && diff != null ? " · in " + (diff < 60 ? diff + " min" : (diff / 60) + " h") : "");
        TextView repView = KynthosBlocks.text(this, rep, 2.7f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        mid.addView(repView);

        TextView sndView = KynthosBlocks.text(this, "♪ " + alarm.snd.displayText(), 2.7f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        mid.addView(sndView);

        if (alarm.q) {
            TextView qView = KynthosBlocks.text(this, "WAITING TO SEND", 2.2f, Color.parseColor("#F2B84B"), KynthosUi.Weight.MONO);
            qView.setBackground(KynthosBlocks.shape(Color.argb(50, 242, 184, 75), 0, 50, this));
            qView.setPadding(KynthosBlocks.cqw(this, 2), KynthosBlocks.cqw(this, 0.4f), KynthosBlocks.cqw(this, 2), KynthosBlocks.cqw(this, 0.4f));
            LinearLayout.LayoutParams qp = KynthosUi.wrap();
            qp.topMargin = KynthosBlocks.cqw(this, 0.8f);
            mid.addView(qView, qp);
        }

        LinearLayout.LayoutParams mp = KynthosUi.grow();
        mp.setMarginStart(KynthosBlocks.cqw(this, 3));
        mp.setMarginEnd(KynthosBlocks.cqw(this, 2));
        card.addView(mid, mp);

        // Toggle Switch
        View sw = KynthosBlocks.toggle(this, alarm.on, on -> {
            alarm.on = on;
            commitAlarm(alarm);
        });
        card.addView(sw);

        // Clicking the card opens editor
        KynthosViews.focusable(card);
        card.setOnClickListener(v -> openEditor(alarm));

        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = KynthosBlocks.cqw(this, 1.8f);
        card.setLayoutParams(lp);
        return card;
    }

    private View buildFab() {
        TextView fab = KynthosBlocks.text(this, "+ New alarm", 3.6f, KynthosUi.DAY_INK, KynthosUi.Weight.BOLD);
        fab.setGravity(Gravity.CENTER);
        fab.setBackground(KynthosBlocks.shape(KynthosUi.DAY, 0, 50, this));
        fab.setElevation(KynthosBlocks.cqw(this, 2));
        fab.setPadding(KynthosBlocks.cqw(this, 5), KynthosBlocks.cqw(this, 2.6f), KynthosBlocks.cqw(this, 5), KynthosBlocks.cqw(this, 2.6f));
        KynthosViews.focusable(fab);
        fab.setOnClickListener(v -> openEditor(null));
        return fab;
    }

    private void openEditor(Alarm alarm) {
        AlarmEditorSheet.show(this, alarm, this::commitAlarm, this::deleteWithUndo);
    }

    private void commitAlarm(Alarm alarm) {
        AlarmStore.noteOnce(alarm, System.currentTimeMillis());
        if (isOffline) {
            alarm.q = true;
            AlarmStore.saveAlarm(this, alarm, true);
            KynthosBlocks.toast(this, "Saved on this phone. It reaches the TV when it is reachable.");
            render();
            return;
        }

        // Send to TV via event channel
        TvEvents.send(this, TvEvent.ALARM_SET, TvEvent.alarmSetData(alarm), () -> {
            alarm.q = false;
            AlarmStore.saveAlarm(this, alarm, false);
            render();
        }, err -> {
            alarm.q = true;
            AlarmStore.saveAlarm(this, alarm, true);
            KynthosBlocks.toast(this, "Saved on this phone. It reaches the TV when it is reachable.");
            render();
        });
    }

    private void deleteWithUndo(Alarm alarm) {
        AlarmStore.deleteAlarm(this, alarm.id);
        TvEvents.send(this, TvEvent.ALARM_DELETE, TvEvent.alarmActionData(alarm.id, "delete"), null, null);

        // 5-second undo toast
        KynthosBlocks.toast(this, "Alarm deleted", NoticeLogic.Kind.OK, "Undo", () -> {
            AlarmStore.saveAlarm(this, alarm, false);
            TvEvents.send(this, TvEvent.ALARM_SET, TvEvent.alarmSetData(alarm), null, null);
            render();
        });
        render();
    }
}
