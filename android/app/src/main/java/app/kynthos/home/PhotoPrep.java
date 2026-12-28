package app.kynthos.home;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Turns a picked photo into a JPEG the PC will take (see {@link PhotoSize}); call off the UI thread. */
final class PhotoPrep {
    private PhotoPrep() {}

    /** The photo shrunk to 1920 px and compressed under the limit. Throws IOException with plain words if it cannot be read. */
    static byte[] prepare(ContentResolver cr, Uri uri) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IOException("Could not open that photo.");
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("That file is not a picture.");
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = PhotoSize.sampleSize(bounds.outWidth, bounds.outHeight, PhotoSize.MAX_EDGE);
        Bitmap decoded;
        try (InputStream in = cr.openInputStream(uri)) {
            decoded = in == null ? null : BitmapFactory.decodeStream(in, null, opts);
        }
        if (decoded == null) throw new IOException("Could not read that photo.");
        Bitmap upright = rotated(decoded, orientationDegrees(cr, uri));
        try {
            int edge = PhotoSize.MAX_EDGE;
            while (edge > 0) {
                int[] size = PhotoSize.scaledSize(upright.getWidth(), upright.getHeight(), edge);
                Bitmap scaled = size[0] == upright.getWidth() && size[1] == upright.getHeight()
                        ? upright : Bitmap.createScaledBitmap(upright, size[0], size[1], true);
                try {
                    for (int quality : PhotoSize.QUALITIES) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream(512 * 1024);
                        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out);
                        if (PhotoSize.fits(out.size())) return out.toByteArray();
                    }
                } finally {
                    if (scaled != upright) scaled.recycle();
                }
                edge = PhotoSize.shrinkEdge(edge);
            }
        } finally {
            upright.recycle();
        }
        throw new IOException("That photo is too big to send.");
    }

    private static int orientationDegrees(ContentResolver cr, Uri uri) {
        if (android.os.Build.VERSION.SDK_INT < 24) return 0;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) return 0;
            int o = new android.media.ExifInterface(in).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL);
            switch (o) {
                case android.media.ExifInterface.ORIENTATION_ROTATE_90: return 90;
                case android.media.ExifInterface.ORIENTATION_ROTATE_180: return 180;
                case android.media.ExifInterface.ORIENTATION_ROTATE_270: return 270;
                default: return 0;
            }
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    private static Bitmap rotated(Bitmap src, int degrees) {
        if (degrees == 0) return src;
        Matrix m = new Matrix();
        m.postRotate(degrees);
        Bitmap out = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
        if (out != src) src.recycle();
        return out;
    }
}
