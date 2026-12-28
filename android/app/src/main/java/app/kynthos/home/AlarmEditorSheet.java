package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.io.InputStream;
import java.util.Arrays;

/**
 * Bottom sheet editor for creating and modifying TV alarms (round 82).
 * Includes hour/minute 5-min step controls, label, repeat presets, sound source selection,
 * gentle wake, snooze settings, preview on TV, duplicate, and delete actions.
 */
public final class AlarmEditorSheet {
    public static final int REQUEST_CODE_AUDIO_FILE = 8201;
    public static final long MAX_AUDIO_BYTES = 20 * 1024 * 1024L; // 20 MB limit

    public interface OnSaveListener {
        void onSave(Alarm alarm);
    }

    public interface OnDeleteListener {
        void onDelete(Alarm alarm);
    }

    private static Alarm activeEditingAlarm;
    private static AlarmEditorSheet activeInstance;

    private final Activity activity;
    private final Alarm original;
    private final Alarm draft;
    private final boolean isNew;
    private final OnSaveListener saveListener;
    private final OnDeleteListener deleteListener;

    private BottomSheetDialog dialog;
    private String activeSoundTab; // "tone", "spotify", "file"
    private TextView hourView;
    private TextView minuteView;
    private TextView amBtn;
    private TextView pmBtn;
    private EditText labelInput;
    private TextView repeatSummaryView;
    private TextView[] dayButtons = new TextView[7];
    private LinearLayout soundContentContainer;
    private TextView fallbackChip;
    private TextView previewBtn;

    // Segment option containers
    private LinearLayout gentleSeg;
    private LinearLayout snoozeSeg;
    private LinearLayout maxSnSeg;
    private LinearLayout silenceSeg;

    public static void show(Activity a, Alarm alarm, OnSaveListener onSave, OnDeleteListener onDelete) {
        AlarmEditorSheet sheet = new AlarmEditorSheet(a, alarm, onSave, onDelete);
        activeInstance = sheet;
        sheet.open();
    }

    public static void handleActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_CODE_AUDIO_FILE && resultCode == Activity.RESULT_OK && data != null && activeInstance != null) {
            Uri uri = data.getData();
            if (uri != null) {
                activeInstance.onAudioFileSelected(uri);
            }
        }
    }

    private AlarmEditorSheet(Activity activity, Alarm alarm, OnSaveListener saveListener, OnDeleteListener deleteListener) {
        this.activity = activity;
        this.isNew = alarm == null;
        this.original = alarm != null ? alarm : new Alarm();
        this.draft = this.original.copy();
        if (this.isNew) {
            this.draft.id = System.currentTimeMillis();
            this.draft.label = "";
            this.draft.days = new int[]{1, 1, 1, 1, 1, 0, 0};
            this.draft.on = true;
            this.draft.snd = new AlarmSound(AlarmSound.SRC_TONE, "Morning light");
            this.draft.fb = "Morning light";
            this.draft.gentle = 30;
            this.draft.snooze = 10;
            this.draft.maxSn = 3;
            this.draft.silence = 10;
            this.draft.skip = false;
            this.draft.q = false;
        }
        activeEditingAlarm = this.draft;
        this.activeSoundTab = this.draft.snd != null ? this.draft.snd.src : AlarmSound.SRC_TONE;
        this.saveListener = saveListener;
        this.deleteListener = deleteListener;
    }

    private void open() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        dialog = KynthosBlocks.sheet(activity, root);

        // Header: Title and Close button
        LinearLayout header = KynthosUi.row(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = KynthosBlocks.text(activity, isNew ? "New alarm" : "Edit alarm", 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        header.addView(title, KynthosUi.grow());

        TextView closeBtn = KynthosBlocks.text(activity, "✕", 4.5f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        closeBtn.setPadding(KynthosBlocks.cqw(activity, 2), KynthosBlocks.cqw(activity, 1), KynthosBlocks.cqw(activity, 2), KynthosBlocks.cqw(activity, 1));
        KynthosViews.focusable(closeBtn);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        header.addView(closeBtn, KynthosUi.wrap());

        LinearLayout.LayoutParams hp = KynthosUi.matchWidth();
        hp.bottomMargin = KynthosBlocks.cqw(activity, 2);
        root.addView(header, hp);

        // Time Picker (Hour column, colon, Minute column, AM/PM toggle)
        root.addView(buildTimePicker(), KynthosUi.matchWidth());

        // Name / Label Field
        root.addView(buildLabelField(), KynthosUi.matchWidth());

        // Repeat Day Selector with Presets
        root.addView(buildRepeatSelector(), KynthosUi.matchWidth());

        // Sound Source Picker (Tones, Spotify, Phone files)
        root.addView(buildSoundSection(), KynthosUi.matchWidth());

        // Segmented Option Controls (Gentle wake, Snooze duration, Max snoozes, Auto-silence)
        root.addView(buildOptionsSection(), KynthosUi.matchWidth());

        // Footer Actions: (Duplicate, Delete if editing) and Save
        root.addView(buildFooter(), KynthosUi.matchWidth());

        dialog.show();
    }

    private View buildTimePicker() {
        LinearLayout row = KynthosUi.row(activity);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, KynthosBlocks.cqw(activity, 2), 0, KynthosBlocks.cqw(activity, 2));

        Alarm.Time12 t12 = Alarm.splitTime12(draft.t);

        // Hour Column: Up arrow, Number, Down arrow
        LinearLayout hCol = new LinearLayout(activity);
        hCol.setOrientation(LinearLayout.VERTICAL);
        hCol.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView hUp = timeArrowButton("▲", () -> adjustHour(1));
        hourView = KynthosBlocks.text(activity, String.valueOf(t12.h), 9f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        hourView.setGravity(Gravity.CENTER);
        TextView hDown = timeArrowButton("▼", () -> adjustHour(-1));

        hCol.addView(hUp);
        hCol.addView(hourView, KynthosUi.wrap());
        hCol.addView(hDown);
        row.addView(hCol, KynthosUi.wrap());

        // Colon separator
        TextView colon = KynthosBlocks.text(activity, ":", 8f, KynthosUi.MUTED, KynthosUi.Weight.BOLD);
        colon.setPadding(KynthosBlocks.cqw(activity, 3), 0, KynthosBlocks.cqw(activity, 3), 0);
        row.addView(colon, KynthosUi.wrap());

        // Minute Column: Up arrow, Number, Down arrow (5-min increments)
        LinearLayout mCol = new LinearLayout(activity);
        mCol.setOrientation(LinearLayout.VERTICAL);
        mCol.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView mUp = timeArrowButton("▲", () -> adjustMinute(5));
        minuteView = KynthosBlocks.text(activity, t12.m, 9f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        minuteView.setGravity(Gravity.CENTER);
        TextView mDown = timeArrowButton("▼", () -> adjustMinute(-5));

        mCol.addView(mUp);
        mCol.addView(minuteView, KynthosUi.wrap()); // as wide as its digits: "00" was cut to "0"
        mCol.addView(mDown);
        row.addView(mCol, KynthosUi.wrap());

        // AM / PM Segmented Control
        LinearLayout apSeg = KynthosUi.row(activity);
        apSeg.setBackground(KynthosBlocks.shape(Color.argb(20, 255, 255, 255), 0, 4, activity));
        int p = KynthosBlocks.cqw(activity, 0.8f);
        apSeg.setPadding(p, p, p, p);

        amBtn = KynthosBlocks.text(activity, "AM", 3.4f, "AM".equals(t12.ap) ? KynthosUi.ON_ACCENT : KynthosUi.MUTED, KynthosUi.Weight.BOLD);
        amBtn.setPadding(KynthosBlocks.cqw(activity, 3), KynthosBlocks.cqw(activity, 1.5f), KynthosBlocks.cqw(activity, 3), KynthosBlocks.cqw(activity, 1.5f));
        if ("AM".equals(t12.ap)) amBtn.setBackground(KynthosBlocks.shape(KynthosUi.ACCENT, 0, 3, activity));
        KynthosViews.focusable(amBtn);
        amBtn.setOnClickListener(v -> setAmPm("AM"));
        apSeg.addView(amBtn);

        pmBtn = KynthosBlocks.text(activity, "PM", 3.4f, "PM".equals(t12.ap) ? KynthosUi.ON_ACCENT : KynthosUi.MUTED, KynthosUi.Weight.BOLD);
        pmBtn.setPadding(KynthosBlocks.cqw(activity, 3), KynthosBlocks.cqw(activity, 1.5f), KynthosBlocks.cqw(activity, 3), KynthosBlocks.cqw(activity, 1.5f));
        if ("PM".equals(t12.ap)) pmBtn.setBackground(KynthosBlocks.shape(KynthosUi.ACCENT, 0, 3, activity));
        KynthosViews.focusable(pmBtn);
        pmBtn.setOnClickListener(v -> setAmPm("PM"));
        apSeg.addView(pmBtn);

        LinearLayout.LayoutParams app = KynthosUi.wrap();
        app.setMarginStart(KynthosBlocks.cqw(activity, 4));
        row.addView(apSeg, app);

        return row;
    }

    private TextView timeArrowButton(String symbol, Runnable onClick) {
        TextView btn = KynthosBlocks.text(activity, symbol, 3f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(KynthosBlocks.shape(Color.argb(25, 255, 255, 255), 0, 3, activity));
        int w = KynthosBlocks.cqw(activity, 10);
        int h = KynthosBlocks.cqw(activity, 6);
        btn.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        KynthosViews.focusable(btn);
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private void adjustHour(int dir) {
        int h24 = draft.t / 60;
        int m = draft.t % 60;
        boolean isPm = h24 >= 12;
        int h12 = h24 % 12;
        h12 = (h12 + dir + 12) % 12;
        draft.t = ((isPm ? h12 + 12 : h12) % 24) * 60 + m;
        updateTimeDisplay();
    }

    private void adjustMinute(int step) {
        int h24 = draft.t / 60;
        int m = (draft.t % 60 + step + 60) % 60;
        draft.t = h24 * 60 + m;
        updateTimeDisplay();
    }

    private void setAmPm(String ap) {
        int h12 = (draft.t / 60) % 12;
        int m = draft.t % 60;
        draft.t = (("PM".equals(ap) ? h12 + 12 : h12) % 24) * 60 + m;
        updateTimeDisplay();
    }

    private void updateTimeDisplay() {
        Alarm.Time12 t12 = Alarm.splitTime12(draft.t);
        if (hourView != null) hourView.setText(String.valueOf(t12.h));
        if (minuteView != null) minuteView.setText(t12.m);

        boolean isAm = "AM".equals(t12.ap);
        if (amBtn != null) {
            amBtn.setTextColor(isAm ? KynthosUi.ON_ACCENT : KynthosUi.MUTED);
            amBtn.setBackground(isAm ? KynthosBlocks.shape(KynthosUi.ACCENT, 0, 3, activity) : null);
        }
        if (pmBtn != null) {
            pmBtn.setTextColor(!isAm ? KynthosUi.ON_ACCENT : KynthosUi.MUTED);
            pmBtn.setBackground(!isAm ? KynthosBlocks.shape(KynthosUi.ACCENT, 0, 3, activity) : null);
        }
    }

    private View buildLabelField() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, KynthosBlocks.cqw(activity, 2), 0, KynthosBlocks.cqw(activity, 2));

        TextView lbl = KynthosBlocks.text(activity, "Name", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        box.addView(lbl);

        labelInput = new EditText(activity);
        labelInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        labelInput.setText(draft.label != null ? draft.label : "");
        labelInput.setHint("Alarm");
        labelInput.setHintTextColor(Color.argb(100, 255, 255, 255));
        labelInput.setTextColor(Color.WHITE);
        labelInput.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, KynthosBlocks.cqw(activity, 3.8f));
        labelInput.setBackground(KynthosBlocks.shape(Color.argb(20, 255, 255, 255), KynthosBlocks.LINE, 3, activity));
        labelInput.setPadding(KynthosBlocks.cqw(activity, 3), KynthosBlocks.cqw(activity, 2), KynthosBlocks.cqw(activity, 3), KynthosBlocks.cqw(activity, 2));

        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosBlocks.cqw(activity, 1);
        box.addView(labelInput, lp);

        return box;
    }

    private View buildRepeatSelector() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, KynthosBlocks.cqw(activity, 2), 0, KynthosBlocks.cqw(activity, 2));

        repeatSummaryView = KynthosBlocks.text(activity, "Repeat: " + draft.daysSummary(), 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        box.addView(repeatSummaryView);

        // 7 Day circles
        LinearLayout daysRow = KynthosUi.row(activity);
        daysRow.setGravity(Gravity.CENTER_HORIZONTAL);
        daysRow.setPadding(0, KynthosBlocks.cqw(activity, 1.5f), 0, KynthosBlocks.cqw(activity, 1.5f));

        for (int i = 0; i < 7; i++) {
            final int dayIndex = i;
            TextView dayBtn = KynthosBlocks.text(activity, Alarm.DAY_LETTERS[i], 3.4f, Color.WHITE, KynthosUi.Weight.BOLD);
            dayBtn.setGravity(Gravity.CENTER);
            int s = KynthosBlocks.cqw(activity, 9.5f);
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(s, s);
            if (i > 0) dp.setMarginStart(KynthosBlocks.cqw(activity, 1.5f));
            dayBtn.setLayoutParams(dp);

            boolean active = draft.days != null && draft.days[i] != 0;
            updateDayButtonAppearance(dayBtn, active);

            KynthosViews.focusable(dayBtn);
            dayBtn.setOnClickListener(v -> {
                if (draft.days == null) draft.days = new int[7];
                draft.days[dayIndex] = draft.days[dayIndex] != 0 ? 0 : 1;
                updateDayButtonAppearance(dayBtn, draft.days[dayIndex] != 0);
                repeatSummaryView.setText("Repeat: " + draft.daysSummary());
            });

            dayButtons[i] = dayBtn;
            daysRow.addView(dayBtn);
        }
        box.addView(daysRow);

        // Presets: Once, Every day, Weekdays, Weekends
        LinearLayout presets = KynthosUi.row(activity);
        presets.setPadding(0, KynthosBlocks.cqw(activity, 1), 0, 0);

        presets.addView(presetButton("Once", () -> setDaysPreset(new int[]{0, 0, 0, 0, 0, 0, 0})), KynthosUi.wrap());
        presets.addView(presetButton("Every day", () -> setDaysPreset(new int[]{1, 1, 1, 1, 1, 1, 1})), KynthosUi.wrap());
        presets.addView(presetButton("Weekdays", () -> setDaysPreset(new int[]{1, 1, 1, 1, 1, 0, 0})), KynthosUi.wrap());
        presets.addView(presetButton("Weekends", () -> setDaysPreset(new int[]{0, 0, 0, 0, 0, 1, 1})), KynthosUi.wrap());

        box.addView(presets);
        return box;
    }

    private void updateDayButtonAppearance(TextView btn, boolean active) {
        btn.setBackground(KynthosBlocks.shape(active ? KynthosUi.ACCENT : Color.argb(20, 255, 255, 255), 0, 50, activity));
        btn.setTextColor(active ? KynthosUi.ON_ACCENT : KynthosUi.MUTED);
    }

    private TextView presetButton(String label, Runnable onClick) {
        TextView btn = KynthosBlocks.text(activity, label, 2.9f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        btn.setBackground(KynthosBlocks.shape(Color.argb(20, 255, 255, 255), KynthosBlocks.LINE, 3, activity));
        btn.setPadding(KynthosBlocks.cqw(activity, 2.5f), KynthosBlocks.cqw(activity, 1.2f), KynthosBlocks.cqw(activity, 2.5f), KynthosBlocks.cqw(activity, 1.2f));
        LinearLayout.LayoutParams p = KynthosUi.wrap();
        p.setMarginEnd(KynthosBlocks.cqw(activity, 1.5f));
        btn.setLayoutParams(p);
        KynthosViews.focusable(btn);
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private void setDaysPreset(int[] preset) {
        draft.days = Arrays.copyOf(preset, 7);
        for (int i = 0; i < 7; i++) {
            if (dayButtons[i] != null) {
                updateDayButtonAppearance(dayButtons[i], draft.days[i] != 0);
            }
        }
        if (repeatSummaryView != null) {
            repeatSummaryView.setText("Repeat: " + draft.daysSummary());
        }
    }

    private View buildSoundSection() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, KynthosBlocks.cqw(activity, 2), 0, KynthosBlocks.cqw(activity, 2));

        TextView lbl = KynthosBlocks.text(activity, "Sound", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        box.addView(lbl);

        // Sound source tabs: Tones, Spotify, Phone files
        String[] tabs = {"Tones", "Spotify", "Phone files"};
        String[] keys = {AlarmSound.SRC_TONE, AlarmSound.SRC_SPOTIFY, AlarmSound.SRC_FILE};

        LinearLayout tabRow = KynthosUi.row(activity);
        tabRow.setBackground(KynthosBlocks.shape(Color.argb(20, 255, 255, 255), 0, 4, activity));
        int p = KynthosBlocks.cqw(activity, 0.8f);
        tabRow.setPadding(p, p, p, p);

        for (int i = 0; i < tabs.length; i++) {
            final String k = keys[i];
            boolean selected = k.equals(activeSoundTab);
            TextView tabBtn = KynthosBlocks.text(activity, tabs[i], 3.2f, selected ? KynthosUi.ON_ACCENT : KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            tabBtn.setGravity(Gravity.CENTER);
            tabBtn.setPadding(KynthosBlocks.cqw(activity, 3), KynthosBlocks.cqw(activity, 1.5f), KynthosBlocks.cqw(activity, 3), KynthosBlocks.cqw(activity, 1.5f));
            if (selected) tabBtn.setBackground(KynthosBlocks.shape(KynthosUi.ACCENT, 0, 3, activity));
            KynthosViews.focusable(tabBtn);
            tabBtn.setOnClickListener(v -> {
                activeSoundTab = k;
                renderSoundContent();
            });
            tabRow.addView(tabBtn, KynthosUi.grow());
        }

        LinearLayout.LayoutParams tp = KynthosUi.matchWidth();
        tp.topMargin = KynthosBlocks.cqw(activity, 1.5f);
        box.addView(tabRow, tp);

        soundContentContainer = new LinearLayout(activity);
        soundContentContainer.setOrientation(LinearLayout.VERTICAL);
        box.addView(soundContentContainer, KynthosUi.matchWidth());
        renderSoundContent();

        // Preview on TV button
        previewBtn = KynthosBlocks.text(activity, "♪ Preview on the TV", 3.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        previewBtn.setGravity(Gravity.CENTER);
        previewBtn.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, activity));
        previewBtn.setMinHeight(KynthosBlocks.cqw(activity, 9));
        LinearLayout.LayoutParams pp = KynthosUi.matchWidth();
        pp.topMargin = KynthosBlocks.cqw(activity, 2);
        KynthosViews.focusable(previewBtn);
        previewBtn.setOnClickListener(v -> {
            KynthosBlocks.toast(activity, "Preview plays on the TV for 5 seconds: " + draft.snd.displayText());
            TvEvents.send(activity, TvEvent.ALARM_PREVIEW, TvEvent.alarmSetData(draft), null, null);
        });
        box.addView(previewBtn, pp);

        return box;
    }

    private void renderSoundContent() {
        if (soundContentContainer == null) return;
        soundContentContainer.removeAllViews();

        if (AlarmSound.SRC_TONE.equals(activeSoundTab)) {
            // Pill buttons for built-in tones
            LinearLayout tonesWrap = new LinearLayout(activity);
            tonesWrap.setOrientation(LinearLayout.HORIZONTAL);
            tonesWrap.setPadding(0, KynthosBlocks.cqw(activity, 2), 0, 0);

            for (String tone : Alarm.TONES) {
                boolean sel = AlarmSound.SRC_TONE.equals(draft.snd.src) && tone.equals(draft.snd.name);
                TextView btn = toneChip(tone, sel, () -> {
                    draft.snd = new AlarmSound(AlarmSound.SRC_TONE, tone);
                    draft.fb = tone;
                    renderSoundContent();
                });
                tonesWrap.addView(btn);
            }
            soundContentContainer.addView(tonesWrap);
        } else if (AlarmSound.SRC_SPOTIFY.equals(activeSoundTab)) {
            // Spotify ready notice and presets
            TextView note = KynthosBlocks.text(activity, "Spotify is ready on the TV. If it cannot start, the fallback tone rings.", 2.9f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            note.setPadding(0, KynthosBlocks.cqw(activity, 1.5f), 0, KynthosBlocks.cqw(activity, 1));
            soundContentContainer.addView(note);

            String[] spotPresets = {"Morning Mix", "Wake up gently", "Chill sunrise", "Search for a song or playlist..."};
            LinearLayout spotWrap = new LinearLayout(activity);
            spotWrap.setOrientation(LinearLayout.VERTICAL);

            for (String sp : spotPresets) {
                boolean sel = AlarmSound.SRC_SPOTIFY.equals(draft.snd.src) && sp.equals(draft.snd.name);
                TextView item = KynthosBlocks.text(activity, (sp.startsWith("Search") ? "🔍 " : "♪ ") + sp, 3.4f, sel ? KynthosUi.ON_ACCENT : KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
                item.setPadding(KynthosBlocks.cqw(activity, 3), KynthosBlocks.cqw(activity, 1.8f), KynthosBlocks.cqw(activity, 3), KynthosBlocks.cqw(activity, 1.8f));
                item.setBackground(KynthosBlocks.shape(sel ? KynthosUi.ACCENT : Color.argb(15, 255, 255, 255), 0, 3, activity));
                LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
                lp.topMargin = KynthosBlocks.cqw(activity, 1);
                KynthosViews.focusable(item);
                item.setOnClickListener(v -> {
                    draft.snd = new AlarmSound(AlarmSound.SRC_SPOTIFY, sp);
                    renderSoundContent();
                });
                spotWrap.addView(item, lp);
            }
            soundContentContainer.addView(spotWrap);
            renderFallbackSelector();
        } else if (AlarmSound.SRC_FILE.equals(activeSoundTab)) {
            // File picker action
            TextView pickBtn = KynthosBlocks.text(activity, "Choose a file from this phone", 3.4f, KynthosUi.DAY_INK, KynthosUi.Weight.SEMIBOLD);
            pickBtn.setGravity(Gravity.CENTER);
            pickBtn.setBackground(KynthosBlocks.shape(KynthosUi.DAY, 0, 4, activity));
            pickBtn.setMinHeight(KynthosBlocks.cqw(activity, 9));
            LinearLayout.LayoutParams pbp = KynthosUi.matchWidth();
            pbp.topMargin = KynthosBlocks.cqw(activity, 2);
            KynthosViews.focusable(pickBtn);
            pickBtn.setOnClickListener(v -> launchFilePicker());
            soundContentContainer.addView(pickBtn, pbp);

            if (AlarmSound.SRC_FILE.equals(draft.snd.src)) {
                TextView fileInfo = KynthosBlocks.text(activity, "♪ " + draft.snd.name + " (transferred to TV)", 3f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
                fileInfo.setPadding(0, KynthosBlocks.cqw(activity, 1.5f), 0, 0);
                soundContentContainer.addView(fileInfo);
            }
            renderFallbackSelector();
        }
    }

    private void renderFallbackSelector() {
        LinearLayout fbBox = new LinearLayout(activity);
        fbBox.setOrientation(LinearLayout.VERTICAL);
        fbBox.setPadding(0, KynthosBlocks.cqw(activity, 2), 0, 0);

        TextView fbLbl = KynthosBlocks.text(activity, "If it cannot play, ring fallback tone", 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        fbBox.addView(fbLbl);

        LinearLayout tonesWrap = new LinearLayout(activity);
        tonesWrap.setOrientation(LinearLayout.HORIZONTAL);
        tonesWrap.setPadding(0, KynthosBlocks.cqw(activity, 1), 0, 0);

        for (String tone : Alarm.TONES) {
            boolean sel = tone.equals(draft.fb);
            TextView chip = toneChip(tone, sel, () -> {
                draft.fb = tone;
                renderFallbackSelector();
            });
            tonesWrap.addView(chip);
        }
        fbBox.addView(tonesWrap);
        soundContentContainer.addView(fbBox);
    }

    private TextView toneChip(String label, boolean sel, Runnable onClick) {
        TextView chip = KynthosBlocks.text(activity, label, 2.9f, sel ? KynthosUi.ON_ACCENT : KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        chip.setBackground(KynthosBlocks.shape(sel ? KynthosUi.ACCENT : Color.argb(20, 255, 255, 255), KynthosBlocks.LINE, 50, activity));
        chip.setPadding(KynthosBlocks.cqw(activity, 2.6f), KynthosBlocks.cqw(activity, 1.2f), KynthosBlocks.cqw(activity, 2.6f), KynthosBlocks.cqw(activity, 1.2f));
        LinearLayout.LayoutParams p = KynthosUi.wrap();
        p.setMarginEnd(KynthosBlocks.cqw(activity, 1.5f));
        chip.setLayoutParams(p);
        KynthosViews.focusable(chip);
        chip.setOnClickListener(v -> onClick.run());
        return chip;
    }

    private void launchFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        activity.startActivityForResult(intent, REQUEST_CODE_AUDIO_FILE);
    }

    private void onAudioFileSelected(Uri uri) {
        String name = "alarm-audio.mp3";
        long size = 0;
        try (Cursor cursor = activity.getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIdx >= 0) name = cursor.getString(nameIdx);
                int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx);
            }
        } catch (Exception ignored) {}

        if (size > MAX_AUDIO_BYTES) {
            KynthosBlocks.toast(activity, "Audio file is too large (must be under 20 MB)");
            return;
        }

        final String finalName = name;
        final long finalSize = size;
        draft.snd = new AlarmSound(AlarmSound.SRC_FILE, finalName, uri.toString());
        renderSoundContent();

        // Copy file to TV via KynthosApi.sendFile in background
        KynthosTasks.runQuietWith(activity, () -> {
            try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                KynthosApi api = new KynthosApi(KynthosConfig.load(activity));
                return api.sendFile(finalName, in, finalSize, null);
            }
        }, remoteName -> {
            KynthosBlocks.toast(activity, "Copied " + finalName + " to TV");
        }, err -> {
            // Retain file URI locally
        });
    }

    private View buildOptionsSection() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, KynthosBlocks.cqw(activity, 1), 0, KynthosBlocks.cqw(activity, 2));

        // Gentle wake: 0, 15, 30, 60
        box.addView(buildOptionRow("Gentle wake", "Volume and picture rise slowly",
                new String[]{"Off", "15s", "30s", "60s"},
                new int[]{0, 15, 30, 60},
                draft.gentle,
                v -> draft.gentle = v));

        // Snooze duration: 5, 10, 15 min
        box.addView(buildOptionRow("Snooze", "Duration between snoozes",
                new String[]{"5 min", "10 min", "15 min"},
                new int[]{5, 10, 15},
                draft.snooze,
                v -> draft.snooze = v));

        // Snoozes allowed: 0, 1, 3, 5
        box.addView(buildOptionRow("Snoozes allowed", "Maximum times snooze can be pressed",
                new String[]{"None", "1", "3", "5"},
                new int[]{0, 1, 3, 5},
                draft.maxSn,
                v -> draft.maxSn = v));

        // Stops by itself: 1, 5, 10 min
        box.addView(buildOptionRow("Stops by itself", "Auto-silence duration",
                new String[]{"1 min", "5 min", "10 min"},
                new int[]{1, 5, 10},
                draft.silence,
                v -> draft.silence = v));

        return box;
    }

    private interface OnValuePicked {
        void onPicked(int val);
    }

    private View buildOptionRow(String label, String sub, String[] labels, int[] values, int current, OnValuePicked onPick) {
        LinearLayout row = KynthosUi.row(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, KynthosBlocks.cqw(activity, 1.5f), 0, KynthosBlocks.cqw(activity, 1.5f));

        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(KynthosBlocks.text(activity, label, 3.4f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR));
        if (sub != null) {
            left.addView(KynthosBlocks.text(activity, sub, 2.7f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        }
        row.addView(left, KynthosUi.grow());

        LinearLayout seg = KynthosUi.row(activity);
        seg.setBackground(KynthosBlocks.shape(Color.argb(20, 255, 255, 255), 0, 4, activity));
        int p = KynthosBlocks.cqw(activity, 0.6f);
        seg.setPadding(p, p, p, p);

        TextView[] segButtons = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            final int val = values[i];
            boolean sel = val == current;
            TextView btn = KynthosBlocks.text(activity, labels[i], 2.8f, sel ? KynthosUi.ON_ACCENT : KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            btn.setPadding(KynthosBlocks.cqw(activity, 2), KynthosBlocks.cqw(activity, 1), KynthosBlocks.cqw(activity, 2), KynthosBlocks.cqw(activity, 1));
            if (sel) btn.setBackground(KynthosBlocks.shape(KynthosUi.ACCENT, 0, 3, activity));
            KynthosViews.focusable(btn);
            btn.setOnClickListener(v -> {
                onPick.onPicked(val);
                for (int j = 0; j < segButtons.length; j++) {
                    boolean nowSel = j == idx;
                    segButtons[j].setTextColor(nowSel ? KynthosUi.ON_ACCENT : KynthosUi.MUTED);
                    segButtons[j].setBackground(nowSel ? KynthosBlocks.shape(KynthosUi.ACCENT, 0, 3, activity) : null);
                }
            });
            segButtons[i] = btn;
            seg.addView(btn);
        }
        row.addView(seg, KynthosUi.wrap());

        return row;
    }

    private View buildFooter() {
        LinearLayout foot = KynthosUi.row(activity);
        foot.setPadding(0, KynthosBlocks.cqw(activity, 3), 0, 0);

        if (!isNew) {
            // Duplicate Button
            TextView dupBtn = KynthosBlocks.button(activity, "Duplicate", false);
            dupBtn.setOnClickListener(v -> {
                Alarm copy = draft.copy();
                copy.id = System.currentTimeMillis();
                copy.label = (draft.label != null && !draft.label.isEmpty() ? draft.label : "Alarm") + " copy";
                dialog.dismiss();
                if (saveListener != null) saveListener.onSave(copy);
                KynthosBlocks.toast(activity, "Duplicated");
            });
            foot.addView(dupBtn, KynthosUi.grow());

            // Delete Button
            TextView delBtn = KynthosBlocks.text(activity, "Delete", 3.8f, Color.parseColor("#F87171"), KynthosUi.Weight.SEMIBOLD);
            delBtn.setGravity(Gravity.CENTER);
            delBtn.setMinHeight(KynthosBlocks.cqw(activity, 11));
            delBtn.setBackground(KynthosBlocks.shape(Color.argb(30, 248, 113, 113), Color.argb(40, 248, 113, 113), 6, activity));
            KynthosViews.focusable(delBtn);
            delBtn.setOnClickListener(v -> {
                dialog.dismiss();
                if (deleteListener != null) deleteListener.onDelete(original);
            });
            LinearLayout.LayoutParams dp = KynthosUi.grow();
            dp.setMarginStart(KynthosBlocks.cqw(activity, 2));
            foot.addView(delBtn, dp);
        }

        // Save Button
        TextView saveBtn = KynthosBlocks.button(activity, "Save", true);
        saveBtn.setOnClickListener(v -> {
            if (labelInput != null) {
                draft.label = labelInput.getText().toString().trim();
            }
            dialog.dismiss();
            if (saveListener != null) saveListener.onSave(draft);
        });

        LinearLayout.LayoutParams sp = KynthosUi.grow();
        if (!isNew) sp.setMarginStart(KynthosBlocks.cqw(activity, 2));
        foot.addView(saveBtn, sp);

        return foot;
    }
}
