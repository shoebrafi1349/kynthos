package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import com.google.gson.JsonObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.Consumer;

/**
 * "Add from this phone" in the Wall Studio (round 67): the Android photo picker, then the same upload the old wall
 * editor used (shrunk JPEG, to the PC, then {@code wall.album.add}). The
 * TV downloads it into its album and shares the new ref; the Studio picks the ref up and places it in the widget.
 */
final class StudioPhoto {
    static final int PICK_REQUEST = 67;
    private static final int PHOTO_EDGE_PX = 1600;
    private static final int PHOTO_QUALITY = 85;

    private StudioPhoto() {}

    /** Opens the system photo picker (no storage permission needed on Android 13 and later). */
    static void pick(Activity a) {
        Intent i;
        if (Build.VERSION.SDK_INT >= 33) {
            i = new Intent(MediaStore.ACTION_PICK_IMAGES);
        } else {
            i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
        }
        a.startActivityForResult(i, PICK_REQUEST);
    }

    /** This phone's name, as the album and the notes show who added them. */
    static String me() {
        String model = Build.MODEL == null ? "" : Build.MODEL;
        return model.isEmpty() ? KynthosWall.DEFAULT_BY : model;
    }

    /** Shrinks and uploads; {@code ok} runs once the hub took it, {@code failed} gets plain words. UI thread callbacks. */
    static void upload(Activity a, Uri uri, Runnable ok, Consumer<String> failed) {
        KynthosApi api = TvEvents.api(a);
        String by = KynthosWall.name(me());
        KynthosTasks.runQuietWith(a, () -> {
            byte[] jpeg = shrink(a, uri);
            long id = api.tvPhoto(jpeg, "image/jpeg");
            JsonObject d = new JsonObject();
            d.addProperty("photoId", id);
            d.addProperty("by", by);
            api.tvEvent("wall.album.add", d.toString());
            return Boolean.TRUE;
        }, done -> ok.run(), e -> failed.accept(TvEvents.problem(e)));
    }

    private static byte[] shrink(Activity a, Uri uri) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = a.getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PHOTO_EDGE_PX) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap bmp;
        try (InputStream in = a.getContentResolver().openInputStream(uri)) {
            bmp = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bmp == null) throw new IOException("That picture could not be read");
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, PHOTO_QUALITY, out);
            return out.toByteArray();
        } finally {
            bmp.recycle();
        }
    }
}
