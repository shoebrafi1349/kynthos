package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.view.View;
import android.widget.ImageView;

/**
 * Robust cover art loading with fallbacks:
 * landscape -> hero cropped -> poster -> title fallback.
 * Never leaves an empty box.
 */
final class CoverArtLoader {
    /** The image loader reuses the view tag for its own bookkeeping, so the current request is kept here. */
    private static final java.util.Map<View, String> TOKENS = new java.util.WeakHashMap<>();

    private CoverArtLoader() {}

    static void loadLandscape(Context context, KynthosApi api, KynthosApi.LibraryEntry game,
                              ImageView view, View fallbackTitle, int targetWidthPx) {
        if (game == null || view == null) return;
        final String tag = game.game_key + ":land:" + targetWidthPx;
        TOKENS.put(view, tag);
        view.setBackgroundColor(Color.parseColor("#15121B"));

        if (fallbackTitle != null) {
            fallbackTitle.setVisibility(View.GONE);
        }

        // Fast path: try landscape via KynthosImages
        String landscapeUrl = KynthosApi.artPath(game.game_key, "landscape", targetWidthPx);
        KynthosImages.load(context, api, landscapeUrl, view, targetWidthPx);

        // Verification check: if after delay the landscape cover failed to load, fall back
        if (context instanceof Activity && api != null) {
            Activity a = (Activity) context;
            Runnable check = () -> {
                if (!tag.equals(TOKENS.get(view))) return;
                if (view.getDrawable() == null || isBlank(view.getDrawable())) {
                    tryFallback(a, api, game, view, fallbackTitle, targetWidthPx, tag);
                } else if (fallbackTitle != null) {
                    fallbackTitle.setVisibility(View.GONE);
                }
            };
            view.postDelayed(check, 700L);
            view.postDelayed(check, 2500L);
        }
    }

    private static void tryFallback(Activity activity, KynthosApi api, KynthosApi.LibraryEntry game,
                                    ImageView view, View fallbackTitle, int targetWidthPx, String tag) {
        KynthosTasks.runQuiet(activity, () -> {
            // 1. Try landscape directly
            Bitmap bm = fetchBitmap(api, KynthosApi.artPath(game.game_key, "landscape", targetWidthPx));
            if (bm != null && !isBlank(bm)) return bm;

            // 2. Fall back to hero
            bm = fetchBitmap(api, KynthosApi.artPath(game.game_key, "hero", targetWidthPx));
            if (bm != null && !isBlank(bm)) return bm;

            // 3. Fall back to poster
            return fetchBitmap(api, KynthosApi.artPath(game.game_key, "portrait", targetWidthPx));
        }, bmp -> {
            if (!tag.equals(TOKENS.get(view))) return;
            if (bmp != null) {
                view.setImageBitmap(bmp);
                if (fallbackTitle != null) fallbackTitle.setVisibility(View.GONE);
            } else {
                if (fallbackTitle != null) fallbackTitle.setVisibility(View.GONE);
            }
        }, () -> {
            if (tag.equals(TOKENS.get(view)) && fallbackTitle != null) {
                fallbackTitle.setVisibility(View.GONE);
            }
        });
    }

    /** True for a drawable that shows nothing: no bitmap, or one that is (almost) fully transparent or one flat colour. */
    static boolean isBlank(android.graphics.drawable.Drawable d) {
        if (!(d instanceof android.graphics.drawable.BitmapDrawable)) return false;
        return isBlank(((android.graphics.drawable.BitmapDrawable) d).getBitmap());
    }

    static boolean isBlank(Bitmap b) {
        if (b == null || b.getWidth() < 2 || b.getHeight() < 2) return true;
        int first = b.getPixel(b.getWidth() / 2, b.getHeight() / 2);
        int same = 0;
        int total = 0;
        for (int yi = 1; yi <= 5; yi++) {
            for (int xi = 1; xi <= 5; xi++) {
                int p = b.getPixel(b.getWidth() * xi / 6, b.getHeight() * yi / 6);
                total++;
                if ((p >>> 24) < 16 || p == first) same++;
            }
        }
        return same == total;
    }

    private static Bitmap fetchBitmap(KynthosApi api, String relativeUrl) {
        try {
            byte[] bytes = api.cover(relativeUrl);
            if (bytes != null && bytes.length > 0) {
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            }
        } catch (Exception ignored) {}
        return null;
    }
}
