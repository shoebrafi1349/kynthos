package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Bottom-sheet editor for a lights schedule: name (max 28), day selector, start time or
 * At sunset, end time or At sunrise, 24-hour day bar preview, target profile or Lights off,
 * Save and Delete with confirmation.
 */
final class LightsScheduleSheet {
    interface Listener {
        void onSave(LightsModels.Schedule existing, LightsModels.Schedule updated);
        void onDelete(LightsModels.Schedule existing);
    }

    private static final String[] DAY_SHORT = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};

    private LightsScheduleSheet() {}

    static void open(
            Activity a,
            LightsModels.LightsState state,
            LightsModels.Schedule existing,
            Listener listener) {
        LinearLayout sheetBody = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, sheetBody);

        boolean editing = existing != null;
        SetBlocks.sheetTitle(a, sheetBody, editing ? "Edit schedule" : "New schedule");

        EditText nameInput = SetBlocks.typebox(a, "Schedule name (e.g. Evening)");
        nameInput.setFilters(new InputFilter[] {new InputFilter.LengthFilter(LightsPlusLogic.MAX_NAME)});
        if (editing && existing.name != null) {
            nameInput.setText(existing.name);
        }
        sheetBody.addView(nameInput, SubPage.top(a, 2f));

        LightsModels.Schedule draft = new LightsModels.Schedule();
        if (editing) {
            draft.id = existing.id;
            draft.name = existing.name;
            draft.days = existing.days == null ? new ArrayList<Integer>() : new ArrayList<>(existing.days);
            draft.start = existing.start != null ? existing.start : "19:00";
            draft.end = existing.end != null ? existing.end : "23:00";
            draft.profile_id = existing.profile_id;
        } else {
            draft.name = "";
            draft.days = new ArrayList<>(Arrays.asList(0, 1, 2, 3, 4, 5, 6));
            draft.start = "sunset";
            draft.end = "23:00";
            draft.profile_id = state.default_profile_id;
        }

        final String[] lastCustomStart = {"sunset".equalsIgnoreCase(draft.start) ? "19:00" : draft.start};
        final String[] lastCustomEnd = {"sunrise".equalsIgnoreCase(draft.end) ? "07:00" : draft.end};

        LinearLayout content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        sheetBody.addView(content, SubPage.top(a, 2f));

        final Runnable[] redraw = new Runnable[1];
        redraw[0] = () -> {
            content.removeAllViews();

            content.addView(SetBlocks.groupLabel(a, "Days"), KynthosUi.matchWidth());
            LinearLayout quickDays = KynthosUi.row(a);
            quickDays.addView(presetChip(a, "Every day", Arrays.asList(0, 1, 2, 3, 4, 5, 6), draft, redraw[0]), KynthosUi.wrap());
            LinearLayout.LayoutParams wdLp = KynthosUi.wrap();
            wdLp.setMarginStart(KynthosBlocks.cqw(a, 1.8f));
            quickDays.addView(presetChip(a, "Weekdays", Arrays.asList(0, 1, 2, 3, 4), draft, redraw[0]), wdLp);
            LinearLayout.LayoutParams weLp = KynthosUi.wrap();
            weLp.setMarginStart(KynthosBlocks.cqw(a, 1.8f));
            quickDays.addView(presetChip(a, "Weekends", Arrays.asList(5, 6), draft, redraw[0]), weLp);
            content.addView(quickDays, KynthosUi.matchWidth());

            LinearLayout dayRow = KynthosUi.row(a);
            for (int day = 0; day < 7; day++) {
                int dayIndex = day;
                boolean picked = draft.days.contains(dayIndex);
                TextView chip = KynthosBlocks.text(a, DAY_SHORT[day], 3f, picked ? Color.WHITE : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
                chip.setGravity(Gravity.CENTER);
                chip.setMinHeight(KynthosUi.dp(a, 48));
                chip.setBackground(KynthosBlocks.shape(picked ? KynthosUi.ACCENT : KynthosUi.SURFACE_2,
                        picked ? KynthosUi.ACCENT : KynthosUi.BORDER, 3f, a));
                chip.setContentDescription(DAY_SHORT[day]);
                KynthosViews.focusable(chip);
                chip.setOnClickListener(v -> {
                    if (draft.days.contains(dayIndex)) {
                        draft.days.remove(Integer.valueOf(dayIndex));
                    } else {
                        draft.days.add(dayIndex);
                    }
                    redraw[0].run();
                });
                LinearLayout.LayoutParams lp = KynthosUi.grow();
                if (day > 0) lp.setMarginStart(KynthosBlocks.cqw(a, 1f));
                dayRow.addView(chip, lp);
            }
            content.addView(dayRow, SubPage.top(a, 2f));

            content.addView(SetBlocks.groupLabel(a, "Starts"), KynthosUi.matchWidth());
            boolean isSunset = "sunset".equalsIgnoreCase(draft.start);
            content.addView(KynthosBlocks.seg(a, new String[] {"Pick a time", "At sunset"}, isSunset ? 1 : 0, idx -> {
                draft.start = idx == 1 ? "sunset" : lastCustomStart[0];
                redraw[0].run();
            }), KynthosUi.matchWidth());
            if (!isSunset) {
                int startMin = LightsLogic.minutes(draft.start);
                content.addView(timeCard(a, "Start time",
                        LightsLogic.formatTime(draft.start), v -> LightsTimePicker.openTimeSheet(
                                a, "Schedule starts", "When these lights turn on.",
                                startMin < 0 ? 19 * 60 : startMin,
                                new int[] {18 * 60, 19 * 60, 21 * 60, 23 * 60},
                                picked -> {
                                    String hhmm = LightsLogic.toHhmm(picked);
                                    lastCustomStart[0] = hhmm;
                                    draft.start = hhmm;
                                    redraw[0].run();
                                })), SubPage.top(a, 1.5f));
            } else {
                content.addView(solarHint(a, state.daylight, true), SubPage.top(a, 1f));
            }

            content.addView(SetBlocks.groupLabel(a, "Ends"), KynthosUi.matchWidth());
            boolean isSunrise = "sunrise".equalsIgnoreCase(draft.end);
            content.addView(KynthosBlocks.seg(a, new String[] {"Pick a time", "At sunrise"}, isSunrise ? 1 : 0, idx -> {
                draft.end = idx == 1 ? "sunrise" : lastCustomEnd[0];
                redraw[0].run();
            }), KynthosUi.matchWidth());
            if (!isSunrise) {
                int endMin = LightsLogic.minutes(draft.end);
                content.addView(timeCard(a, "End time",
                        LightsLogic.formatTime(draft.end), v -> LightsTimePicker.openTimeSheet(
                                a, "Schedule ends", "When this schedule stops.",
                                endMin < 0 ? 23 * 60 : endMin,
                                new int[] {23 * 60, 0, 6 * 60, 7 * 60},
                                picked -> {
                                    String hhmm = LightsLogic.toHhmm(picked);
                                    lastCustomEnd[0] = hhmm;
                                    draft.end = hhmm;
                                    redraw[0].run();
                                })), SubPage.top(a, 1.5f));
            } else {
                content.addView(solarHint(a, state.daylight, false), SubPage.top(a, 1f));
            }

            float[] seg = LightsPlusLogic.scheduleSegments(draft, state.daylight);
            if (seg.length > 0) {
                Calendar now = Calendar.getInstance();
                int nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
                View dayBar = LightsTimePicker.dayBarView(a, seg, nowMin, "Schedule window");
                LinearLayout.LayoutParams barLp = (LinearLayout.LayoutParams) dayBar.getLayoutParams();
                barLp.topMargin = KynthosBlocks.cqw(a, 2.5f);
                content.addView(dayBar, barLp);
                content.addView(LightsTimePicker.dayTicksView(a), KynthosUi.matchWidth());
            }

            content.addView(SetBlocks.groupLabel(a, "What to show"), KynthosUi.matchWidth());
            LinearLayout profileRows = KynthosBlocks.rows(a);
            addProfileChoice(a, profileRows, "Lights off", "Turn all lights off during this time",
                    draft.profile_id == null, () -> {
                        draft.profile_id = null;
                        redraw[0].run();
                    });
            if (state.profiles != null) {
                for (LightsModels.Profile p : state.profiles) {
                    if (p == null) continue;
                    boolean selected = p.id != null && p.id.equals(draft.profile_id);
                    String sub = LightsPlusLogic.lookSummary(p.look, state.effects);
                    addProfileChoice(a, profileRows, LightsPlusLogic.truncateName(p.name), sub, selected, () -> {
                        draft.profile_id = p.id;
                        redraw[0].run();
                    });
                }
            }
            content.addView(profileRows, KynthosUi.matchWidth());

            TextView saveBtn = KynthosBlocks.button(a, editing ? "Save schedule" : "Create schedule", true);
            saveBtn.setMinHeight(KynthosUi.dp(a, 48));
            saveBtn.setOnClickListener(v -> {
                String cleanName = LightsPlusLogic.truncateName(nameInput.getText().toString());
                if (cleanName.isEmpty()) {
                    KynthosBlocks.toast(a, "Enter a schedule name", NoticeLogic.Kind.ERROR, null, null);
                    return;
                }
                if (draft.days.isEmpty()) {
                    KynthosBlocks.toast(a, "Pick at least one day", NoticeLogic.Kind.ERROR, null, null);
                    return;
                }
                draft.name = cleanName;
                Set<Integer> sorted = new TreeSet<>(draft.days);
                draft.days = new ArrayList<>(sorted);
                d.dismiss();
                listener.onSave(existing, draft);
            });
            content.addView(saveBtn, SubPage.top(a, 4f));

            if (editing) {
                TextView delBtn = KynthosUi.button(a, "Delete schedule", KynthosUi.Kind.DANGER);
                delBtn.setMinHeight(KynthosUi.dp(a, 48));
                delBtn.setOnClickListener(v -> KynthosBlocks.confirm(a,
                        "Delete " + LightsPlusLogic.truncateName(existing.name) + "?",
                        "This schedule will be removed.",
                        "Keep it", "Delete", () -> {
                            d.dismiss();
                            listener.onDelete(existing);
                        }).show());
                content.addView(delBtn, SubPage.top(a, 2.5f));
            }

            KynthosMotion.pressAll(content);
        };

        redraw[0].run();
        d.show();
    }

    private static View presetChip(
            Activity a, String label, List<Integer> target, LightsModels.Schedule draft, Runnable redraw) {
        Set<Integer> cur = new TreeSet<>(draft.days);
        boolean active = cur.equals(new TreeSet<>(target));
        return LightsTimePicker.chip(a, label, active, v -> {
            draft.days = new ArrayList<>(target);
            redraw.run();
        });
    }

    private static View timeCard(Activity a, String caption, String value, View.OnClickListener onClick) {
        LinearLayout b = new LinearLayout(a);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setMinimumHeight(KynthosUi.dp(a, 56));
        b.setGravity(Gravity.CENTER_VERTICAL);
        int p = KynthosBlocks.cqw(a, 3f);
        b.setPadding(p, p / 2, p, p / 2);
        b.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 3f, a));
        b.addView(KynthosBlocks.text(a, caption, 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        b.addView(KynthosBlocks.text(a, value, 4.4f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        KynthosViews.focusable(b);
        b.setOnClickListener(onClick);
        return b;
    }

    private static View solarHint(Activity a, LightsModels.Daylight daylight, boolean sunset) {
        String time = daylight == null ? "" : LightsLogic.formatTime(sunset ? daylight.sunset : daylight.sunrise);
        String msg;
        if (!time.isEmpty() && daylight.city_name != null) {
            msg = (sunset ? "Sunset" : "Sunrise") + " in " + daylight.city_name + " is " + time + ".";
        } else {
            msg = "Pick your city in Daylight on the Schedules tab so sunset and sunrise times work.";
        }
        return SetBlocks.para(a, msg);
    }

    private static void addProfileChoice(
            Activity a, LinearLayout rows, String title, String sub, boolean selected, Runnable onPick) {
        TextView check = KynthosUi.check(a, selected);
        LinearLayout r = KynthosBlocks.row(a, rows, title, sub, check);
        r.setMinimumHeight(KynthosUi.dp(a, 48));
        r.setOnClickListener(v -> onPick.run());
    }
}
