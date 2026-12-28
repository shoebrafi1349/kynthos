package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The Wall Studio's pictures (round 67): thumbnails of the TV's album photos and saved sketches, and the art of the
 * games, as bitmaps the painter can draw. Album and sketch thumbnails come from the hub
 * ({@code GET /api/v1/tv/thumb/{kind}/{ref}}; KynthosApi tries the hub, then the relay, then the PC); game art from the
 * PC's art routes. Each one is kept in memory and on disk, keyed by what it is and when it changed, so a reused file
 * name never shows an old picture. {@link #get} answers at once (null while loading) and calls {@code onReady}, on
 * the main thread, when something new arrived. A picture that could not be fetched is retried after a while.
 */
final class StudioThumbs {
    static final int MAX_EDGE_PX = 640;
    private static final long RETRY_AFTER_MS = 30_000;
    private static final long DAY_MS = 24L * 3_600_000L;
    private static final String DIR = "studio-thumbs";
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final LruCache<String, Bitmap> MEMORY = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private static final Set<String> LOADING = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Map<String, Long> FAILED = new HashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final Context context;
    private final KynthosApi api;
    private final Runnable onReady;

    StudioThumbs(Context context, KynthosApi api, Runnable onReady) {
        this.context = context.getApplicationContext();
        this.api = api;
        this.onReady = onReady;
    }

    /** "album", "sketch" or "app" thumbnails from the hub: the path of one, with the file name safely encoded. */
    static String thumbPath(String kind, String ref) {
        return "/api/v1/tv/thumb/" + kind + "/" + Uri.encode(ref);
    }

    /** The cache key: kind, ref and the time it last changed. */
    static String key(String kind, String ref, long at) {
        return kind + "/" + ref + "@" + at;
    }

    Bitmap album(String ref, long at) {
        return fetch(key("album", ref, at), thumbPath("album", ref));
    }

    Bitmap sketch(String id, long at) {
        return fetch(key("sketch", id, at), thumbPath("sketch", id));
    }

    /** The icon of the app the TV shows (kind "app", ref = package name); the cache key turns over daily so an updated icon shows. */
    Bitmap app(String pkg) {
        return fetch(key("app", pkg, System.currentTimeMillis() / DAY_MS), thumbPath("app", pkg));
    }

    /** A game's picture from the PC: {@code shape} is "landscape" (hero) or "portrait" (cover). */
    Bitmap game(String gameKey, String shape) {
        return fetch(key("game-" + shape, gameKey, 0), KynthosApi.artPath(gameKey, shape, MAX_EDGE_PX));
    }

    private Bitmap fetch(String key, String path) {
        Bitmap hit = MEMORY.get(key);
        if (hit != null) return hit;
        synchronized (FAILED) {
            Long failedAt = FAILED.get(key);
            if (failedAt != null && System.currentTimeMillis() - failedAt < RETRY_AFTER_MS) return null;
        }
        if (!LOADING.add(key)) return null;
        POOL.execute(() -> {
            try {
                Bitmap b = fromDisk(key);
                if (b == null) {
                    byte[] data = api.cover(path);
                    b = decode(data);
                    if (b != null) toDisk(key, data);
                }
                if (b == null) throw new IOException("not a picture");
                MEMORY.put(key, b);
                MAIN.post(onReady);
            } catch (Exception e) {
                synchronized (FAILED) {
                    FAILED.put(key, System.currentTimeMillis());
                }
            } finally {
                LOADING.remove(key);
            }
        });
        return null;
    }

    /** Forgets everything that failed, so a Retry fetches again at once. */
    static void retryFailed() {
        synchronized (FAILED) {
            FAILED.clear();
        }
    }

    private static Bitmap decode(byte[] data) {
        if (data == null || data.length == 0) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE_PX) sample *= 2;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    private File file(String key) {
        File dir = new File(context.getCacheDir(), DIR);
        if (!dir.exists() && !dir.mkdirs()) return null;
        return new File(dir, sha1(key));
    }

    private Bitmap fromDisk(String key) {
        File f = file(key);
        if (f == null || !f.exists()) return null;
        return BitmapFactory.decodeFile(f.getPath());
    }

    private void toDisk(String key, byte[] data) {
        File f = file(key);
        if (f == null) return;
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
        } catch (IOException e) {
            return;
        }
        if (!tmp.renameTo(f)) tmp.delete();
    }

    private static String sha1(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x));
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
