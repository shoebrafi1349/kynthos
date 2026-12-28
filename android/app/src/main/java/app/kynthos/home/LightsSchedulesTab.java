package app.kynthos.home;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;
import java.util.List;

/**
 * "Schedules" tab of Lights Plus: Pause all toggle, Daylight city card (opens {@link LightsCitySheet}),
 * 24-hour timeline bar, and priority-ordered schedule rows with Move up / Move down and
 * {@link LightsScheduleSheet}.
 */
final class LightsSchedulesTab {
    interface Host {
        void onPauseAll(boolean paused);
        void onPickCity(LightsModels.City city);
        void onCreateSchedule(LightsModels.Schedule s);
        void onUpdateSchedule(String id, LightsModels.Schedule s);
        void onDeleteSchedule(String id);
        void onReorderSchedules(List<String> ids);
    }

    private LightsSchedulesTab() {}

    static void render(
            Activity a,
            LinearLayout into,
            KynthosApi api,
            LightsModels.LightsState state,
            Host host) {
        LinearLayout pauseRows = KynthosBlocks.rows(a);
        View pauseToggle = KynthosBlocks.toggle(a, state.schedules_paused, host::onPauseAll);
        pauseToggle.setContentDescription("Pause all schedules");
        LinearLayout pauseRow = KynthosBlocks.row(a, pauseRows,
                "Pause all schedules",
                state.schedules_paused ? "Paused until you turn them back on" : "Later schedules in the list win if times overlap",
                pauseToggle);
        pauseRow.setMinimumHeight(KynthosUi.dp(a, 48));
        pauseRow.setOnClickListener(v -> pauseToggle.performClick());
        into.addView(pauseRows, SubPage.top(a, 1f));

        into.addView(daylightCard(a, api, state.daylight, host), SubPage.top(a, 2.4f));

        Calendar now = Calendar.getInstance();
        int nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        int today0To6 = (now.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        float[] segs = state.schedules_paused
                ? new float[0]
                : LightsPlusLogic.timelineSegmentsForDay(state.schedules, today0To6, state.daylight);

        into.addView(SetBlocks.groupLabel(a, "Today"), KynthosUi.matchWidth());
        LinearLayout barBox = new LinearLayout(a);
        barBox.setOrientation(LinearLayout.VERTICAL);
        barBox.setAlpha(state.schedules_paused ? 0.45f : 1f);
        barBox.addView(LightsTimePicker.dayBarView(a, segs, nowMin, "Today's scheduled hours"));
        barBox.addView(LightsTimePicker.dayTicksView(a), KynthosUi.matchWidth());
        into.addView(barBox, KynthosUi.matchWidth());

        TextView addBtn = KynthosBlocks.button(a, "Add schedule", true);
        addBtn.setMinHeight(KynthosUi.dp(a, 48));
        addBtn.setOnClickListener(v -> LightsScheduleSheet.open(a, state, null, sheetListener(host)));
        into.addView(addBtn, SubPage.top(a, 3f));

        List<LightsModels.Schedule> schedules = state.schedules;
        if (schedules == null || schedules.isEmpty()) {
            into.addView(SetBlocks.para(a, "No schedules yet. Add one to switch lights on or off by time or sunset."),
                    SubPage.top(a, 2f));
            return;
        }

        into.addView(SetBlocks.groupLabel(a, "Priority order"), KynthosUi.matchWidth());
        into.addView(SetBlocks.para(a, "When two schedules match at the same time, the lower one wins."), KynthosUi.matchWidth());

        for (int i = 0; i < schedules.size(); i++) {
            LightsModels.Schedule s = schedules.get(i);
            if (s == null) continue;
            into.addView(scheduleCard(a, state, schedules, i, s, host), SubPage.top(a, 2f));
        }
    }

    private static View daylightCard(
            Activity a,
            KynthosApi api,
            LightsModels.Daylight daylight,
            Host host) {
        LinearLayout card = KynthosUi.row(a);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.2f);
        card.setPadding(p, p, p, p);

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        String cityTitle = daylight != null && !LightsPlusLogic.isBlank(daylight.city_name)
                ? "Daylight: " + daylight.city_name
                : "Daylight city";
        String sub;
        if (daylight != null && !LightsPlusLogic.isBlank(daylight.sunrise) && !LightsPlusLogic.isBlank(daylight.sunset)) {
            sub = "Sunrise " + LightsLogic.formatTime(daylight.sunrise)
                    + " · Sunset " + LightsLogic.formatTime(daylight.sunset);
        } else {
            sub = "Pick your city for automatic sunrise and sunset times";
        }
        words.addView(KynthosBlocks.text(a, cityTitle, 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        words.addView(KynthosBlocks.text(a, sub, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        card.addView(words, KynthosUi.grow());

        TextView change = KynthosBlocks.value(a, SetBlocks.chevron(
                daylight != null && !LightsPlusLogic.isBlank(daylight.city_name) ? "Change" : "Pick"));
        card.addView(change, KynthosUi.wrap());
        KynthosViews.focusable(card);
        card.setOnClickListener(v -> LightsCitySheet.open(a, api, daylight, host::onPickCity));
        return card;
    }

    private static View scheduleCard(
            Activity a,
            LightsModels.LightsState state,
            List<LightsModels.Schedule> all,
            int index,
            LightsModels.Schedule s,
            Host host) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.2f);
        card.setPadding(p, p, p, p);
        card.setAlpha(state.schedules_paused ? 0.55f : 1f);

        String name = LightsPlusLogic.truncateName(s.name);
        LinearLayout top = KynthosUi.row(a);
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(a, name.isEmpty() ? "Schedule" : name, 3.9f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        words.addView(KynthosBlocks.text(a,
                LightsPlusLogic.scheduleSummaryText(s, state.profiles, state.daylight),
                3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        top.addView(words, KynthosUi.grow());
        KynthosViews.focusable(top);
        top.setOnClickListener(v -> LightsScheduleSheet.open(a, state, s, sheetListener(host)));
        card.addView(top, KynthosUi.matchWidth());

        LinearLayout controls = KynthosUi.row(a);
        TextView editBtn = actionChip(a, "Edit", "Edit " + name,
                v -> LightsScheduleSheet.open(a, state, s, sheetListener(host)));
        controls.addView(editBtn, KynthosUi.grow());

        if (index > 0) {
            TextView upBtn = actionChip(a, "Move up", "Move " + name + " earlier", v -> {
                List<String> next = LightsPlusLogic.reorderScheduleIds(all, index, index - 1);
                if (!next.isEmpty()) host.onReorderSchedules(next);
            });
            LinearLayout.LayoutParams upLp = KynthosUi.wrap();
            upLp.setMarginStart(KynthosBlocks.cqw(a, 2f));
            controls.addView(upBtn, upLp);
        }

        if (index + 1 < all.size()) {
            TextView downBtn = actionChip(a, "Move down", "Move " + name + " later", v -> {
                List<String> next = LightsPlusLogic.reorderScheduleIds(all, index, index + 1);
                if (!next.isEmpty()) host.onReorderSchedules(next);
            });
            LinearLayout.LayoutParams dnLp = KynthosUi.wrap();
            dnLp.setMarginStart(KynthosBlocks.cqw(a, 2f));
            controls.addView(downBtn, dnLp);
        }

        card.addView(controls, SubPage.top(a, 2.2f));
        return card;
    }

    private static TextView actionChip(Activity a, String label, String desc, View.OnClickListener onClick) {
        TextView t = KynthosBlocks.text(a, label, 3.1f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(KynthosUi.dp(a, 48));
        t.setPadding(KynthosBlocks.cqw(a, 3f), 0, KynthosBlocks.cqw(a, 3f), 0);
        t.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 3f, a));
        t.setContentDescription(desc);
        KynthosViews.focusable(t);
        t.setOnClickListener(onClick);
        return t;
    }

    private static LightsScheduleSheet.Listener sheetListener(Host host) {
        return new LightsScheduleSheet.Listener() {
            @Override
            public void onSave(LightsModels.Schedule existing, LightsModels.Schedule updated) {
                if (existing == null) host.onCreateSchedule(updated);
                else host.onUpdateSchedule(existing.id, updated);
            }

            @Override
            public void onDelete(LightsModels.Schedule existing) {
                if (existing != null) host.onDeleteSchedule(existing.id);
            }
        };
    }
}
