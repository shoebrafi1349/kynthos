package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The photo slideshow on the TV: one picture at a time, black behind, a small counter and key hints.
 * Only the picture showing and the next one are kept decoded (RGB_565, shrunk to fit 1920x1080), because
 * the TV has about 680 MB free; everything else is recycled as the viewer pages. Pictures are fetched
 * one at a time on a single thread, only as they are about to be needed.
 */
final class TvPhotos extends FrameLayout {
    /** Where the pictures come from: the PC's event channel, or the TV's own saved copies of relay photos. */
    interface Source {
        /** The bytes of one picture, or null when it is gone. */
        byte[] photo(long id) throws java.io.IOException;
    }

    private static final String TAG = "TvPhotos";
    private static final int MAX_W = 1920;
    private static final int MAX_H = 1080;

    private final List<Long> ids;
    private final Source api;
    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kynthos-tv-photos");
        t.setDaemon(true);
        return t;
    });
    /** Decoded pictures by position: at most the one showing and the next. */
    private final Map<Integer, Bitmap> held = new HashMap<>();
    /** Positions being fetched or fetched without a result (gone), so they are not asked for again. */
    private final Map<Integer, Boolean> asked = new HashMap<>();
    private final ImageView image;
    private final TextView counter;
    private final TextView note;
    private int index;
    private boolean closed;

    TvPhotos(Context context, List<Long> ids, Source api, float scale) {
        super(context);
        this.ids = ids;
        this.api = api;
        TvUi.applyLook(KynthosLook.load(context));
        setBackgroundColor(TvUi.PAGE);
        image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        addView(image, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        note = label(context, scale, 30, TvUi.TEXT);
        addView(note, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        counter = label(context, scale, 24, (TvUi.TEXT & 0x00FFFFFF) | (0xCC << 24));
        counter.setPadding(px(scale, 28), px(scale, 10), px(scale, 28), px(scale, 10));
        counter.setBackgroundColor((TvUi.SURFACE & 0x00FFFFFF) | (0xB8 << 24));
        LayoutParams cp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cp.bottomMargin = px(scale, 36);
        addView(counter, cp);
        show();
    }

    private static TextView label(Context c, float scale, int sizeAt1080, int color) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeAt1080 * scale);
        t.setTextColor(color);
        t.setTypeface(Fonts.typeface(c, Fonts.load(c).family("body"), true));
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private static int px(float scale, int at1080) {
        return Math.round(at1080 * scale);
    }

    /** Moves by {@code step} pictures, stopping at the first and last. */
    void page(int step) {
        int next = Math.max(0, Math.min(ids.size() - 1, index + step));
        if (next == index) return;
        index = next;
        show();
    }

    private void show() {
        String hint = ids.size() > 1 ? "  ·  OK next  ·  Back close" : "  ·  Back close";
        counter.setText((index + 1) + " of " + ids.size() + hint);
        Bitmap b = held.get(index);
        image.setImageBitmap(b);
        note.setText(b == null ? (Boolean.TRUE.equals(asked.get(index)) ? "" : "Loading the picture") : "");
        // Keep only this picture and the next.
        for (Integer k : new java.util.ArrayList<>(held.keySet())) {
            if (k != index && k != index + 1) {
                Bitmap old = held.remove(k);
                asked.remove(k);
                if (old != null && old != b) old.recycle();
            }
        }
        fetch(index);
        fetch(index + 1);
    }

    private void fetch(int pos) {
        if (pos < 0 || pos >= ids.size() || held.containsKey(pos) || asked.containsKey(pos) || closed) return;
        asked.put(pos, Boolean.FALSE);
        final long id = ids.get(pos);
        loader.execute(() -> {
            Bitmap bmp = null;
            try {
                byte[] bytes = closed ? null : api.photo(id);
                if (bytes != null) bmp = decode(bytes);
            } catch (Exception | OutOfMemoryError e) {
                Log.w(TAG, "photo failed: " + e.getClass().getSimpleName());
            }
            final Bitmap result = bmp;
            post(() -> arrived(pos, result));
        });
    }

    private void arrived(int pos, Bitmap bmp) {
        if (closed || (pos != index && pos != index + 1)) {
            // Paged on while it loaded, or closed: drop it, and let a later visit ask again.
            if (bmp != null) bmp.recycle();
            asked.remove(pos);
            return;
        }
        if (bmp == null) {
            asked.put(pos, Boolean.TRUE);
            if (pos == index) note.setText("This picture is no longer available");
            return;
        }
        held.put(pos, bmp);
        if (pos == index) {
            image.setImageBitmap(bmp);
            note.setText("");
        }
    }

    private static Bitmap decode(byte[] bytes) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        o.inJustDecodeBounds = false;
        o.inSampleSize = TvEventsLogic.sampleSize(o.outWidth, o.outHeight, MAX_W, MAX_H);
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
    }

    /** Stops fetching and frees the pictures. Call after the view is removed from the window. */
    void release() {
        closed = true;
        loader.shutdownNow();
        image.setImageBitmap(null);
        for (Bitmap b : held.values()) b.recycle();
        held.clear();
    }
}
