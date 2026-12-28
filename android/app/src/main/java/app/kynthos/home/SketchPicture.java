package app.kynthos.home;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;

/** "Show a picture" (round 57): a phone's photo becomes the newest sketch as it is, kept whole on the sketch card's 16:9 canvas. */
final class SketchPicture {
    private SketchPicture() {}

    /** Where the picture sits on a canvas of the given size: as large as fits, centred, nothing cut off. */
    static Rect fit(int picW, int picH, int canvasW, int canvasH) {
        if (picW <= 0 || picH <= 0 || canvasW <= 0 || canvasH <= 0) return new Rect(0, 0, canvasW, canvasH);
        float scale = Math.min((float) canvasW / picW, (float) canvasH / picH);
        int w = Math.max(1, Math.round(picW * scale));
        int h = Math.max(1, Math.round(picH * scale));
        int left = (canvasW - w) / 2;
        int top = (canvasH - h) / 2;
        return new Rect(left, top, left + w, top + h);
    }

    /** Draws the photo's bytes onto the sketch canvas; null when the bytes are not a picture. */
    static Bitmap compose(byte[] bytes) {
        Bitmap photo = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (photo == null) return null;
        Bitmap out = Bitmap.createBitmap(SketchStore.WIDTH, SketchStore.HEIGHT, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(Color.parseColor("#0B0A0F"));
        canvas.drawBitmap(photo, null, fit(photo.getWidth(), photo.getHeight(), out.getWidth(), out.getHeight()), null);
        photo.recycle();
        return out;
    }
}