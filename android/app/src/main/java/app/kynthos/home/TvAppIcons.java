package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.Log;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The TV's app icons for the phone's "On the TV now" card (round 68): when another app comes to the front, its launcher
 * icon goes to the hub's thumbnail channel as kind {@code app}, ref = the package name (a 128 px JPEG under 40 KB; the
 * hub keeps only JPEG thumbnails). Once per package, and again when the app's version changes. What was sent is
 * remembered in the thumbnail prefs under its own key (so {@link TvThumbs#sync} never prunes it); the first time an
 * app shows after the TV starts, one cheap check asks the hub whether it still holds the icon (it forgets them when
 * it restarts). Off the main thread; failures are logged and dropped.
 */
final class TvAppIcons {
    static final String KIND = "app";
    static final int ICON_PX = 128;
    private static final String TAG = "TvAppIcons";
    private static final String PREFS = "kynthos_thumbs";
    private static final String KEY_APPS = "apps";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kynthos-tv-app-icons");
        t.setDaemon(true);
        return t;
    });
    /** Packages the hub was asked about since this process started. */
    private static final Set<String> VERIFIED = new HashSet<>();

    private TvAppIcons() {}

    /** True when this package's icon should be sent: never sent, or sent for another version of the app. Pure. */
    static boolean needsUpload(Map<String, String> sent, String pkg, String version) {
        return !version.equals(sent.get(pkg));
    }

    /** The package is one whose icon is worth sending: a plain name, not Kynthos itself, not the Android shell. */
    static boolean wanted(String pkg, String ownPkg) {
        return TvThumbs.validRef(pkg) && !pkg.equals(ownPkg) && !pkg.equals("android");
    }

    /** An app came to the front: send its icon if the hub does not have this version yet. Returns at once. */
    static void noteApp(Context c, String pkg) {
        Context app = c.getApplicationContext();
        if (pkg == null || !wanted(pkg, app.getPackageName())) return;
        try {
            WORKER.execute(() -> upload(app, pkg));
        } catch (RuntimeException ignored) {
            // shutting down
        }
    }

    private static void upload(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            String version = versionOf(pm.getPackageInfo(pkg, 0));
            Map<String, String> sent = load(c);
            KynthosConfig config = KynthosConfig.load(c);
            if (config == null) return;
            KynthosApi api = new KynthosApi(config);
            if (!needsUpload(sent, pkg, version)) {
                if (!VERIFIED.add(pkg) || api.tvThumbExists(KIND, pkg)) return;
            }
            byte[] jpeg = encode(pm.getApplicationIcon(pkg));
            if (jpeg == null) {
                Log.w(TAG, pkg + " icon could not be made small enough");
            } else {
                api.tvThumbPut(KIND, pkg, jpeg);
            }
            sent.put(pkg, version); // an icon that cannot be made is not retried until the app changes
            VERIFIED.add(pkg);
            save(c, sent);
        } catch (PackageManager.NameNotFoundException e) {
            // Gone already.
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, pkg + " icon not sent: " + e.getClass().getSimpleName());
        }
    }

    private static String versionOf(PackageInfo info) {
        long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        return code + ":" + (info.versionName == null ? "" : info.versionName);
    }

    /** The icon as a {@link #ICON_PX} square JPEG on the mini screen's dark ground, or null when no quality fits. */
    static byte[] encode(Drawable icon) {
        Bitmap bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bmp);
            canvas.drawColor(0xFF0F0F0F);
            icon.setBounds(0, 0, ICON_PX, ICON_PX);
            icon.draw(canvas);
            for (int q : TvThumbs.QUALITIES) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                if (!bmp.compress(Bitmap.CompressFormat.JPEG, q, out)) return null;
                if (out.size() <= TvThumbs.MAX_BYTES) return out.toByteArray();
            }
            return null;
        } finally {
            bmp.recycle();
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static Map<String, String> load(Context c) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            JsonElement e = JsonParser.parseString(prefs(c).getString(KEY_APPS, "{}"));
            if (!e.isJsonObject()) return out;
            for (Map.Entry<String, JsonElement> en : e.getAsJsonObject().entrySet()) {
                if (en.getValue().isJsonPrimitive()) out.put(en.getKey(), en.getValue().getAsString());
            }
        } catch (RuntimeException ex) {
            out.clear();
        }
        return out;
    }

    private static void save(Context c, Map<String, String> sent) {
        JsonObject o = new JsonObject();
        for (Map.Entry<String, String> e : sent.entrySet()) o.addProperty(e.getKey(), e.getValue());
        prefs(c).edit().putString(KEY_APPS, o.toString()).apply();
    }
}
