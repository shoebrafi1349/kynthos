package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Loads covers and screenshots into ImageViews. Web images arrive from the PC
 * already shrunk to the size they are shown at (see KynthosApi.image), are kept on
 * disk so revisits are instant (the PC's own art too, rechecked by ETag once a
 * run), and decoded bitmaps stay in a memory cache shared by all Kynthos screens.
 */
final class KynthosImages {
    /** Enough parallel fetches to fill a row at once; the PC does the heavy lifting. */
    private static final ExecutorService POOL = Executors.newFixedThreadPool(6);
    /** An eighth of the app's heap, in KB. */
    private static final LruCache<String, Bitmap> MEMORY =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 1024 / 8)) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount() / 1024;
                }
            };
    private static final String DISK_DIR = "kynthos-images";
    /** PC art already checked with the PC this run (key = url@width). */
    private static final java.util.Set<String> CHECKED = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    private KynthosImages() {}

    /** Shows `url` in `view`, about `targetWidthPx` wide. Recycled views ignore stale results. */
    static void load(Context activity, KynthosApi api, String url, ImageView view, int targetWidthPx) {
        load(activity, api, url, view, targetWidthPx, null);
    }

    /** Like {@link #load}, and runs {@code onMissing} on the main thread when there is no picture to show at all. */
    static void load(Context activity, KynthosApi api, String url, ImageView view, int targetWidthPx, Runnable onMissing) {
        view.setImageBitmap(null);
        view.setTag(url);
        if (url == null || url.isEmpty()) {
            return;
        }
        String key = url + "@" + targetWidthPx;
        Bitmap cached = MEMORY.get(key);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        File disk = diskFile(activity, key);
        POOL.execute(() -> {
            try {
                if (url.startsWith("/")) {
                    pcArt(activity, api, url, key, disk, view, targetWidthPx);
                } else {
                    // Web images never change at the same address: the saved copy is final.
                    byte[] data = disk.exists() ? read(disk) : null;
                    if (data == null) {
                        data = api.image(url, targetWidthPx);
                        store(disk, data);
                    }
                    show(activity, url, key, decode(data, targetWidthPx), view);
                }
            } catch (Exception e) {
                // A missing image just leaves the placeholder (or the saved copy).
                if (onMissing != null && !disk.exists() && url.equals(view.getTag())) view.post(onMissing);
            }
        });
    }

    /**
     * The PC's own art (posters, covers, wallpapers): the saved copy shows at
     * once, even with the PC off; then, once per run, the PC is asked whether
     * it changed (ETag) and only a changed picture is downloaded again.
     */
    private static void pcArt(Context activity, KynthosApi api, String url, String key, File disk, ImageView view, int w) throws Exception {
        File tagFile = new File(disk.getPath() + ".tag");
        boolean saved = disk.exists();
        if (saved) {
            show(activity, url, key, decode(read(disk), w), view);
            if (!CHECKED.add(key)) return;
        }
        String held = saved && tagFile.exists() ? new String(read(tagFile), java.nio.charset.StandardCharsets.UTF_8) : null;
        KynthosApi.Art art = api.artIfChanged(url, held);
        if (art.bytes == null) return; // unchanged
        store(disk, art.bytes);
        if (art.tag != null) store(tagFile, art.tag.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        CHECKED.add(key);
        show(activity, url, key, decode(art.bytes, w), view);
    }

    private static void show(Context activity, String url, String key, Bitmap bmp, ImageView view) {
        if (bmp == null) return;
        MEMORY.put(key, bmp);
        Runnable apply = () -> {
            if (url.equals(view.getTag())) {
                view.setImageBitmap(bmp);
                // A picture that had to be fetched fades in instead of popping; cached ones show at once.
                if (!KynthosMotion.reduced(view.getContext())) {
                    view.setAlpha(0f);
                    view.animate().alpha(1f).setDuration(KynthosMotion.IMAGE_FADE_MS).start();
                }
            }
        };
        // The screensaver (a DreamService) has no Activity: it posts to the main looper instead.
        if (activity instanceof Activity) ((Activity) activity).runOnUiThread(apply);
        else new android.os.Handler(android.os.Looper.getMainLooper()).post(apply);
    }

    /** Lets go of one decoded picture (a hero that is no longer the current or the next). The saved copy stays on disk. */
    static void drop(String url, int targetWidthPx) {
        if (url != null) MEMORY.remove(url + "@" + targetWidthPx);
    }

    /**
     * Memory pressure (onTrimMemory) or Home stopping: SOME halves the cache, ALL empties it. Decoded
     * pictures come back from the saved copies on disk when they are wanted again.
     */
    static void trim(MemoryTrim.Level level) {
        if (level == MemoryTrim.Level.ALL) MEMORY.evictAll();
        else if (level == MemoryTrim.Level.SOME) MEMORY.trimToSize(MEMORY.size() / 2);
    }

    /**
     * Drops cached copies of an image after it changed on the PC, at every
     * width. `url` may carry a "&w=" size, which is ignored.
     */
    static void forget(String url) {
        int w = url.indexOf("&w=");
        String stem = w > 0 ? url.substring(0, w) : url;
        for (String key : MEMORY.snapshot().keySet()) {
            if (key.startsWith(stem)) {
                MEMORY.remove(key);
            }
        }
        // The saved copy is checked with the PC again on its next load.
        CHECKED.removeIf(key -> key.startsWith(stem));
    }

    private static File diskFile(Context activity, String key) {
        return new File(new File(activity.getCacheDir(), DISK_DIR), sha1(key) + ".img");
    }

    /** Written to a sibling first so a half-written file is never read back. */
    private static void store(File file, byte[] data) {
        try {
            File dir = file.getParentFile();
            if (dir != null && !dir.exists() && !dir.mkdirs()) {
                return;
            }
            File tmp = new File(file.getPath() + ".new");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
            }
            if (!tmp.renameTo(file)) {
                tmp.delete();
            }
        } catch (Exception ignored) {
            // Caching is best effort; the image still shows.
        }
    }

    private static byte[] read(File file) throws java.io.IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) file.length());
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String sha1(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : d) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static Bitmap decode(byte[] data, int targetWidthPx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int sample = 1;
        while (targetWidthPx > 0 && bounds.outWidth / (sample * 2) >= targetWidthPx) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }
}
