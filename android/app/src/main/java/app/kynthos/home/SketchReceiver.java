package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * Takes the phone's strokes (round 29): draws them OFF SCREEN into one 960x540 picture, tells whoever
 * is watching (SketchStore.publishLive, about 5 times a second) and keeps the picture on the TV:
 * {@link SketchLogic#QUIET_SAVE_MS} after the last stroke, on board.close and before board.clear it
 * is saved with SketchStore.save. Nothing is ever put on the TV's screen from here. Main thread only.
 *
 * Memory: a transparent stroke layer and one finished picture (about 2 MB each, SketchStore's size).
 * The finished picture is handed to listeners as it is and is never recycled here, so a view still
 * showing it cannot crash; the next picture simply draws into it again.
 */
final class SketchReceiver {
    private static final String TAG = "KynthosSketch";
    private static final int PAGE_COLOR = 0xFFF6F1F8;
    private static final int VEIL_COLOR = 0x94070609;

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Paint plain = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint veil = new Paint();
    private final Rect src = new Rect();
    private final Rect dst = new Rect();

    private Bitmap layer;
    private Bitmap picture;
    private StrokePainter painter;
    private Bitmap backdrop;
    private boolean dirty;
    private boolean drawing;
    private long lastStrokeAt = -1;
    private long lastPublishAt = -1;

    /** The save time of the drawing in progress (its file name); 0 until its first save, reset by board.clear. */
    private long drawingStamp;
    /** PNG compression is slow on this TV: it runs here, never on the service's main thread that also gets the Home key. */
    private final java.util.concurrent.ExecutorService saver = java.util.concurrent.Executors.newSingleThreadExecutor();

    private void saveInBackground(Bitmap copy, long stamp) {
        if (copy == null) return;
        saver.execute(() -> {
            if (SketchStore.save(context, copy, stamp) == null) Log.w(TAG, "saving the drawing failed");
            copy.recycle();
        });
    }

    private final Runnable saveRun = this::finish;
    private final Runnable trailing = () -> {
        if (drawing) publishNow(true);
    };

    SketchReceiver(Context context) {
        this.context = context.getApplicationContext();
        veil.setColor(VEIL_COLOR);
    }

    /** One stroke batch: draw it, publish (throttled), and arm the save for after the phone pauses. */
    void onStroke(TvEventsLogic.Stroke s) {
        if (s == null || !ensureBitmaps()) return;
        painter.draw(s);
        dirty = true;
        drawing = true;
        long now = SystemClock.uptimeMillis();
        lastStrokeAt = now;
        handler.removeCallbacks(trailing);
        if (SketchLogic.publishDue(lastPublishAt, now)) {
            publishNow(true);
        } else {
            handler.postDelayed(trailing, SketchLogic.publishWaitMs(lastPublishAt, now));
        }
        handler.removeCallbacks(saveRun);
        handler.postDelayed(saveRun, SketchLogic.saveWaitMs(lastStrokeAt, now));
    }

    /** board.close, or the pause after the last stroke: save the picture and tell watchers it stopped. Hides nothing. */
    void finish() {
        handler.removeCallbacks(saveRun);
        handler.removeCallbacks(trailing);
        if (!dirty && !drawing) return;
        if (dirty && picture != null) {
            compose();
            // One file per drawing: later pauses overwrite it (same name) until board.clear starts a new one,
            // so a single drawing never pushes the person's older pictures out of the kept three.
            if (drawingStamp == 0) drawingStamp = System.currentTimeMillis();
            saveInBackground(picture.copy(Bitmap.Config.ARGB_8888, false), drawingStamp);
            dirty = false;
        }
        drawing = false;
        if (picture != null) SketchStore.publishLive(picture, false);
    }

    /** board.clear: the picture so far is kept, then a new empty one starts. The card keeps the old picture until a stroke arrives. */
    void clear() {
        finish();
        drawingStamp = 0;
        if (layer != null) layer.eraseColor(0);
        if (painter != null) painter.reset();
    }

    /** The art behind the strokes (centre-cropped, dimmed), or null for a plain picture. This receiver owns it from now on. */
    void setBackdrop(Bitmap art) {
        Bitmap old = backdrop;
        backdrop = art;
        if (old != null && old != art) old.recycle();
        if (drawing && picture != null) publishNow(true);
    }

    /** The service is stopping: keep what was drawn, let go of the working layers. */
    void release() {
        finish();
        saver.shutdown(); // lets a save already queued finish, takes no more
        handler.removeCallbacksAndMessages(null);
        setBackdrop(null);
        if (layer != null) layer.recycle();
        layer = null;
        picture = null; // not recycled: a view may still show it
        painter = null;
    }

    private boolean ensureBitmaps() {
        if (layer != null && picture != null) return true;
        try {
            layer = Bitmap.createBitmap(SketchStore.WIDTH, SketchStore.HEIGHT, Bitmap.Config.ARGB_8888);
            picture = Bitmap.createBitmap(SketchStore.WIDTH, SketchStore.HEIGHT, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            Log.w(TAG, "no memory for the drawing");
            layer = null;
            picture = null;
            return false;
        }
        painter = new StrokePainter(new Canvas(layer), SketchStore.WIDTH, SketchStore.HEIGHT);
        return true;
    }

    private void publishNow(boolean live) {
        if (picture == null) return;
        compose();
        lastPublishAt = SystemClock.uptimeMillis();
        SketchStore.publishLive(picture, live);
    }

    /** Page colour, the dimmed backdrop if any, then the strokes. */
    private void compose() {
        Canvas c = new Canvas(picture);
        c.drawColor(PAGE_COLOR);
        int w = SketchStore.WIDTH;
        int h = SketchStore.HEIGHT;
        Bitmap bg = backdrop;
        if (bg != null && !bg.isRecycled()) {
            float scale = Math.max(w / (float) bg.getWidth(), h / (float) bg.getHeight());
            int sw = Math.round(w / scale);
            int sh = Math.round(h / scale);
            int sx = (bg.getWidth() - sw) / 2;
            int sy = (bg.getHeight() - sh) / 2;
            src.set(sx, sy, sx + sw, sy + sh);
            dst.set(0, 0, w, h);
            c.drawBitmap(bg, src, dst, plain);
            c.drawRect(0, 0, w, h, veil);
        }
        c.drawBitmap(layer, 0, 0, plain);
    }
}
