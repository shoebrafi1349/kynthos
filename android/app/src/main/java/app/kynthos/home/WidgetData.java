package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;

/**
 * What one redraw of a round 102 widget shows. Every answer is kept after a good fetch, so a
 * widget on a sleeping PC draws the last known data.
 */
final class WidgetData {
    /** What a widget wants beyond the games and their history. */
    static final class Needs {
        boolean session;
        boolean lights;
        boolean temps;
        boolean week;
    }

    private final Context c;
    private final KynthosApi api;
    /** May this redraw ask the PC? */
    private final boolean fetch;
    /** Is the PC shown as awake? */
    final boolean online;
    String pcName = "Your PC";
    String pcId;
    List<KynthosApi.LibraryEntry> library = new ArrayList<>();
    KynthosApi.History history;
    KynthosApi.CurrentSession session;
    LightsModels.LightsState lights;
    KynthosApi.Sensors sensors;
    PlaytimeModels.Summary week;

    private WidgetData(Context c, KynthosApi api, boolean fetch, boolean online) {
        this.c = c;
        this.api = api;
        this.fetch = fetch;
        this.online = online;
    }

    static WidgetData load(Context c, KynthosApi api, boolean fetch, boolean online, Needs needs) {
        WidgetData d = new WidgetData(c, api, fetch, online);
        d.pcId = KynthosPcs.inUseId(c);
        if (fetch) d.refresh(needs);

        KynthosApi.Status status = WidgetCache.saved(c, "status", KynthosApi.Status.class);
        KynthosConfig config = KynthosConfig.load(c);
        if (status != null && status.host_name != null) d.pcName = status.host_name;
        else if (config != null && config.name != null && !config.name.isEmpty()) d.pcName = config.name;
        List<KynthosApi.LibraryEntry> games = WidgetCache.savedLibrary(c);
        if (games != null) d.library = games;
        d.history = WidgetCache.saved(c, "history-50", KynthosApi.History.class);
        if (online && needs.session) d.session = WidgetCache.saved(c, "session", KynthosApi.CurrentSession.class);
        if (needs.lights) d.lights = WidgetCache.saved(c, "lights", LightsModels.LightsState.class);
        if (online && needs.temps) d.sensors = WidgetCache.saved(c, "sensors", KynthosApi.Sensors.class);
        if (needs.week) d.week = WidgetCache.saved(c, "playtime-week", PlaytimeModels.Summary.class);
        return d;
    }

    private void refresh(Needs needs) {
        List<Future<?>> calls = new ArrayList<>();
        calls.add(Widgets.async(() -> {
            Widgets.rememberHost(c, WidgetCache.status(c, api).host_uuid);
            return null;
        }));
        calls.add(Widgets.async(() -> WidgetCache.library(c, api)));
        calls.add(Widgets.async(() -> WidgetCache.history(c, api, 50)));
        // "null" is kept too: it says nothing is running any more.
        if (needs.session) calls.add(keep("session", api::session));
        if (needs.lights) calls.add(keep("lights", () -> LightsClient.getState(api, pcId).state));
        if (needs.temps) calls.add(keep("sensors", api::sensors));
        if (needs.week) {
            calls.add(Widgets.async(() -> {
                PlaytimeClient.Result<PlaytimeModels.Summary> r =
                        PlaytimeClient.getSummary(api, pcId, PlaytimeClient.RANGE_WEEK);
                if (r.isOk()) WidgetCache.keep(c, "playtime-week", r.value);
                return null;
            }));
        }
        for (Future<?> call : calls) Widgets.orElse(call, null);
    }

    private <T> Future<?> keep(String name, Callable<T> call) {
        return Widgets.async(() -> {
            WidgetCache.keep(c, name, call.call());
            return null;
        });
    }

    KynthosApi.LibraryEntry game(String key) {
        for (KynthosApi.LibraryEntry g : library) {
            if (key != null && key.equals(g.game_key)) return g;
        }
        return null;
    }

    /** A picture about `wantPx` wide: a "file:" photo, the PC's art, or its saved copy; null when none. */
    Bitmap image(String url, int wantPx) {
        try {
            if (url.startsWith("file:")) return photo(url.substring(5), wantPx);
            byte[] data = fetch ? WidgetCache.poster(c, api, url, wantPx) : WidgetCache.savedPoster(c, url);
            if (data == null) return null;
            BitmapFactory.Options o = bounds();
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            o.inSampleSize = sample(o.outWidth, wantPx);
            o.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Bitmap photo(String path, int wantPx) {
        BitmapFactory.Options o = bounds();
        BitmapFactory.decodeFile(path, o);
        o.inSampleSize = sample(o.outWidth, wantPx);
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(path, o);
    }

    private static BitmapFactory.Options bounds() {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        return o;
    }

    private static int sample(int width, int wantPx) {
        int n = 1;
        while (width / (n * 2) >= wantPx) n *= 2;
        return n;
    }

    Bitmap hero(KynthosApi.LibraryEntry g) {
        return g == null || g.game_key == null ? null : image(KynthosApi.artPath(g.game_key, "hero", 960), 960);
    }

    Bitmap logo(String gameKey) {
        return gameKey == null ? null : image(KynthosApi.artPath(gameKey, "logo", 480), 480);
    }

    Bitmap cover(KynthosApi.LibraryEntry g) {
        return g == null ? null : image(Widgets.art(g, "portrait", 360), 360);
    }
}
