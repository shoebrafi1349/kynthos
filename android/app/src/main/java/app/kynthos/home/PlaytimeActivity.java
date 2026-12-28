package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Phone Playtime screen: current/last month summary (total, streamed, at desk, top game),
 * interactive "This week" daily bar chart, and "Games this month" list with cover art
 * and weekly hours. Phone-only; never runs on TV.
 */
public class PlaytimeActivity extends Activity {
    private static final int HOME_SLOT = 2;

    static void open(Context c) {
        if (c == null || KynthosTv.isTv(c) || OnlyTv.isOn(c)) return;
        c.startActivity(new Intent(c, PlaytimeActivity.class));
    }

    private KynthosApi api;
    private String pcId;
    private FrameLayout monthSegHost;
    private LinearLayout body;

    private int monthIndex = 0; // 0 = this month, 1 = last month
    private int selectedDayIndex = -1;
    private int requestToken = 0;

    private PlaytimeClient.Result<PlaytimeModels.Summary> monthResult;
    private PlaytimeClient.Result<PlaytimeModels.Summary> weekResult;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (KynthosTv.isTv(this) || OnlyTv.isOn(this)) {
            finish();
            return;
        }
        PhoneTheme.ensure(this);

        LinearLayout root = KynthosScreens.page(this);
        View header = buildHeader();
        root.addView(header, KynthosUi.matchWidth());
        KynthosBlocks.scene(root, header, KynthosScene.Time.NIGHT);

        body = SubPage.body(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        NavBar nav = KynthosScreens.navBar(this, HOME_SLOT);
        nav.setTvVisible(TvPaired.isPaired(this));
        nav.setSelected(HOME_SLOT);
        root.addView(nav, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (KynthosTv.isTv(this) || OnlyTv.isOn(this)) {
            finish();
            return;
        }
        KynthosConfig config = KynthosConfig.load(this);
        pcId = KynthosPcs.inUseId(this);
        api = config == null ? null : new KynthosApi(config);
        loadData();
    }

    private View buildHeader() {
        LinearLayout h = KynthosUi.row(this);
        h.setPadding(KynthosBlocks.cqw(this, 5), KynthosBlocks.sceneTop(this),
                KynthosBlocks.cqw(this, 5), KynthosBlocks.cqw(this, 3));

        View back = KynthosBlocks.iconButton(
                this, KynthosBlocks.icon(this, KynthosBlocks.Icon.BACK, 4.6f, KynthosUi.TEXT),
                "Back", v -> finish());
        if (PhoneTheme.look()) back.setBackground(null);
        h.addView(back, new LinearLayout.LayoutParams(
                KynthosBlocks.cqw(this, 9.6f), KynthosBlocks.cqw(this, 9.6f)));

        TextView title = KynthosBlocks.text(this, "Playtime", 5.6f, KynthosUi.TEXT, PhoneTheme.look() ? KynthosUi.Weight.BOLD : KynthosUi.Weight.SEMIBOLD);
        title.setSingleLine(true);
        title.setLetterSpacing(-0.01f);
        LinearLayout.LayoutParams tp = KynthosUi.grow();
        tp.setMarginStart(KynthosBlocks.cqw(this, 3));
        h.addView(title, tp);

        monthSegHost = new FrameLayout(this);
        refreshMonthToggle();
        h.addView(monthSegHost, KynthosUi.wrap());
        return h;
    }

    private void refreshMonthToggle() {
        if (monthSegHost == null) return;
        monthSegHost.removeAllViews();
        TimeZone tz = TimeZone.getDefault();
        long now = System.currentTimeMillis();
        String cur = PlaytimeFormat.monthShortName(0, tz, now);
        String prev = PlaytimeFormat.monthShortName(-1, tz, now);
        monthSegHost.addView(KynthosBlocks.seg(this, new String[]{cur, prev}, monthIndex, idx -> {
            if (idx == monthIndex) return;
            monthIndex = idx;
            refreshMonthToggle();
            loadData();
        }));
    }

    private String selectedRange() {
        return monthIndex == 0 ? PlaytimeClient.RANGE_MONTH : PlaytimeClient.RANGE_LAST_MONTH;
    }

    private void loadData() {
        if (api == null) {
            monthResult = null;
            weekResult = null;
            render();
            return;
        }
        final String range = selectedRange();
        final String currentPc = pcId;
        final KynthosApi currentApi = api;
        final int token = ++requestToken;

        PlaytimeModels.Summary cachedMonth = PlaytimeClient.peekSummary(currentPc, range);
        PlaytimeModels.Summary cachedWeek = PlaytimeClient.peekSummary(currentPc, PlaytimeClient.RANGE_WEEK);
        monthResult = cachedMonth != null ? PlaytimeClient.Result.ok(cachedMonth) : null;
        if (cachedWeek != null) {
            weekResult = PlaytimeClient.Result.ok(cachedWeek);
        }
        render();

        KynthosTasks.runQuiet(this, () -> {
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<PlaytimeClient.Result<PlaytimeModels.Summary>> mf =
                        pool.submit(() -> PlaytimeClient.getSummary(currentApi, currentPc, range));
                Future<PlaytimeClient.Result<PlaytimeModels.Summary>> wf =
                        pool.submit(() -> PlaytimeClient.getSummary(currentApi, currentPc, PlaytimeClient.RANGE_WEEK));
                return new Object[]{mf.get(), wf.get()};
            } finally {
                pool.shutdownNow();
            }
        }, res -> {
            if (isFinishing() || isDestroyed() || token != requestToken) return;
            @SuppressWarnings("unchecked")
            PlaytimeClient.Result<PlaytimeModels.Summary> m =
                    (PlaytimeClient.Result<PlaytimeModels.Summary>) res[0];
            @SuppressWarnings("unchecked")
            PlaytimeClient.Result<PlaytimeModels.Summary> w =
                    (PlaytimeClient.Result<PlaytimeModels.Summary>) res[1];
            monthResult = m;
            weekResult = w;
            render();
        }, () -> {
            if (isFinishing() || isDestroyed() || token != requestToken) return;
            monthResult = PlaytimeClient.Result.error("Could not load playtime.");
            render();
        });
    }

    private void render() {
        if (body == null) return;
        body.removeAllViews();

        if (api == null) {
            body.addView(SetBlocks.para(this, "Pair Kynthos with your PC first."), SubPage.top(this, 2));
            return;
        }
        if (monthResult == null) {
            body.addView(SetBlocks.para(this, "Asking the PC..."), SubPage.top(this, 2));
            return;
        }
        if (!monthResult.isOk()) {
            String msg = monthResult.message != null ? monthResult.message : "Could not load playtime.";
            body.addView(SetBlocks.para(this, msg), SubPage.top(this, 2));
            if (monthResult.status == PlaytimeClient.Status.ERROR) {
                TextView retry = KynthosBlocks.button(this, "Try again", false);
                retry.setOnClickListener(v -> loadData());
                body.addView(retry, SubPage.top(this, 3));
                KynthosMotion.pressAll(body);
            }
            return;
        }

        PlaytimeModels.Summary summary = monthResult.value;
        List<PlaytimeModels.GameEntry> games = PlaytimeFormat.playedGames(summary);
        body.addView(buildSummaryCard(summary, games), SubPage.top(this, 0.5f));

        if (weekResult != null && weekResult.isOk()
                && weekResult.value.per_day != null && !weekResult.value.per_day.isEmpty()) {
            body.addView(buildWeekCard(weekResult.value), SubPage.top(this, 3));
        }

        renderGamesSection(games);
        KynthosMotion.pressAll(body);
    }

    private View buildSummaryCard(PlaytimeModels.Summary summary, List<PlaytimeModels.GameEntry> games) {
        int border = Color.argb(72, Color.red(KynthosUi.ACCENT), Color.green(KynthosUi.ACCENT), Color.blue(KynthosUi.ACCENT));
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, border, 4.4f, this));
        int pad = KynthosBlocks.cqw(this, 3.8f);
        card.setPadding(pad, pad, pad, pad);

        TimeZone tz = TimeZone.getDefault();
        long now = System.currentTimeMillis();
        String monthLabel = PlaytimeFormat.monthTitle(monthIndex == 0 ? 0 : -1, tz, now).toUpperCase(Locale.US);

        LinearLayout top = KynthosUi.row(this);
        top.setGravity(Gravity.TOP);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView eyebrow = KynthosBlocks.text(this, monthLabel, 2.9f, KynthosUi.SHINE, KynthosUi.Weight.BOLD);
        eyebrow.setLetterSpacing(0.05f);
        left.addView(eyebrow);

        TextView bigHours = KynthosBlocks.text(this, PlaytimeFormat.formatHours(summary.total_minutes),
                6.8f, KynthosUi.TEXT, KynthosUi.Weight.MONO);
        LinearLayout.LayoutParams bhLp = KynthosUi.wrap();
        bhLp.topMargin = KynthosUi.dp(this, 2);
        left.addView(bigHours, bhLp);

        TextView sub = KynthosBlocks.text(this, PlaytimeFormat.breakdownLine(summary),
                3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        LinearLayout.LayoutParams subLp = KynthosUi.matchWidth();
        subLp.topMargin = KynthosUi.dp(this, 3);
        left.addView(sub, subLp);
        top.addView(left, KynthosUi.grow());

        PlaytimeModels.GameEntry topGame = games.isEmpty() ? null : games.get(0);
        if (topGame != null && topGame.game_key != null && !topGame.game_key.isEmpty()) {
            int cw = KynthosUi.dp(this, 46);
            int ch = KynthosUi.dp(this, 66);
            ImageView cover = new ImageView(this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackgroundColor(KynthosUi.SURFACE_2);
            PlayTiles.roundPx(cover, KynthosUi.dp(this, 9));
            KynthosImages.load(this, api, KynthosApi.artPath(topGame.game_key, "portrait", cw * 2), cover, cw * 2);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(cw, ch);
            cp.setMarginStart(KynthosUi.dp(this, 10));
            top.addView(cover, cp);
        }
        card.addView(top, KynthosUi.matchWidth());

        View divider = new View(this);
        divider.setBackgroundColor(KynthosBlocks.LINE);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        dlp.topMargin = KynthosBlocks.cqw(this, 2.6f);
        dlp.bottomMargin = KynthosBlocks.cqw(this, 2.4f);
        card.addView(divider, dlp);

        TextView topLine = KynthosBlocks.text(this, "", 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        if (topGame == null) {
            topLine.setText("No games played yet");
        } else {
            String name = PlaytimeFormat.displayGameName(topGame.name);
            String full = "Top game: " + name + " (" + PlaytimeFormat.formatHours(topGame.minutes) + ")";
            SpannableString sp = new SpannableString(full);
            int start = "Top game: ".length();
            int end = start + name.length();
            sp.setSpan(new ForegroundColorSpan(KynthosUi.TEXT), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sp.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            topLine.setText(sp);
        }
        card.addView(topLine, KynthosUi.matchWidth());
        return card;
    }

    private View buildWeekCard(PlaytimeModels.Summary week) {
        TimeZone tz = TimeZone.getDefault();
        List<PlaytimeModels.DayEntry> days = week.per_day;
        if (selectedDayIndex < 0 || selectedDayIndex >= days.size()) {
            selectedDayIndex = days.size() - 1;
        }

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4.6f, this));
        int pad = KynthosBlocks.cqw(this, 3.6f);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout hdr = KynthosUi.row(this);
        TextView title = KynthosBlocks.text(this,
                "This week (" + PlaytimeFormat.formatHours(week.total_minutes) + ")",
                3.8f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        hdr.addView(title, KynthosUi.grow());
        TextView dayBadge = KynthosBlocks.text(this, "", 3.2f, KynthosUi.SHINE, KynthosUi.Weight.SEMIBOLD);
        hdr.addView(dayBadge, KynthosUi.wrap());
        card.addView(hdr, KynthosUi.matchWidth());

        long maxMin = 1L;
        for (PlaytimeModels.DayEntry d : days) {
            if (d != null && d.minutes > maxMin) maxMin = d.minutes;
        }

        LinearLayout barsRow = new LinearLayout(this);
        barsRow.setOrientation(LinearLayout.HORIZONTAL);
        barsRow.setGravity(Gravity.BOTTOM);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, KynthosUi.dp(this, 88));
        brLp.topMargin = KynthosUi.dp(this, 8);

        int maxBarPx = KynthosUi.dp(this, 56);
        int minBarPx = KynthosUi.dp(this, 4);
        LinearLayout[] cols = new LinearLayout[days.size()];
        TextView[] colLabels = new TextView[days.size()];
        View[] colBars = new View[days.size()];
        TextView detailLine = KynthosBlocks.text(this, "", 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);

        Runnable applySelection = () -> {
            PlaytimeModels.DayEntry sel = days.get(selectedDayIndex);
            String wd = PlaytimeFormat.weekdayLabel(sel.date, tz);
            dayBadge.setText((wd.isEmpty() ? "" : wd + ": ") + PlaytimeFormat.formatHours(sel.minutes));
            detailLine.setText(PlaytimeFormat.dayDetailLine(sel, tz));
            for (int i = 0; i < days.size(); i++) {
                boolean on = i == selectedDayIndex;
                cols[i].setBackground(on ? KynthosBlocks.shape(KynthosUi.ACCENT_DIM, 0, 2f, this) : null);
                colLabels[i].setTextColor(on ? KynthosUi.SHINE : KynthosUi.MUTED);
                colBars[i].setAlpha(days.get(i).minutes <= 0 ? 0.35f : (on ? 1f : 0.78f));
            }
        };

        for (int i = 0; i < days.size(); i++) {
            final int idx = i;
            PlaytimeModels.DayEntry d = days.get(i);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            int cp = KynthosBlocks.cqw(this, 1f);
            col.setPadding(cp, cp, cp, cp);

            View bar = new View(this);
            int hPx;
            if (d.minutes <= 0) {
                hPx = minBarPx;
            } else {
                float pct = Math.max(0.14f, (float) d.minutes / (float) maxMin);
                hPx = Math.max(minBarPx, Math.round(maxBarPx * pct));
            }
            GradientDrawable barBg = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    d.minutes <= 0
                            ? new int[]{Color.argb(90, 255, 255, 255), Color.argb(60, 255, 255, 255)}
                            : new int[]{KynthosUi.SHINE, KynthosUi.ACCENT});
            barBg.setCornerRadius(KynthosUi.dp(this, 4));
            bar.setBackground(barBg);
            col.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, hPx));

            TextView lbl = KynthosBlocks.text(this, PlaytimeFormat.weekdayInitial(d.date, tz),
                    2.8f, KynthosUi.MUTED, KynthosUi.Weight.SEMIBOLD);
            lbl.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lpLbl = KynthosUi.wrap();
            lpLbl.topMargin = KynthosUi.dp(this, 4);
            col.addView(lbl, lpLbl);

            String wd = PlaytimeFormat.weekdayLabel(d.date, tz);
            String descDay = wd.isEmpty() ? (d.date == null ? "Day" : d.date) : wd;
            col.setContentDescription(descDay + ", " + PlaytimeFormat.formatHours(d.minutes));
            KynthosViews.focusable(col);
            col.setOnClickListener(v -> {
                selectedDayIndex = idx;
                applySelection.run();
            });

            cols[i] = col;
            colLabels[i] = lbl;
            colBars[i] = bar;
            LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) colLp.setMarginStart(KynthosUi.dp(this, 4));
            barsRow.addView(col, colLp);
        }

        card.addView(barsRow, brLp);
        LinearLayout.LayoutParams dlp = KynthosUi.matchWidth();
        dlp.topMargin = KynthosUi.dp(this, 8);
        card.addView(detailLine, dlp);
        applySelection.run();
        return card;
    }

    private void renderGamesSection(List<PlaytimeModels.GameEntry> games) {
        TimeZone tz = TimeZone.getDefault();
        long now = System.currentTimeMillis();
        String sectionTitle = monthIndex == 0
                ? "Games this month (" + games.size() + ")"
                : "Games in " + PlaytimeFormat.monthShortName(-1, tz, now) + " (" + games.size() + ")";

        TextView head = KynthosBlocks.text(this, sectionTitle, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.SEMIBOLD);
        head.setPadding(0, KynthosBlocks.cqw(this, 4.2f), 0, KynthosBlocks.cqw(this, 1.8f));
        body.addView(head, KynthosUi.matchWidth());

        if (games.isEmpty()) {
            body.addView(SetBlocks.para(this, "No games played in this period."), KynthosUi.matchWidth());
            return;
        }

        Map<String, Long> weekByGame = (weekResult != null && weekResult.isOk())
                ? PlaytimeFormat.minutesByGame(weekResult.value)
                : Collections.emptyMap();
        boolean hasWeek = weekResult != null && weekResult.isOk();

        LinearLayout rows = KynthosBlocks.rows(this);
        int cw = KynthosUi.dp(this, 34);
        int ch = KynthosUi.dp(this, 48);

        for (PlaytimeModels.GameEntry g : games) {
            LinearLayout row = KynthosUi.row(this);
            row.setPadding(0, KynthosBlocks.cqw(this, 3.0f), 0, KynthosBlocks.cqw(this, 3.0f));

            ImageView cover = new ImageView(this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackgroundColor(KynthosUi.SURFACE_2);
            PlayTiles.roundPx(cover, KynthosUi.dp(this, 7));
            if (g.game_key != null && !g.game_key.isEmpty()) {
                KynthosImages.load(this, api, KynthosApi.artPath(g.game_key, "portrait", cw * 2), cover, cw * 2);
            }
            row.addView(cover, new LinearLayout.LayoutParams(cw, ch));

            LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            TextView name = KynthosBlocks.text(this, PlaytimeFormat.displayGameName(g.name),
                    3.8f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(name, KynthosUi.matchWidth());

            if (hasWeek) {
                Long wMinObj = g.game_key == null ? null : weekByGame.get(g.game_key);
                long wMin = wMinObj == null ? 0L : wMinObj;
                TextView sub = KynthosBlocks.text(this, PlaytimeFormat.weekSubtitle(wMin),
                        3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
                sub.setSingleLine(true);
                LinearLayout.LayoutParams slp = KynthosUi.matchWidth();
                slp.topMargin = KynthosUi.dp(this, 2);
                words.addView(sub, slp);
            }
            LinearLayout.LayoutParams wp = KynthosUi.grow();
            wp.setMarginStart(KynthosUi.dp(this, 10));
            row.addView(words, wp);

            boolean clickable = PlaytimeFormat.isLibraryGameKey(g.game_key);
            LinearLayout right = KynthosUi.row(this);
            right.addView(KynthosBlocks.text(this, PlaytimeFormat.formatHours(g.minutes),
                    3.4f, KynthosUi.TEXT, KynthosUi.Weight.MONO));
            if (clickable) {
                TextView chev = KynthosBlocks.text(this, " \u203A", 3.8f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
                right.addView(chev);
            }
            LinearLayout.LayoutParams rp = KynthosUi.wrap();
            rp.setMarginStart(KynthosUi.dp(this, 8));
            row.addView(right, rp);

            if (clickable) {
                KynthosViews.focusable(row);
                row.setOnClickListener(v -> PhoneGameActivity.open(this, g.game_key));
            }

            rows.addView(row, KynthosUi.matchWidth());
            View line = new View(this);
            line.setBackgroundColor(KynthosBlocks.LINE);
            rows.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }

        body.addView(rows, KynthosUi.matchWidth());
    }
}
