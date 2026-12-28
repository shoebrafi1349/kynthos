package app.kynthos.home;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Bundle;
import android.os.SystemClock;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * What the Kynthos widgets share: each widget's own settings, its size class,
 * posters (rounded, tinted, small enough for RemoteViews), tap actions, and
 * the 15-minute refresh.
 */
final class Widgets {
    private static final String PREFS = "kynthos_widgets";
    private static final String KEY_HOST_UUID = "host_uuid";
    static final String ACTION_REFRESH = "app.kynthos.home.WIDGET_REFRESH";
    /** Below this many dp a side counts as the short one (2 cells). */
    private static final int TWO_CELLS_DP = 220;
    /**
     * Longest edge of any widget bitmap. One update travels in a binder
     * transaction of about 1 MB, so a 300x400 ARGB poster (~480 KB) is the
     * most a single image may take; layouts with several images pass smaller
     * widths (see SMALL_COVER_PX).
     */
    private static final int MAX_POSTER_PX = 400;
    /** Covers in the shelf's row of three. */
    static final int SMALL_COVER_PX = 150;
    /** Network calls of one redraw run side by side on this pool. */
    private static final java.util.concurrent.ExecutorService POOL = java.util.concurrent.Executors.newCachedThreadPool();

    private Widgets() {}

    // ---------------------------------------------------------------- Settings

    /** Value of {@link Settings#game} for "Most played" (empty so existing widgets stay on it). */
    static final String GAME_MOST_PLAYED = "";
    /**
     * Sentinel in {@link Settings#game} for "Recently played". Uses a leading newline
     * so it cannot collide with a library game key (see {@link Settings#picks}).
     */
    static final String GAME_RECENT = "\nrecent";

    /** One widget's choices from the Customise screen. */
    static final class Settings {
        /** Library game key; empty = most played, {@link #GAME_RECENT} = recently played. */
        String game = GAME_MOST_PLAYED;
        /** portrait, square, landscape, hero, url (posterUrl) or gallery (a copied photo). */
        String poster = "portrait";
        String posterUrl = "";
        /** launch (play here), ask, open (the game page), tv. */
        String tap = WidgetLogic.GAME_PAGE;
        /** none, title, stats */
        String overlay = "stats";
        boolean round = true;
        boolean badge = true;
        /** ARGB tint over the poster; 0 = none. */
        int tint = 0;
        /** Shelf: most, recent or pick. */
        String shelf = "most";
        /** Shelf: picked game keys. */
        List<String> picks = new ArrayList<>();
        /**
         * Round 5: the art shape the Game widget fills itself with (an
         * ArtShape id, or "auto"). Empty keeps the round-4 tall, wide and
         * showcase layouts, so widgets placed before round 5 look the same.
         */
        String shape = "";
        /** When the widget's shape differs from the art: false crops it to fill (Fill), true shows all of it with bars (Kynthos). */
        boolean fit = false;
        /** The game's name and the play button over the art. */
        boolean nameAndPlay = true;
        /** A SteamGridDB picture per KynthosApi art shape; none = the PC's own choice for that shape. */
        java.util.Map<String, String> pictures = new java.util.HashMap<>();

        // Round 102 (round-102-widgets.html): the mock-up's defaults.
        /** Game: logo, text or none. */
        String title = "logo";
        boolean btn = true;
        boolean hours = true;
        boolean last = true;
        /** Game: what the play button does (WidgetLogic's choices); {@link #tap} is the picture. */
        String button = WidgetLogic.PLAY_HERE;
        /** Dashboard: what Shows and Look switch on. */
        boolean art = true;
        boolean temps = false;
        boolean today = false;
        boolean desktop = false;
        /** Dashboard: pc, home or none. */
        String dashTap = "pc";
        /** Dashboard: what a tap on a game does. */
        String cover = WidgetLogic.PLAY_HERE;
        /** Play time: reel, title or sky. */
        String style = "reel";
        boolean line = true;
        /** Play time: playtime, game or none. */
        String playTap = "playtime";

        boolean isMostPlayed() {
            return game == null || GAME_MOST_PLAYED.equals(game);
        }

        boolean isRecentGame() {
            return GAME_RECENT.equals(game);
        }

        boolean isAutomaticGame() {
            return isMostPlayed() || isRecentGame();
        }

        static Settings load(Context c, int id) {
            SharedPreferences p = prefs(c);
            Settings s = new Settings();
            String k = id + ".";
            s.game = p.getString(k + "game", s.game);
            s.poster = p.getString(k + "poster", s.poster);
            s.posterUrl = p.getString(k + "posterUrl", s.posterUrl);
            s.tap = p.getString(k + "tap", s.tap);
            s.overlay = p.getString(k + "overlay", s.overlay);
            s.round = p.getBoolean(k + "round", s.round);
            s.badge = p.getBoolean(k + "badge", s.badge);
            s.tint = p.getInt(k + "tint", s.tint);
            s.shelf = p.getString(k + "shelf", s.shelf);
            String picks = p.getString(k + "picks", "");
            if (!picks.isEmpty()) {
                Collections.addAll(s.picks, picks.split("\n"));
            }
            s.shape = p.getString(k + "shape", s.shape);
            s.fit = p.getBoolean(k + "fit", s.fit);
            s.nameAndPlay = p.getBoolean(k + "nameAndPlay", s.nameAndPlay);
            for (String api : ART_APIS) {
                String url = p.getString(k + "pic." + api, "");
                if (!url.isEmpty()) s.pictures.put(api, url);
            }
            String oldOverlay = p.getString(k + "overlay", null);
            s.title = WidgetLogic.title(p.getString(k + "title", null), oldOverlay, s.shape, s.nameAndPlay);
            s.btn = p.getBoolean(k + "btn", s.nameAndPlay);
            s.hours = WidgetLogic.info(p.contains(k + "hours") ? p.getBoolean(k + "hours", true) : null, oldOverlay);
            s.last = WidgetLogic.info(p.contains(k + "last") ? p.getBoolean(k + "last", true) : null, oldOverlay);
            s.button = p.getString(k + "button", s.button);
            s.art = p.getBoolean(k + "art", s.art);
            s.temps = p.getBoolean(k + "temps", s.temps);
            s.today = p.getBoolean(k + "today", s.today);
            s.desktop = p.getBoolean(k + "desktop", s.desktop);
            s.dashTap = p.getString(k + "dashTap", s.dashTap);
            s.cover = p.getString(k + "cover", s.cover);
            s.style = p.getString(k + "style", s.style);
            s.line = p.getBoolean(k + "line", s.line);
            s.playTap = p.getString(k + "playTap", s.playTap);
            return s;
        }

        /** True once the widget was saved from the Customise screen (false while it is being added). */
        static boolean exists(Context c, int id) {
            return prefs(c).contains(id + ".poster");
        }

        void save(Context c, int id) {
            String k = id + ".";
            SharedPreferences.Editor e = prefs(c).edit()
                    .putString(k + "game", game)
                    .putString(k + "poster", poster)
                    .putString(k + "posterUrl", posterUrl)
                    .putString(k + "tap", tap)
                    .putString(k + "overlay", overlay)
                    .putBoolean(k + "round", round)
                    .putBoolean(k + "badge", badge)
                    .putInt(k + "tint", tint)
                    .putString(k + "shelf", shelf)
                    .putString(k + "picks", android.text.TextUtils.join("\n", picks))
                    .putString(k + "shape", shape)
                    .putBoolean(k + "fit", fit)
                    .putBoolean(k + "nameAndPlay", nameAndPlay)
                    .putString(k + "title", title)
                    .putBoolean(k + "btn", btn)
                    .putBoolean(k + "hours", hours)
                    .putBoolean(k + "last", last)
                    .putString(k + "button", button)
                    .putBoolean(k + "art", art)
                    .putBoolean(k + "temps", temps)
                    .putBoolean(k + "today", today)
                    .putBoolean(k + "desktop", desktop)
                    .putString(k + "dashTap", dashTap)
                    .putString(k + "cover", cover)
                    .putString(k + "style", style)
                    .putBoolean(k + "line", line)
                    .putString(k + "playTap", playTap);
            for (String api : ART_APIS) {
                String url = pictures.get(api);
                if (url == null || url.isEmpty()) e.remove(k + "pic." + api);
                else e.putString(k + "pic." + api, url);
            }
            e.apply();
        }

        static void delete(Context c, int id) {
            SharedPreferences p = prefs(c);
            SharedPreferences.Editor e = p.edit();
            for (String key : p.getAll().keySet()) {
                if (key.startsWith(id + ".")) {
                    e.remove(key);
                }
            }
            e.apply();
            //noinspection ResultOfMethodCallIgnored
            galleryFile(c, id).delete();
        }
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Where a widget's own photo (picked from the gallery) is kept. */
    static File galleryFile(Context c, int id) {
        return new File(c.getFilesDir(), "widget-" + id + ".jpg");
    }

    static String hostUuid(Context c) {
        return prefs(c).getString(KEY_HOST_UUID, "");
    }

    static void rememberHost(Context c, String uuid) {
        if (uuid != null && !uuid.isEmpty()) {
            prefs(c).edit().putString(KEY_HOST_UUID, uuid).apply();
        }
    }

    // ---------------------------------------------------------------- Size

    enum Size { SMALL, TALL, WIDE, LARGE }

    /**
     * The widget's shape on the home screen. In portrait the launcher reports
     * min width and max height as the real size.
     */
    static Size size(AppWidgetManager m, int id) {
        Bundle o = m.getAppWidgetOptions(id);
        int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250);
        int h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110);
        return sizeClass(w, h);
    }

    /** The shape class for a width and height in dp: a side of 220 dp or more is two cells or more. */
    static Size sizeClass(int widthDp, int heightDp) {
        boolean wide = widthDp >= TWO_CELLS_DP;
        boolean tall = heightDp >= TWO_CELLS_DP;
        return wide && tall ? Size.LARGE : wide ? Size.WIDE : tall ? Size.TALL : Size.SMALL;
    }

    /**
     * The widget's real size in dp, {width, height}, as the launcher reports
     * it (Samsung reports the size the widget was dragged to); null until it
     * says. In portrait the min width and max height are the real size, as
     * in size().
     */
    static float[] sizeDp(AppWidgetManager m, int id) {
        Bundle o = m.getAppWidgetOptions(id);
        int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
        int h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
        if ((w <= 0 || h <= 0) && android.os.Build.VERSION.SDK_INT >= 31) {
            ArrayList<android.util.SizeF> sizes = o.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
            if (sizes != null && !sizes.isEmpty() && sizes.get(0).getWidth() > 0 && sizes.get(0).getHeight() > 0) {
                return new float[]{sizes.get(0).getWidth(), sizes.get(0).getHeight()};
            }
        }
        return w > 0 && h > 0 ? new float[]{w, h} : null;
    }

    static int widthPx(Context c, AppWidgetManager m, int id) {
        int w = m.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180);
        return Math.min(MAX_POSTER_PX, KynthosViews.dp(c, w));
    }

    // ---------------------------------------------------------------- Art shapes (round 5)

    /** The KynthosApi art shapes a Game widget can show; a picture is kept for each. */
    static final String[] ART_APIS = {"square", "galaxy", "portrait", "landscape"};
    /** One SteamGridDB shape: its id in the settings, its label, the art asked of the PC, and its ratio. */
    static final class ArtShape {
        final String id;
        final String label;
        /** The KynthosApi art shape it is drawn from (3:4 uses the 22:31 art, trimmed top and bottom). */
        final String api;
        final int w;
        final int h;

        ArtShape(String id, String label, String api, int w, int h) {
            this.id = id;
            this.label = label;
            this.api = api;
            this.w = w;
            this.h = h;
        }

        float ratio() {
            return w / (float) h;
        }

        /**
         * The width asked of the PC: the long edge lands on MAX_POSTER_PX.
         * It is the same at every widget size, so saved posters are shared.
         */
        int requestWidth() {
            return ratio() >= 1 ? MAX_POSTER_PX : Math.round(MAX_POSTER_PX * ratio());
        }
    }

    static final ArtShape[] ART_SHAPES = {
            new ArtShape("square", "1:1", "square", 1, 1),
            new ArtShape("galaxy", "22:31", "galaxy", 22, 31),
            new ArtShape("portrait", "2:3", "portrait", 2, 3),
            new ArtShape("three_four", "3:4", "galaxy", 3, 4),
            new ArtShape("landscape", "92:43", "landscape", 92, 43),
    };

    /**
     * The shape a widget shows: the one it was set to, or with "auto" the one
     * whose ratio is closest to the widget's size (2:3 while the size is unknown).
     */
    static ArtShape artShape(String setting, float[] sizeDp) {
        for (ArtShape s : ART_SHAPES) {
            if (s.id.equals(setting)) return s;
        }
        ArtShape best = ART_SHAPES[2];
        if (sizeDp == null) return best;
        double want = Math.log(sizeDp[0] / sizeDp[1]);
        double gap = Double.MAX_VALUE;
        for (ArtShape s : ART_SHAPES) {
            double d = Math.abs(Math.log(s.ratio()) - want);
            if (d < gap) {
                gap = d;
                best = s;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- Posters

    /** Fetches an image about `widthPx` wide, rounded and tinted per the settings. */
    static Bitmap poster(Context c, KynthosApi api, String url, int widthPx, boolean round, int tint) {
        Bitmap raw = decodeCapped(c, api, url, widthPx);
        return raw == null ? null : finish(c, raw, round, tint);
    }

    /**
     * An image about `widthPx` wide, from the phone's saved copy or the PC
     * (WidgetCache), at most MAX_POSTER_PX on its long edge; null when it
     * cannot be had.
     */
    static Bitmap decodeCapped(Context c, KynthosApi api, String url, int widthPx) {
        try {
            byte[] data;
            if (url.startsWith("file:")) {
                data = readFile(new File(url.substring(5)));
            } else {
                // Kept on the phone; fetched again only when the art changed (WidgetCache).
                data = WidgetCache.poster(c, api, url, widthPx);
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            while (bounds.outWidth / (opts.inSampleSize * 2) >= widthPx) {
                opts.inSampleSize *= 2;
            }
            Bitmap raw = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (raw == null) {
                return null;
            }
            int edge = Math.max(raw.getWidth(), raw.getHeight());
            int limit = Math.min(MAX_POSTER_PX, Math.max(widthPx, 1) * 2);
            if (edge > limit) {
                raw = Bitmap.createScaledBitmap(raw, raw.getWidth() * limit / edge, raw.getHeight() * limit / edge, true);
            }
            return raw;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readFile(File f) throws java.io.IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream((int) f.length());
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static Bitmap finish(Context c, Bitmap src, boolean round, int tint) {
        float radius = round ? KynthosViews.dp(c, 18) * (src.getWidth() / (float) Math.max(1, KynthosViews.dp(c, 180))) : 0;
        return finish(src, radius, tint);
    }

    /** Rounds the corners by `radius` px and lays the tint over. */
    private static Bitmap finish(Bitmap src, float radius, int tint) {
        Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        RectF rect = new RectF(0, 0, src.getWidth(), src.getHeight());
        canvas.drawRoundRect(rect, radius, radius, paint);
        if (tint != 0) {
            Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            tintPaint.setColor(tint);
            canvas.drawRoundRect(rect, radius, radius, tintPaint);
        }
        return out;
    }

    /** The URL for a widget's poster in `shape`, honouring its own poster choice. */
    static String posterUrl(Context c, int id, Settings s, KynthosApi.LibraryEntry game, String shape, int widthPx) {
        if ("gallery".equals(s.poster) && galleryFile(c, id).exists()) {
            return "file:" + galleryFile(c, id).getPath();
        }
        if ("url".equals(s.poster) && !s.posterUrl.isEmpty()) {
            return s.posterUrl;
        }
        return KynthosApi.artPath(game.game_key, shape, widthPx);
    }

    // ---------------------------------------------------------------- Games

    /** Library games ordered by play time (most played first), then the rest. */
    static List<KynthosApi.LibraryEntry> mostPlayed(KynthosApi.History history, List<KynthosApi.LibraryEntry> library) {
        List<KynthosApi.PlayedGame> played = history == null || history.games == null ? new ArrayList<>() : new ArrayList<>(history.games);
        Collections.sort(played, (a, b) -> Long.compare(b.total_seconds, a.total_seconds));
        return ordered(played, library);
    }

    /** Library games ordered by last played. */
    /**
     * Whatever was streamed last, on any device: a library game, or an Apollo
     * app such as Desktop (then without a game key). Null when nothing has
     * been played and the library is empty.
     */
    static KynthosApi.LibraryEntry lastPlayed(KynthosApi.History history, List<KynthosApi.LibraryEntry> library) {
        KynthosApi.PlayedGame p = history == null || history.games == null || history.games.isEmpty() ? null : history.games.get(0);
        if (p == null) {
            return library == null || library.isEmpty() ? null : library.get(0);
        }
        if (library != null) {
            for (KynthosApi.LibraryEntry g : library) {
                if (p.app_uuid != null && p.app_uuid.equals(g.apollo_uuid)) return g;
            }
        }
        return appEntry(p.app_uuid, p.app_name);
    }

    /** An Apollo app (not a library game) as an entry Kynthos can show and launch. */
    static KynthosApi.LibraryEntry appEntry(String uuid, String name) {
        KynthosApi.LibraryEntry e = new KynthosApi.LibraryEntry();
        e.apollo_uuid = uuid;
        e.title = name;
        e.orientation = "landscape";
        return e;
    }

    /** A game's art in `shape`, or an app's own Apollo picture. */
    static String art(KynthosApi.LibraryEntry e, String shape, int widthPx) {
        return e.game_key != null ? KynthosApi.artPath(e.game_key, shape, widthPx)
                : "/api/v1/apollo/apps/" + android.net.Uri.encode(e.apollo_uuid) + "/image";
    }

    static List<KynthosApi.LibraryEntry> recentlyPlayed(KynthosApi.History history, List<KynthosApi.LibraryEntry> library) {
        return ordered(history == null || history.games == null ? new ArrayList<>() : history.games, library);
    }

    private static List<KynthosApi.LibraryEntry> ordered(List<KynthosApi.PlayedGame> played, List<KynthosApi.LibraryEntry> library) {
        List<KynthosApi.LibraryEntry> out = new ArrayList<>();
        if (library == null || library.isEmpty()) {
            return out;
        }
        for (KynthosApi.PlayedGame p : played) {
            for (KynthosApi.LibraryEntry g : library) {
                if (p.app_uuid != null && p.app_uuid.equals(g.apollo_uuid) && !out.contains(g)) {
                    out.add(g);
                }
            }
        }
        for (KynthosApi.LibraryEntry g : library) {
            if (!out.contains(g)) {
                out.add(g);
            }
        }
        return out;
    }

    static KynthosApi.PlayedGame stats(KynthosApi.History history, KynthosApi.LibraryEntry game) {
        if (history == null || history.games == null || game == null) {
            return null;
        }
        for (KynthosApi.PlayedGame p : history.games) {
            if (p.app_uuid != null && p.app_uuid.equals(game.apollo_uuid)) {
                return p;
            }
        }
        return null;
    }

    /** "31h played · last played Monday". */
    static String statsLine(KynthosApi.PlayedGame p) {
        if (p == null) {
            return "Not played yet";
        }
        long hours = PlaytimeFormat.wholeHours(p.total_seconds);
        String time = hours >= 1 ? hours + "h played" : (p.total_seconds / 60) + " min played";
        return time + " · last played " + when(p.last_played);
    }

    /** today, yesterday, a weekday within a week, else the date. Shown in local time (IST). */
    static String when(String iso) {
        try {
            SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            in.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            java.util.Date d = in.parse(iso.length() > 19 ? iso.substring(0, 19) : iso);
            Calendar then = Calendar.getInstance();
            then.setTime(d);
            Calendar now = Calendar.getInstance();
            int days = (now.get(Calendar.YEAR) - then.get(Calendar.YEAR)) * 365
                    + now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR);
            if (days <= 0) return "today";
            if (days == 1) return "yesterday";
            if (days < 7) return new SimpleDateFormat("EEEE", Locale.US).format(d);
            return new SimpleDateFormat("d MMM", Locale.US).format(d);
        } catch (Exception e) {
            return "recently";
        }
    }

    /** Starts `work` now on the shared pool; `get()` it when the result is needed. */
    static <T> java.util.concurrent.Future<T> async(java.util.concurrent.Callable<T> work) {
        return POOL.submit(work);
    }

    /**
     * The value, or `fallback` when the call failed (an older Kynthos may lack
     * the route) or was never made (null: skipped while the PC is offline).
     */
    static <T> T orElse(java.util.concurrent.Future<T> f, T fallback) {
        if (f == null) return fallback;
        try {
            return f.get();
        } catch (Exception e) {
            return fallback;
        }
    }

    /** Runs `work` with a hard deadline, so a slow PC cannot outlast the broadcast. */
    static <T> T within(long millis, java.util.concurrent.Callable<T> work) throws Exception {
        java.util.concurrent.Future<T> f = POOL.submit(work);
        try {
            return f.get(millis, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
        } finally {
            f.cancel(true);
        }
    }

    // ---------------------------------------------------------------- Taps
    //
    // Every tap target gets its own `slot` name (provider, widget id, button).
    // It is the PendingIntent's action, so two targets never share an intent
    // (extras do not count when Android matches PendingIntents), and its hash
    // is only the request code.

    /** Starts a game from a widget: in a shape, asking for one, or opening its sheet. */
    static PendingIntent play(Context c, String slot, KynthosApi.LibraryEntry game, String mode, String orientation) {
        Intent i = new Intent(c, WidgetActivity.class)
                .setAction("kynthos.widget." + slot)
                .putExtra(WidgetActivity.EXTRA_MODE, mode)
                .putExtra(WidgetActivity.EXTRA_GAME_KEY, game.game_key)
                .putExtra(WidgetActivity.EXTRA_APP_UUID, game.apollo_uuid)
                .putExtra(WidgetActivity.EXTRA_TITLE, game.title)
                .putExtra(WidgetActivity.EXTRA_SAVED_SHAPE, game.orientation)
                .putExtra(WidgetActivity.EXTRA_ORIENTATION, orientation)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(c, slot.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Streams Apollo's portrait desktop. */
    /** Resumes the running stream on this phone, in the shape it runs in. */
    static PendingIntent resume(Context c, String slot, KynthosApi.CurrentSession s) {
        KynthosApi.LibraryEntry app = appEntry(s.app_uuid, s.app_name);
        return play(c, slot, app, WidgetActivity.MODE_PLAY, s.orientation == null ? "landscape" : s.orientation);
    }

    /** False only when the PC says no device is connected to the running game; older PCs do not say. */
    static boolean connected(KynthosApi.CurrentSession s) {
        return s.connected == null || s.connected;
    }

    /** "Streaming now · TV", or "Running on the PC" while no device is connected. */
    static String liveLine(KynthosApi.CurrentSession s) {
        if (!connected(s)) return "Running on the PC";
        return "Streaming now · " + (s.device == null || s.device.isEmpty() ? "another device" : s.device);
    }

    /** "TV", "My Phone"...: where the running stream is, for "Streaming on the TV". */
    static String onDevice(KynthosApi.CurrentSession s) {
        return s.device == null || s.device.isEmpty() ? "another device" : "TV".equalsIgnoreCase(s.device) ? "the TV" : s.device;
    }

    static PendingIntent portraitDesktop(Context c, String slot) {
        Intent i = new Intent(c, WidgetActivity.class)
                .setAction("kynthos.widget." + slot)
                .putExtra(WidgetActivity.EXTRA_MODE, WidgetActivity.MODE_DESKTOP)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(c, slot.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent openApp(Context c, String slot, int tab) {
        Intent i = new Intent(c, KynthosActivity.class)
                .setAction("kynthos.widget.open." + slot)
                .putExtra(KynthosActivity.EXTRA_TAB, tab)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, slot.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** A broadcast back to `provider` (pause, end, lock, refresh). */
    static PendingIntent action(Context c, Class<?> provider, String action, int widgetId) {
        Intent i = new Intent(c, provider).setAction(action).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
        return PendingIntent.getBroadcast(c, (action + widgetId).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ---------------------------------------------------------------- Refresh

    private static final Class<?>[] PROVIDERS = {DashboardWidget.class, PlayTimeWidget.class, GameWidget.class,
            PosterWidget.class, ShelfWidget.class};

    /** Redraws every Kynthos widget, e.g. after the app saw something change. */
    static void refreshAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (Class<?> p : PROVIDERS) {
            int[] ids = m.getAppWidgetIds(new ComponentName(c, p));
            if (ids.length > 0) {
                c.sendBroadcast(new Intent(c, p).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids));
            }
        }
    }

    static boolean anyPlaced(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (Class<?> p : PROVIDERS) {
            if (m.getAppWidgetIds(new ComponentName(c, p)).length > 0) {
                return true;
            }
        }
        return false;
    }

    /** Every 15 minutes while any widget is placed; inexact, so it rides other wake-ups. */
    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                AlarmManager.INTERVAL_FIFTEEN_MINUTES, refreshIntent(c));
    }

    static void unscheduleIfUnused(Context c) {
        if (anyPlaced(c)) {
            return;
        }
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            am.cancel(refreshIntent(c));
        }
    }

    private static PendingIntent refreshIntent(Context c) {
        Intent i = new Intent(c, DashboardWidget.class).setAction(ACTION_REFRESH);
        return PendingIntent.getBroadcast(c, 4711, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
