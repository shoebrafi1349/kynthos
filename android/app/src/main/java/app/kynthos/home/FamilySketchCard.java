package app.kynthos.home;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * The Family home's one sketch (round 53): a single tilted 16:9 card on the right with the
 * newest drawing the phone sent (or picked again from its history). No caption, no timer text. It shows only
 * while the phone's setting allows ({@link SketchVisibility}), and always while the phone is drawing Live.
 * Display only: never focusable.
 */
final class FamilySketchCard {
    static final float WIDTH = 30.8f;
    private static final float TILT = 2.5f;

    private final Activity a;
    private final TvUi ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SketchStore.Live live = (bitmap, drawing) -> main.post(() -> onLive(bitmap, drawing));
    private final Runnable recheck = this::refreshShown;

    private FrameLayout frame;
    private ImageView image;
    private Bitmap shown;
    private boolean hasPicture;
    private boolean drawingLive;
    private boolean running;
    private boolean aside;
    private Runnable onShownChanged;

    FamilySketchCard(Activity a, TvUi ui) {
        this.a = a;
        this.ui = ui;
    }

    View build() {
        frame = new FrameLayout(a);
        frame.setFocusable(false);
        frame.setClipChildren(false);
        FrameLayout card = new FrameLayout(a);
        card.setRotation(TILT);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(TvUi.SURFACE);
        bg.setCornerRadius(ui.cq(1.3f));
        bg.setStroke(Math.max(1, ui.cq(0.12f)), Color.argb(51, 255, 255, 255));
        card.setBackground(bg);
        card.setClipToOutline(true);
        card.setElevation(ui.cq(1.6f));
        image = new ImageView(a);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        card.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        int w = ui.cq(WIDTH);
        frame.addView(card, new FrameLayout.LayoutParams(w, Math.round(w * 9f / 16f)));
        frame.setVisibility(View.GONE);
        return frame;
    }

    int widthPx() {
        return ui.cq(WIDTH);
    }

    int heightPx() {
        return Math.round(ui.cq(WIDTH) * 9f / 16f);
    }

    void setOnShownChanged(Runnable r) {
        onShownChanged = r;
    }

    void start() {
        if (running) return;
        running = true;
        SketchStore.setLive(live);
        SketchVisibility.setListener(recheck);
        reload();
    }

    void stop() {
        running = false;
        SketchStore.clearLive(live);
        SketchVisibility.clearListener(recheck);
        main.removeCallbacks(recheck);
        drawingLive = false;
        release();
    }

    /** True while the card is up (the home steps it aside when a lower row is focused). */
    boolean isShown() {
        return frame != null && frame.getVisibility() == View.VISIBLE;
    }

    /** The top part of the home steps aside (a lower row is focused): the card fades with it. */
    void setAside(boolean on) {
        aside = on;
    }

    private void reload() {
        KynthosTasks.runQuiet(a, () -> SketchStore.last(a), b -> {
            if (!running) {
                if (b != null) b.recycle();
                return;
            }
            setPicture(b);
            refreshShown();
        }, null);
    }

    private void setPicture(Bitmap b) {
        release();
        shown = b;
        hasPicture = b != null;
        image.setImageBitmap(b);
    }

    private void release() {
        if (image != null) image.setImageDrawable(null);
        if (shown != null && !shown.isRecycled()) shown.recycle();
        shown = null;
    }

    private void onLive(Bitmap pictureSoFar, boolean drawing) {
        if (!running) return;
        drawingLive = drawing;
        if (drawing && pictureSoFar != null && !pictureSoFar.isRecycled()) {
            // The receiver's own picture: shown as it is, never recycled here (SketchReceiver keeps it).
            if (shown != null && !shown.isRecycled()) shown.recycle();
            shown = null;
            image.setImageBitmap(pictureSoFar);
            hasPicture = true;
        }
        if (!drawing) reload(); // the finished drawing is now the newest saved one
        refreshShown();
    }

    /** Shows or hides the card by the phone's setting, and plans the next check for when the timer ends. */
    void refreshShown() {
        if (frame == null) return;
        main.removeCallbacks(recheck);
        long now = System.currentTimeMillis();
        SketchShow setting = SketchVisibility.load(a);
        boolean on = hasPicture && (drawingLive || setting.showsAt(now));
        boolean was = isShown();
        frame.setVisibility(on ? View.VISIBLE : View.GONE);
        frame.setAlpha(aside ? 0f : 1f);
        long next = setting.nextChangeAfter(now);
        if (running && next > now) main.postDelayed(recheck, Math.min(next - now + 500, 6 * 60 * 60_000L));
        if (was != on && onShownChanged != null) onShownChanged.run();
    }
}
