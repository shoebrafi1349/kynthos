package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The TV apps' banners and icons for the launcher's cards, kept as small
 * pictures on the device. Drawing them from the system means decoding every
 * app's resources on the main thread, which made the home screen take
 * seconds after the TV booted; now a card shows its saved picture, read off
 * the main thread, and the system is only asked again when an app updates.
 */
final class AppArt {
    /** A card's art: the banner, else the icon on its average colour. */
    static final class Art {
        final Bitmap banner;
        final Bitmap icon;
        final int tint;

        Art(Bitmap banner, Bitmap icon, int tint) {
            this.banner = banner;
            this.icon = icon;
            this.tint = tint;
        }
    }

    interface Ready {
        void art(Art a);
    }

    private static final int BANNER_W = 400, BANNER_H = 225, ICON = 128;
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final Map<String, Art> MEMORY = new ConcurrentHashMap<>();

    private AppArt() {}

    /** The art if it is already in memory (instant), else null. */
    static Art cached(String pkg) {
        return MEMORY.get(pkg);
    }

    /** Loads a card's art off the main thread: from the saved copy, or once from the system. */
    static void load(Activity a, LauncherStore store, String pkg, Ready ready) {
        POOL.execute(() -> {
            Art art = loadNow(a, store, pkg);
            if (art != null) a.runOnUiThread(() -> ready.art(art));
        });
    }

    private static Art loadNow(Context c, LauncherStore store, String pkg) {
        Art held = MEMORY.get(pkg);
        if (held != null) return held;
        long version;
        try {
            version = c.getPackageManager().getPackageInfo(pkg, 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
        File dir = new File(c.getFilesDir(), "app-art");
        File banner = new File(dir, pkg + "-" + version + ".banner.png");
        File icon = new File(dir, pkg + "-" + version + ".icon.png");
        Art art = null;
        if (banner.exists()) {
            art = new Art(BitmapFactory.decodeFile(banner.getPath()), null, 0);
        } else if (icon.exists()) {
            Bitmap i = BitmapFactory.decodeFile(icon.getPath());
            art = new Art(null, i, tint(i));
        }
        if (art == null || (art.banner == null && art.icon == null)) {
            art = fromSystem(store, pkg);
            prune(dir, pkg);
            if (art.banner != null) save(banner, art.banner);
            else if (art.icon != null) save(icon, art.icon);
        }
        MEMORY.put(pkg, art);
        return art;
    }

    private static Art fromSystem(LauncherStore store, String pkg) {
        Drawable b = store.banner(pkg);
        if (b != null) return new Art(draw(b, BANNER_W, BANNER_H), null, 0);
        Drawable i = store.icon(pkg);
        if (i == null) return new Art(null, null, TvUi.SURFACE);
        Bitmap bmp = draw(i, ICON, ICON);
        return new Art(null, bmp, tint(bmp));
    }

    private static Bitmap draw(Drawable d, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Drawable copy = d.getConstantState() != null ? d.getConstantState().newDrawable().mutate() : d;
        copy.setBounds(0, 0, w, h);
        copy.draw(new Canvas(b));
        return b;
    }

    /** The icon's average colour, darkened to sit behind it like the mock-up's brand cards. */
    private static int tint(Bitmap icon) {
        if (icon == null) return TvUi.SURFACE;
        Bitmap s = Bitmap.createScaledBitmap(icon, 16, 16, true);
        long r = 0, g = 0, bl = 0, n = 0;
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int p = s.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                r += Color.red(p);
                g += Color.green(p);
                bl += Color.blue(p);
                n++;
            }
        }
        if (s != icon) s.recycle();
        if (n == 0) return TvUi.SURFACE;
        float k = 0.32f; // dark enough for white text and the icon to read
        return Color.rgb((int) (r / n * k), (int) (g / n * k), (int) (bl / n * k));
    }

    /** Older copies (from before the app updated) go. */
    private static void prune(File dir, String pkg) {
        File[] old = dir.listFiles((d, name) -> name.startsWith(pkg + "-"));
        if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    private static void save(File f, Bitmap b) {
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        File tmp = new File(f.getPath() + ".new");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (Exception e) {
            return; // only the saved copy is lost
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(f);
    }
}
