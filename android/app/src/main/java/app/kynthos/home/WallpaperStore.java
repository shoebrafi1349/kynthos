package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Remembers the TV's wallpaper choice (round 45, section 2): whether to show a
 * drifting colour wash (random or one fixed palette), a dimmed photo from the
 * phone, or the last played game's hero art.
 */
final class WallpaperStore {
    static final String PREFS = "kynthos_wallpaper";
    static final String KEY_TYPE = "type";
    static final String KEY_PALETTE = "palette";
    static final String KEY_DIM = "dim";
    static final String KEY_BLUR = "blur";

    static final String TYPE_WASH = "wash";
    static final String TYPE_PHOTO = "photo";
    static final String TYPE_GAME = "game";
    /** The Kynthos landscape, by the time of day (round 132). */
    static final String TYPE_MOUNTAIN = "mountain";

    static final float DEFAULT_DIM = 0.45f;
    static final float DEFAULT_BLUR = 0.30f;
    static final String PHOTO_FILENAME = "wallpaper.jpg";

    interface Listener {
        void onWallpaperChanged();
    }

    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private WallpaperStore() {}

    static final class Choice {
        final String type;
        final String palette;
        final float dim;
        final float blur;

        Choice(String type, String palette, float dim, float blur) {
            this.type = WallpaperLogic.normalizeType(type);
            this.palette = WallpaperLogic.normalizePalette(palette);
            this.dim = WallpaperLogic.clampDim(dim);
            this.blur = WallpaperLogic.clampBlur(blur);
        }

        boolean isRandomWash() {
            return TYPE_WASH.equals(type) && palette == null;
        }

        boolean isHourLamp() {
            return TYPE_WASH.equals(type) && WallpaperLogic.HOUR_LAMP.equals(palette);
        }

        boolean isFixedWash() {
            return TYPE_WASH.equals(type) && palette != null && !WallpaperLogic.HOUR_LAMP.equals(palette);
        }

        boolean isPhoto() {
            return TYPE_PHOTO.equals(type);
        }

        boolean isMountain() {
            return TYPE_MOUNTAIN.equals(type);
        }

        boolean isGameArt() {
            return TYPE_GAME.equals(type);
        }
    }

    static Choice load(Context context) {
        if (context == null) return new Choice(TYPE_WASH, WallpaperLogic.HOUR_LAMP, DEFAULT_DIM, DEFAULT_BLUR);
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String type = p.getString(KEY_TYPE, TYPE_WASH);
        // Nothing saved yet is the Hour lamp (round 52); a chosen Random is saved as "random".
        String palette = p.getString(KEY_PALETTE, WallpaperLogic.HOUR_LAMP);
        float dim = p.getFloat(KEY_DIM, DEFAULT_DIM);
        float blur = p.getFloat(KEY_BLUR, DEFAULT_BLUR);
        return new Choice(type, palette, dim, blur);
    }

    static void save(Context context, Choice choice) {
        if (context == null || choice == null) return;
        SharedPreferences.Editor e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        e.putString(KEY_TYPE, choice.type);
        e.putString(KEY_PALETTE, choice.palette != null ? choice.palette : "random");
        e.putFloat(KEY_DIM, choice.dim);
        e.putFloat(KEY_BLUR, choice.blur);
        e.apply();
    }

    static File getPhotoFile(Context context) {
        return new File(context.getFilesDir(), PHOTO_FILENAME);
    }

    static void savePhotoFile(Context context, byte[] bytes) throws IOException {
        if (context == null || bytes == null || bytes.length == 0) return;
        File target = getPhotoFile(context);
        File temp = new File(target.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(bytes);
            out.flush();
        }
        if (!temp.renameTo(target)) {
            if (target.delete()) {
                temp.renameTo(target);
            }
        }
    }

    static void addListener(Listener listener) {
        if (listener != null && !LISTENERS.contains(listener)) {
            LISTENERS.add(listener);
        }
    }

    static void removeListener(Listener listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    static void notifyChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            fireListeners();
        } else {
            MAIN_HANDLER.post(WallpaperStore::fireListeners);
        }
    }

    private static void fireListeners() {
        for (Listener l : LISTENERS) {
            try {
                l.onWallpaperChanged();
            } catch (Exception ignored) {
                // Ignore listener exceptions
            }
        }
    }
}
