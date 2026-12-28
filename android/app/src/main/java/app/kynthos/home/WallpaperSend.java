package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.function.Consumer;

/**
 * Sends wallpaper changes from the phone to the TV through the PC event channel
 * (round 45, section 2): colour wash palettes, game art, or photos uploaded
 * through the TV photo route and applied as the TV background.
 */
final class WallpaperSend {
    static final int MAX_PHOTO_WIDTH = 1920;
    static final int MAX_PHOTO_HEIGHT = 1080;
    static final int MAX_JPEG_BYTES = 300 * 1024; // 300 KB

    private WallpaperSend() {}

    /** Applies colour wash (fixed palette or null for random) to the TV. */
    static void sendWash(Activity activity, String palette, float dim, float blur,
                         Runnable onOk, Consumer<String> onFail) {
        String data = TvEvent.wallpaperSetData(WallpaperStore.TYPE_WASH, palette, dim, blur);
        TvEvents.send(activity, TvEvent.WALLPAPER_SET, data, onOk, onFail);
    }

    /** Applies the last played game's hero art to the TV. */
    static void sendGameArt(Activity activity, float dim, Runnable onOk, Consumer<String> onFail) {
        String data = TvEvent.wallpaperSetData(WallpaperStore.TYPE_GAME, null, dim, WallpaperStore.DEFAULT_BLUR);
        TvEvents.send(activity, TvEvent.WALLPAPER_SET, data, onOk, onFail);
    }

    /** Applies the Kynthos landscape to the TV. */
    static void sendMountain(Activity activity, float dim, Runnable onOk, Consumer<String> onFail) {
        String data = TvEvent.wallpaperSetData(WallpaperStore.TYPE_MOUNTAIN, null, dim, WallpaperStore.DEFAULT_BLUR);
        TvEvents.send(activity, TvEvent.WALLPAPER_SET, data, onOk, onFail);
    }

    /** Uploads a photo to /tv/photo and sends wallpaper.set with the resulting photo ID. */
    static void sendPhoto(Activity activity, byte[] jpegBytes, float dim, float blur,
                          Runnable onOk, Consumer<String> onFail) {
        if (jpegBytes == null || jpegBytes.length == 0) {
            if (onFail != null) onFail.accept("No photo to send.");
            return;
        }
        KynthosApi api = TvEvents.api(activity);
        KynthosTasks.runQuietWith(activity, () -> {
            long id = api.tvPhoto(jpegBytes, "image/jpeg");
            api.tvEvent(TvEvent.WALLPAPER_SET, TvEvent.wallpaperSetPhotoData(id, dim, blur));
            return Boolean.TRUE;
        }, done -> {
            if (onOk != null) onOk.run();
        }, e -> {
            if (onFail != null) onFail.accept(TvEvents.problem(e));
        });
    }

    /**
     * Decodes and scales an image URI into a 16:9 center-cropped JPEG of at most
     * 1920x1080 and about 300 KB max.
     */
    static byte[] preparePhotoFromUri(Context context, Uri uri) {
        if (context == null || uri == null) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = WallpaperLogic.calculateSampleSize(bounds.outWidth, bounds.outHeight, MAX_PHOTO_WIDTH, MAX_PHOTO_HEIGHT);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;

            Bitmap decoded;
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                decoded = BitmapFactory.decodeStream(in, null, opts);
            }
            if (decoded == null) return null;

            byte[] jpeg = preparePhotoJpeg(decoded);
            decoded.recycle();
            return jpeg;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /**
     * Center-crops a bitmap to 16:9, scales to max 1920x1080, and compresses to JPEG
     * under 300 KB.
     */
    static byte[] preparePhotoJpeg(Bitmap source) {
        if (source == null) return null;
        int[] crop = WallpaperLogic.calculateCenterCrop(source.getWidth(), source.getHeight(), 16f / 9f);
        Bitmap cropped = Bitmap.createBitmap(source, crop[0], crop[1], crop[2], crop[3]);
        Bitmap scaled;
        if (cropped.getWidth() > MAX_PHOTO_WIDTH || cropped.getHeight() > MAX_PHOTO_HEIGHT) {
            scaled = Bitmap.createScaledBitmap(cropped, MAX_PHOTO_WIDTH, MAX_PHOTO_HEIGHT, true);
            if (scaled != cropped) cropped.recycle();
        } else {
            scaled = cropped;
        }

        int quality = 85;
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos);
        while (baos.size() > MAX_JPEG_BYTES && quality > 25) {
            quality -= 10;
            baos.reset();
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos);
        }
        if (scaled != source) scaled.recycle();
        return baos.toByteArray();
    }
}
