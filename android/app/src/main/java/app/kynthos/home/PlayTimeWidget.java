package app.kynthos.home;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.RemoteViews;

import app.kynthos.stream.R;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * Play time this week (round-102-widgets.html), in three styles: Reel (the default) fades
 * through the top games, Title card and Skyline show a day when it is tapped.
 */
public class PlayTimeWidget extends RichWidget {
    private static final String DAY = ACTION + "day.";
    private static final String SELECTED = ".day";
    private static final long BITMAP_BUDGET = 5_000_000;
    private static final int[] DAYS = {R.id.w_day_0, R.id.w_day_1, R.id.w_day_2, R.id.w_day_3, R.id.w_day_4,
            R.id.w_day_5, R.id.w_day_6};
    private static final int[] COLS = {R.id.w_col_0, R.id.w_col_1, R.id.w_col_2, R.id.w_col_3, R.id.w_col_4,
            R.id.w_col_5, R.id.w_col_6};

    @Override
    WidgetLogic.Dims defaultDims() {
        return WidgetLogic.Dims.S4X3;
    }

    @Override
    WidgetData.Needs needs(Widgets.Settings s, float w, float h) {
        WidgetData.Needs n = new WidgetData.Needs();
        n.week = true;
        return n;
    }

    @Override
    boolean isLocal(Context c, String action, int id) {
        return action.startsWith(DAY);
    }

    @Override
    boolean onAction(Context c, String action, int id, KynthosApi api) {
        if (!action.startsWith(DAY)) return false;
        int tapped = Integer.parseInt(action.substring(DAY.length()));
        int now = Widgets.prefs(c).getInt(id + SELECTED, -1);
        Widgets.prefs(c).edit().putInt(id + SELECTED, WidgetLogic.toggleDay(now, tapped)).apply();
        return true;
    }

    @Override
    RemoteViews views(Context c, int id, Widgets.Settings s, float w, float h, WidgetData d) {
        WidgetLogic.Dims dims = WidgetLogic.playDims(w, h);
        WidgetLogic.Week week = WidgetLogic.week(d.week, DashboardWidget.today());
        List<PlaytimeModels.GameEntry> top = WidgetLogic.topGames(d.week, week, 3);
        // With one game in the week, every played day was that game.
        if (top.size() == 1 && d.week.per_game.size() == 1) {
            for (WidgetLogic.Day day : week.days) day.topGame = top.get(0).game_key;
        }
        List<KynthosApi.LibraryEntry> recent = Widgets.recentlyPlayed(d.history, d.library);
        KynthosApi.LibraryEntry main = top.isEmpty() ? (recent.isEmpty() ? null : recent.get(0)) : d.game(top.get(0).game_key);
        int selected = Widgets.prefs(c).getInt(id + SELECTED, -1);
        String slot = "play." + id + ".";

        RemoteViews v = layout(c, R.layout.kynthos_widget_play);
        v.removeAllViews(R.id.w_flip);
        v.setViewVisibility(R.id.w_flip, View.GONE);
        v.setViewVisibility(R.id.w_bg, View.VISIBLE);
        v.setViewVisibility(R.id.w_days, "title".equals(s.style) ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.w_cols, "sky".equals(s.style) ? View.VISIBLE : View.GONE);
        String total = WidgetLogic.duration(week.total) + " played in the last seven days";

        if ("title".equals(s.style)) {
            float scale = WidgetLogic.scaleFor(density(c), BITMAP_BUDGET, w * h);
            WidgetArt.Game game = art(d, main, top.isEmpty() ? null : top.get(0));
            String line = s.line && dims != WidgetLogic.Dims.S2X2
                    ? WidgetLogic.dayLine(week, selected, title(d, selected < 0 ? null : week.days[selected].topGame), true) : null;
            v.setImageViewBitmap(R.id.w_bg, WidgetArt.titleCard(w, h, scale, s.round, dims, game, week, selected, line, accent()));
            int side = KynthosViews.dp(c, dims == WidgetLogic.Dims.S2X2 ? 14 : 18);
            v.setViewPadding(R.id.w_days, side, 0, side, 0);
            days(c, v, id, DAYS, week);
        } else if ("sky".equals(s.style)) {
            float scale = WidgetLogic.scaleFor(density(c), BITMAP_BUDGET, w * h);
            List<Bitmap> towers = towers(d, week, main);
            String line = null;
            if (s.line && dims != WidgetLogic.Dims.S2X2) {
                line = WidgetLogic.dayLine(week, selected, title(d, selected < 0 ? null : week.days[selected].topGame), false);
            }
            v.setImageViewBitmap(R.id.w_bg, WidgetArt.skyline(w, h, scale, s.round, dims, towers, week, selected, line, accent()));
            days(c, v, id, COLS, week);
        } else if (top.size() < 2) {
            float scale = WidgetLogic.scaleFor(density(c), BITMAP_BUDGET, w * h);
            WidgetArt.Game game = art(d, main, top.isEmpty() ? null : top.get(0));
            long minutes = top.isEmpty() ? 0 : top.get(0).minutes;
            v.setImageViewBitmap(R.id.w_bg, WidgetArt.reel(w, h, scale, s.round, dims, game, minutes, week.total, 0,
                    top.size(), accent()));
        } else {
            float scale = WidgetLogic.scaleFor(density(c), BITMAP_BUDGET, w * h * top.size());
            v.setViewVisibility(R.id.w_bg, View.GONE);
            v.setViewVisibility(R.id.w_flip, View.VISIBLE);
            for (int i = 0; i < top.size(); i++) {
                PlaytimeModels.GameEntry e = top.get(i);
                RemoteViews frame = new RemoteViews(c.getPackageName(), R.layout.kynthos_widget_frame);
                frame.setImageViewBitmap(R.id.w_frame, WidgetArt.reel(w, h, scale, s.round, dims,
                        art(d, d.game(e.game_key), e), e.minutes, week.total, i, top.size(), accent()));
                frame.setContentDescription(R.id.w_frame, e.name + ", " + WidgetLogic.duration(e.minutes) + " in seven days");
                v.addView(R.id.w_flip, frame);
            }
        }
        v.setContentDescription(R.id.w_root, "Play time this week. " + total);

        if ("playtime".equals(s.playTap)) {
            v.setOnClickPendingIntent(R.id.w_root, open(c, slot + "root", new Intent(c, PlaytimeActivity.class)));
        } else if ("game".equals(s.playTap) && main != null) {
            v.setOnClickPendingIntent(R.id.w_root, Widgets.play(c, slot + "root", main, WidgetActivity.MODE_OPEN, "landscape"));
        }
        return v;
    }

    private void days(Context c, RemoteViews v, int id, int[] views, WidgetLogic.Week week) {
        for (int i = 0; i < views.length; i++) {
            v.setContentDescription(views[i], week.days[i].name + ", " + WidgetLogic.duration(week.days[i].minutes));
            v.setOnClickPendingIntent(views[i], Widgets.action(c, getClass(), DAY + i, id));
        }
    }

    private static String title(WidgetData d, String gameKey) {
        KynthosApi.LibraryEntry g = d.game(gameKey);
        return g == null ? null : KynthosLaunch.cleanName(g);
    }

    /** A game's hero (its cover without one) and logo; the name stands in for a missing logo. */
    private static WidgetArt.Game art(WidgetData d, KynthosApi.LibraryEntry game, PlaytimeModels.GameEntry played) {
        WidgetArt.Game out = new WidgetArt.Game();
        String key = game != null ? game.game_key : played == null ? null : played.game_key;
        out.name = game != null ? KynthosLaunch.cleanName(game) : KynthosText.cleanTitle(played == null ? "" : played.name);
        out.art = d.hero(game);
        if (out.art == null) out.art = d.cover(game);
        out.logo = d.logo(key);
        return out;
    }

    /**
     * Each day's picture: the game played that day where the PC's history still shows it (only
     * each game's latest day), else the week's main game.
     */
    private static List<Bitmap> towers(WidgetData d, WidgetLogic.Week week, KynthosApi.LibraryEntry main) {
        java.util.Map<String, Bitmap> loaded = new java.util.HashMap<>();
        List<Bitmap> out = new ArrayList<>();
        java.text.SimpleDateFormat ymd = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
        java.text.SimpleDateFormat utc = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US);
        utc.setTimeZone(TimeZone.getTimeZone("UTC"));
        for (WidgetLogic.Day day : week.days) {
            KynthosApi.LibraryEntry game = d.game(day.topGame);
            long best = 0;
            if (game == null && d.history != null && d.history.games != null) {
                for (KynthosApi.PlayedGame p : d.history.games) {
                    try {
                        if (p.last_played == null || p.total_seconds <= best
                                || !day.date.equals(ymd.format(utc.parse(p.last_played)))) continue;
                    } catch (java.text.ParseException e) {
                        continue;
                    }
                    for (KynthosApi.LibraryEntry g : d.library) {
                        if (p.app_uuid != null && p.app_uuid.equals(g.apollo_uuid)) {
                            game = g;
                            best = p.total_seconds;
                        }
                    }
                }
            }
            if (game == null) game = main;
            String key = game == null ? "" : game.game_key;
            if (!loaded.containsKey(key)) {
                Bitmap art = d.hero(game);
                loaded.put(key, art != null ? art : d.cover(game));
            }
            out.add(loaded.get(key));
        }
        return out;
    }
}
