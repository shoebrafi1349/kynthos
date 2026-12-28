package app.kynthos.home;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.RemoteViews;

import app.kynthos.stream.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Shelf widget (4x2): three posters side by side, each one tap to play in
 * its saved shape. Most played, recently played, or three picked games.
 */
public class ShelfWidget extends WidgetProvider {
    private static final int[] SLOTS = {R.id.w_shelf_0, R.id.w_shelf_1, R.id.w_shelf_2};

    @Override
    RemoteViews build(Context c, AppWidgetManager m, int id, KynthosApi api) throws Exception {
        Widgets.Settings s = Widgets.Settings.load(c, id);
        java.util.concurrent.Future<KynthosApi.Status> statusF = Widgets.async(() -> WidgetCache.status(c, api));
        java.util.concurrent.Future<List<KynthosApi.LibraryEntry>> libraryF = Widgets.async(() -> WidgetCache.library(c, api));
        java.util.concurrent.Future<KynthosApi.History> historyF = Widgets.async(() -> WidgetCache.history(c, api, 50));
        Widgets.rememberHost(c, statusF.get().host_uuid);
        List<KynthosApi.LibraryEntry> library = libraryF.get();
        KynthosApi.History history = Widgets.orElse(historyF, null);
        List<KynthosApi.LibraryEntry> games;
        String title;
        switch (s.shelf) {
            case "recent":
                games = Widgets.recentlyPlayed(history, library);
                title = "Shelf · recently played";
                break;
            case "pick":
                games = new ArrayList<>();
                for (String key : s.picks) {
                    for (KynthosApi.LibraryEntry g : library) {
                        if (key.equals(g.game_key)) games.add(g);
                    }
                }
                title = "Shelf";
                break;
            default:
                games = Widgets.mostPlayed(history, library);
                title = "Shelf · most played";
                break;
        }
        if (games.isEmpty()) {
            return message(c, id, "No games in the library yet");
        }

        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.kynthos_widget_shelf);
        v.setTextViewText(R.id.w_shelf_title, title);
        int width = Math.min(Widgets.widthPx(c, m, id) / 3, Widgets.SMALL_COVER_PX);
        List<java.util.concurrent.Future<Bitmap>> covers = new ArrayList<>();
        for (int i = 0; i < SLOTS.length && i < games.size(); i++) {
            String url = KynthosApi.artPath(games.get(i).game_key, "portrait", width);
            covers.add(Widgets.async(() -> Widgets.poster(c, api, url, width, s.round, s.tint)));
        }
        for (int i = 0; i < SLOTS.length; i++) {
            if (i >= games.size()) {
                v.setViewVisibility(SLOTS[i], View.INVISIBLE);
                continue;
            }
            KynthosApi.LibraryEntry game = games.get(i);
            Bitmap bmp = Widgets.orElse(covers.get(i), null);
            if (bmp != null) {
                v.setImageViewBitmap(SLOTS[i], bmp);
            }
            v.setOnClickPendingIntent(SLOTS[i], Widgets.play(c, "shelf." + id + "." + i, game, WidgetActivity.MODE_PLAY, game.orientation));
        }
        return v;
    }
}
