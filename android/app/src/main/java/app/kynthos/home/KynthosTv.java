package app.kynthos.home;

import android.annotation.TargetApi;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;

import androidx.tvprovider.media.tv.Channel;
import androidx.tvprovider.media.tv.ChannelLogoUtils;
import androidx.tvprovider.media.tv.PreviewProgram;
import androidx.tvprovider.media.tv.TvContractCompat;
import androidx.tvprovider.media.tv.WatchNextProgram;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Kynthos on a TV: detection, the send-to-phone QR code, and the rows Kynthos
 * puts on the TV's home screen (Projectivy or Google TV): Watch Next
 * ("Continue") and "Your games".
 */
final class KynthosTv {
    private static final String PREFS = "kynthos_tv";
    private static final int ROW_LIMIT = 20;
    private static final int POSTER_PX = 300;
    private static final int WIDE_PX = 480;

    private KynthosTv() {}

    /**
     * The TV app and the phone app are two builds of one codebase (product flavors), so this is
     * a build-time constant: R8 drops the other app's screens from each APK.
     */
    static boolean isTv(Context c) {
        return app.kynthos.stream.BuildConfig.IS_TV;
    }

    // ---------------------------------------------------------------- Links

    static Uri playLink(KynthosApi.LibraryEntry g) {
        return Uri.parse("kynthos://play?uuid=" + Uri.encode(g.apollo_uuid) + "&title=" + Uri.encode(g.title));
    }

    static Bitmap qr(String text, int sizePx) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints);
            Bitmap bmp = Bitmap.createBitmap(m.getWidth(), m.getHeight(), Bitmap.Config.RGB_565);
            for (int y = 0; y < m.getHeight(); y++) {
                for (int x = 0; x < m.getWidth(); x++) {
                    bmp.setPixel(x, y, m.get(x, y) ? Color.BLACK : Color.WHITE);
                }
            }
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- Home-screen rows

    /**
     * Rebuilds the home-screen rows from the PC. Blocking; run off the main
     * thread (TvSyncJob). Android 8+ only; older TVs have no channels.
     */
    /** One sync at a time: the boot, 15-minute and on-open jobs can start together. */
    private static final Object SYNC_LOCK = new Object();

    @TargetApi(Build.VERSION_CODES.O)
    static void syncHomeScreen(Context c, KynthosApi api) throws Exception {
        synchronized (SYNC_LOCK) {
            syncRows(c, api);
        }
    }

    @TargetApi(Build.VERSION_CODES.O)
    private static void syncRows(Context c, KynthosApi api) throws Exception {
        removeStrayChannels(c);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        List<KynthosApi.LibraryEntry> library = api.library();
        KynthosApi.History history = null;
        try {
            history = api.history(20);
        } catch (Exception ignored) {
            // Older Kynthos: no Continue row.
        }
        List<KynthosApi.LibraryEntry> recent = Widgets.recentlyPlayed(history, library);
        long gamesChannel = channel(c, "games", "Your games", true);
        List<Program> games = new ArrayList<>();
        for (KynthosApi.LibraryEntry g : recent.subList(0, Math.min(ROW_LIMIT, recent.size()))) {
            // Your games use the wide (16:9) art, so the row reads like the rest of the TV.
            Uri art = cacheArt(c, api, KynthosApi.artPath(g.game_key, "landscape", WIDE_PX), "w-" + g.game_key, WIDE_PX);
            games.add(new Program(g.game_key, KynthosLaunch.shownName(g), Widgets.statsLine(Widgets.stats(history, g)), art, playLink(g), true));
        }
        replacePrograms(c, gamesChannel, "games", games);

        // Watch Next: the last game played on any device.
        KynthosApi.PlayedGame last = history == null || history.games == null || history.games.isEmpty() ? null : history.games.get(0);
        KynthosApi.LibraryEntry lastGame = recent.isEmpty() || last == null ? null : recent.get(0);
        updateWatchNext(c, api, lastGame, last);
    }

    private static final class Program {
        final String id;
        final String title;
        final String description;
        final Uri art;
        final Uri intent;
        /** 16:9 art instead of a 2:3 poster. */
        final boolean wide;

        Program(String id, String title, String description, Uri art, Uri intent, boolean wide) {
            this.id = id;
            this.title = title;
            this.description = description;
            this.art = art;
            this.intent = intent;
            this.wide = wide;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The channel's id, creating it (with the app's logo) the first time. */
    @TargetApi(Build.VERSION_CODES.O)
    private static long channel(Context c, String key, String name, boolean askBrowsable) {
        long id = prefs(c).getLong("channel." + key, -1);
        if (id >= 0) {
            try (android.database.Cursor cur = c.getContentResolver().query(TvContractCompat.buildChannelUri(id), null, null, null, null)) {
                if (cur != null && cur.moveToFirst()) {
                    return id;
                }
            }
        }
        Channel channel = new Channel.Builder()
                .setType(TvContractCompat.Channels.TYPE_PREVIEW)
                .setDisplayName(name)
                .setAppLinkIntentUri(Uri.parse("kynthos://home"))
                .setInternalProviderId(key)
                .build();
        Uri uri = c.getContentResolver().insert(TvContractCompat.Channels.CONTENT_URI, channel.toContentValues());
        if (uri == null) {
            throw new IllegalStateException("The TV refused the " + name + " row");
        }
        id = ContentUris.parseId(uri);
        Bitmap logo = appIcon(c);
        if (logo != null) {
            ChannelLogoUtils.storeChannelLogo(c, id, logo);
        }
        if (askBrowsable) {
            // The first row shows by itself; others the person turns on in the launcher.
            TvContractCompat.requestChannelBrowsable(c, id);
        }
        prefs(c).edit().putLong("channel." + key, id).apply();
        return id;
    }

    @TargetApi(Build.VERSION_CODES.O)
    private static void replacePrograms(Context c, long channelId, String key, List<Program> programs) {
        // Clear the whole row first: deleting only the ids from the last sync
        // left older copies behind (168 entries for 12 games), and the
        // launcher then drew the row empty.
        int removed = 0;
        try (android.database.Cursor cur = c.getContentResolver().query(
                TvContractCompat.buildPreviewProgramsUriForChannel(channelId), new String[]{"_id"}, null, null, null)) {
            while (cur != null && cur.moveToNext()) {
                removed += c.getContentResolver().delete(TvContractCompat.buildPreviewProgramUri(cur.getLong(0)), null, null);
            }
        }
        android.util.Log.i("KynthosTv", "Row " + key + ": cleared " + removed + " old entries");
        List<String> ids = new ArrayList<>();
        int weight = programs.size();
        for (Program p : programs) {
            PreviewProgram.Builder b = new PreviewProgram.Builder()
                    .setChannelId(channelId)
                    .setType(TvContractCompat.PreviewPrograms.TYPE_GAME)
                    .setTitle(p.title)
                    .setDescription(p.description)
                    .setIntentUri(p.intent)
                    .setInternalProviderId(p.id)
                    .setWeight(weight--)
                    .setPosterArtAspectRatio(p.wide ? TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9
                            : TvContractCompat.PreviewPrograms.ASPECT_RATIO_2_3);
            if (p.art != null) {
                b.setPosterArtUri(p.art);
            }
            Uri uri = c.getContentResolver().insert(TvContractCompat.PreviewPrograms.CONTENT_URI, b.build().toContentValues());
            if (uri != null) {
                ids.add(String.valueOf(ContentUris.parseId(uri)));
            }
        }
        prefs(c).edit().putString("programs." + key, android.text.TextUtils.join(",", ids)).apply();
        android.util.Log.i("KynthosTv", "Row " + key + " (channel " + channelId + "): " + ids.size() + " of " + programs.size()
                + " added, " + countPrograms(c, channelId) + " in the TV's list");
    }

    /**
     * Deletes Kynthos rows the app no longer uses (left by earlier installs or
     * syncs that lost their saved ids), so the launcher only offers the live
     * ones. Each remaining row is logged.
     */
    @TargetApi(Build.VERSION_CODES.O)
    private static void removeStrayChannels(Context c) {
        long games = prefs(c).getLong("channel.games", -1);
        try (android.database.Cursor cur = c.getContentResolver().query(TvContractCompat.Channels.CONTENT_URI,
                new String[]{TvContractCompat.Channels._ID, TvContractCompat.Channels.COLUMN_DISPLAY_NAME,
                        TvContractCompat.Channels.COLUMN_BROWSABLE}, null, null, null)) {
            while (cur != null && cur.moveToNext()) {
                long id = cur.getLong(0);
                boolean live = id == games;
                android.util.Log.i("KynthosTv", "Channel " + id + " \"" + cur.getString(1) + "\" browsable=" + cur.getInt(2) + (live ? "" : " (stray, removed)"));
                if (!live) {
                    c.getContentResolver().delete(TvContractCompat.buildChannelUri(id), null, null);
                }
            }
        } catch (RuntimeException e) {
            android.util.Log.w("KynthosTv", "Could not list the rows", e);
        }
    }

    /** How many of this channel's programs the TV's provider holds (for the log). */
    @TargetApi(Build.VERSION_CODES.O)
    private static int countPrograms(Context c, long channelId) {
        try (android.database.Cursor cur = c.getContentResolver().query(
                TvContractCompat.buildPreviewProgramsUriForChannel(channelId), new String[]{"_id"}, null, null, null)) {
            return cur == null ? -1 : cur.getCount();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    @TargetApi(Build.VERSION_CODES.O)
    private static void updateWatchNext(Context c, KynthosApi api, KynthosApi.LibraryEntry game, KynthosApi.PlayedGame played) {
        long old = prefs(c).getLong("watch_next", -1);
        if (old >= 0) {
            c.getContentResolver().delete(TvContractCompat.buildWatchNextProgramUri(old), null, null);
            prefs(c).edit().remove("watch_next").apply();
        }
        if (game == null || played == null) {
            return;
        }
        Uri art = cacheArt(c, api, KynthosApi.artPath(game.game_key, "landscape", WIDE_PX), "w-" + game.game_key, WIDE_PX);
        WatchNextProgram.Builder b = new WatchNextProgram.Builder()
                .setType(TvContractCompat.WatchNextPrograms.TYPE_GAME)
                .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                .setLastEngagementTimeUtcMillis(lastPlayedMillis(played))
                .setTitle(KynthosLaunch.shownName(game))
                .setDescription(Widgets.statsLine(played))
                .setIntentUri(playLink(game))
                .setInternalProviderId(game.game_key)
                .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9);
        if (art != null) {
            b.setPosterArtUri(art);
        }
        Uri uri = c.getContentResolver().insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, b.build().toContentValues());
        if (uri != null) {
            prefs(c).edit().putLong("watch_next", ContentUris.parseId(uri)).apply();
        }
    }

    private static long lastPlayedMillis(KynthosApi.PlayedGame p) {
        try {
            java.text.SimpleDateFormat in = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US);
            in.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            String iso = p.last_played;
            java.util.Date d = in.parse(iso.length() > 19 ? iso.substring(0, 19) : iso);
            return d == null ? System.currentTimeMillis() : d.getTime();
        } catch (Exception e) {
            return System.currentTimeMillis();
        }
    }

    // ---------------------------------------------------------------- Art

    /**
     * The launcher loads row art itself and cannot send Kynthos's token, so
     * posters are cached here and served by TvArtProvider.
     */
    private static Uri cacheArt(Context c, KynthosApi api, String url, String name, int widthPx) {
        File file = TvArtProvider.file(c, name);
        try {
            if (!file.exists() || System.currentTimeMillis() - file.lastModified() > 24L * 3600 * 1000) {
                byte[] data = api.image(url, widthPx);
                File tmp = new File(file.getPath() + ".new");
                File dir = file.getParentFile();
                if (dir != null && !dir.exists() && !dir.mkdirs()) {
                    return null;
                }
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(data);
                }
                if (!tmp.renameTo(file)) {
                    return null;
                }
            }
            return TvArtProvider.uri(c, name);
        } catch (Exception e) {
            return file.exists() ? TvArtProvider.uri(c, name) : null;
        }
    }

    private static Bitmap appIcon(Context c) {
        try {
            Drawable d = c.getPackageManager().getApplicationIcon(c.getPackageName());
            Bitmap bmp = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            d.setBounds(0, 0, 160, 160);
            d.draw(canvas);
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }
}
