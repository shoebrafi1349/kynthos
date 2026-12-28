package app.kynthos.home;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The screensaver (round 29, round 58, round 65): the system starts it when the TV has been idle for the time set in
 * Android's Screensaver settings. What it draws is the wall layout the phone's Wall Studio edits
 * ({@link LayoutView}), or the phone's live preview of one, dimmed by the Dim setting (and darker at night). While
 * the phone is drawing, the board takes over the screen and the layout comes back about 5 s after the pen lifts. The
 * music rule (switch to the Music look, keep the wall, or add the player) is applied in {@link KynthosLayout#forMusic}.
 * Hosted by KynthosDreamService (the system saver) and by SaverPreviewActivity ("Preview on the TV", which the system
 * cannot start without privileges).
 */
final class SaverScene extends ContextWrapper {
    private static final float DIM = 0.5f;
    /** How long the live drawing stays after the pen lifts. */
    private static final long LIVE_HOLD_MS = 5_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean running;
    /** A preview never turns the TV off. */
    boolean previewOnly;
    private float unit;
    private int screenW;
    private int screenH;

    /** What the phone chose (kept with the Family wall on the TV) and the wall itself. */
    private ScreensaverSettings cfg = ScreensaverSettings.defaults();
    private KynthosWall wall = KynthosWall.empty();

    private FrameLayout root;
    private LayoutView layoutView;
    private View dimView;
    private FrameLayout liveLayer;
    private ImageView liveImage;
    private TextView miniClock;
    private TextView drawingLabel;
    private boolean live;
    private final List<ObjectAnimator> loops = new ArrayList<>();
    private final List<ObjectAnimator> pendingLoops = new ArrayList<>();

    private final MediaListener.Store.Listener musicListener = () -> {
        if (running) applyLayout();
    };
    private final Runnable layoutRefresh = () -> {
        if (running) applyLayout();
    };
    private final Runnable turnTvOff = () -> {
        if (running) HomeKeyService.sleepScreenNow();
    };
    private final Runnable minuteTick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            miniClock.setText(KynthosClock.now());
            handler.postDelayed(this, 20_000L);
        }
    };
    /** Ours alone, so stopping the dream never clears a listener the launcher's Sketchpad row registered meanwhile. */
    private final SketchStore.Live liveListener = (bitmap, drawing) -> handler.post(() -> onLive(bitmap, drawing));
    private final Runnable backToLayout = new Runnable() {
        @Override
        public void run() {
            if (!running || !live) return;
            live = false;
            liveLayer.animate().alpha(0f).setDuration(500).withEndAction(() -> {
                liveLayer.setVisibility(View.GONE);
                liveImage.setImageDrawable(null);
            }).start();
            layoutView.animate().alpha(1f).setDuration(700).start();
        }
    };

    SaverScene(Context base) {
        super(base);
    }

    /** Builds the views once; the host (the dream or the preview activity) shows the returned root. */
    View attach() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        screenW = Math.max(m.widthPixels, m.heightPixels);
        screenH = Math.min(m.widthPixels, m.heightPixels);
        unit = screenW / 100f;
        KynthosClock.follow(this);
        buildViews();
        return root;
    }

    void start() {
        running = true;
        SketchStore.setLive(liveListener);
        Fonts.enableForTv(this);
        wall = WallStore.load(this);
        cfg = wall.settings;
        MediaListener.Store.add(musicListener);
        WallStore.setListener(layoutRefresh);
        if (!previewOnly && cfg.turnOffAfterMs() > 0) handler.postDelayed(turnTvOff, cfg.turnOffAfterMs());
        layoutView.start();
        applyLayout();
        startLoops();
        miniClock.setText(KynthosClock.now());
        handler.postDelayed(minuteTick, 20_000L);
    }

    void stop() {
        if (!running) return;
        running = false;
        MediaListener.Store.remove(musicListener);
        WallStore.clearListener(layoutRefresh);
        SketchStore.clearLive(liveListener);
        handler.removeCallbacksAndMessages(null);
        layoutView.release();
        for (ObjectAnimator a : loops) a.cancel();
        loops.clear();
        if (liveImage != null) liveImage.setImageDrawable(null);
        live = false;
    }

    /** Reads the wall and draws its layout (or the phone's live preview of one), with the music rule and the dim. */
    private void applyLayout() {
        wall = WallStore.load(this);
        cfg = wall.settings;
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        dimView.setBackgroundColor(Color.argb(Math.round(255 * cfg.dimAtHour(hour) / 100f), 0, 0, 0));
        MediaListener.Snapshot snap = MediaListener.Store.current();
        boolean playing = snap != null && snap.playing && snap.title != null;
        KynthosLayout l = KynthosLayout.forMusic(LayoutPreview.effective(wall, System.currentTimeMillis()), cfg.music, playing);
        layoutView.show(l, wall, cfg.everySec * 1000L);
    }

    // ---------------------------------------------------------------- Views

    private int cq(float percent) {
        return Math.round(percent * unit);
    }

    private TextView text(String s, float sizeCq, int color, KynthosUi.Weight weight) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeCq * unit);
        t.setTextColor(color);
        t.setTypeface(KynthosUi.font(this, weight));
        t.setIncludeFontPadding(false);
        t.setMaxLines(1);
        t.setShadowLayer(unit * 0.5f, 0, unit * 0.1f, 0xB3000000);
        return t;
    }

    private FrameLayout.LayoutParams box(float leftCq, float topCq, float wCq, float hCq) {
        return TvUi.at(cq(leftCq), cq(topCq), wCq < 0 ? ViewGroup.LayoutParams.WRAP_CONTENT : cq(wCq),
                hCq < 0 ? ViewGroup.LayoutParams.WRAP_CONTENT : cq(hCq));
    }

    private void buildViews() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#050407"));
        layoutView = new LayoutView(this);
        root.addView(layoutView, new FrameLayout.LayoutParams(-1, -1));
        dimView = new View(this);
        dimView.setBackgroundColor(Color.argb(Math.round(255 * DIM), 0, 0, 0));
        root.addView(dimView, new FrameLayout.LayoutParams(-1, -1));
        buildLiveLayer();

        TextView hint = text("Any key wakes the TV", 1.25f, 0x8CF3F1F6, KynthosUi.Weight.MONO);
        hint.setLetterSpacing(0.1f);
        hint.setShadowLayer(0, 0, 0, 0);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hp.bottomMargin = cq(2.6f);
        root.addView(hint, hp);
    }

    private void buildLiveLayer() {
        liveLayer = new FrameLayout(this);
        liveLayer.setAlpha(0f);
        liveLayer.setVisibility(View.GONE);
        float w = 56f;
        float h = 31.5f;
        float left = (100f - w) / 2f;
        float top = (100f * screenH / screenW - h) / 2f;
        FrameLayout board = new FrameLayout(this);
        board.setBackground(glass(1.6f));
        board.setElevation(cq(1.2f));
        liveImage = new ImageView(this);
        liveImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        clipRound(liveImage, 1.6f);
        board.addView(liveImage, new FrameLayout.LayoutParams(-1, -1));
        View tip = new View(this);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(Color.WHITE);
        dot.setStroke(cq(0.25f), TvUi.ACCENT);
        tip.setBackground(dot);
        board.addView(tip, box(w * 0.53f, h * 0.57f, 1.4f, 1.4f));
        liveLayer.addView(board, box(left, top, w, h));
        pulse(tip);

        liveLayer.addView(drawingBadge(), box(5f, 3f, -1, -1));
        miniClock = text("", 3f, TvUi.TEXT, KynthosUi.Weight.REGULAR);
        miniClock.setGravity(Gravity.END);
        liveLayer.addView(miniClock, box(100f - 5f - 20f, 2.6f, 20f, 3.6f));
        root.addView(liveLayer, new FrameLayout.LayoutParams(-1, -1));
    }

    /** The "<name> is drawing" pill: a pulsing red dot and the words. */
    private View drawingBadge() {
        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(cq(1.8f), cq(0.7f), cq(1.8f), cq(0.7f));
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(cq(4f));
        pill.setColor(0xB3100C14);
        pill.setStroke(1, 0x33FFFFFF);
        row.setBackground(pill);
        View rec = new View(this);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(TvUi.ACCENT);
        rec.setBackground(d);
        android.widget.LinearLayout.LayoutParams rp = new android.widget.LinearLayout.LayoutParams(cq(1f), cq(1f));
        rp.rightMargin = cq(0.9f);
        row.addView(rec, rp);
        drawingLabel = text(SketchStore.drawingText(), 1.7f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        TextView t = drawingLabel;
        t.setShadowLayer(0, 0, 0, 0);
        row.addView(t);
        pulse(rec);
        return row;
    }

    private GradientDrawable glass(float radiusCq) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(cq(radiusCq));
        g.setColor(0xBD120E18);
        g.setStroke(Math.max(1, cq(0.1f)), 0x2EFFFFFF);
        return g;
    }

    private void clipRound(View v, float radiusCq) {
        v.setClipToOutline(true);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cq(radiusCq));
            }
        });
    }

    /** A looping alpha pulse (the pen tip and the red dot); it starts when the dream does. */
    private void pulse(View v) {
        ObjectAnimator a = ObjectAnimator.ofFloat(v, View.ALPHA, 1f, 0.3f);
        a.setDuration(600);
        a.setRepeatCount(ObjectAnimator.INFINITE);
        a.setRepeatMode(ObjectAnimator.REVERSE);
        a.setInterpolator(new AccelerateDecelerateInterpolator());
        pendingLoops.add(a);
    }

    private void startLoops() {
        if (TvMotion.reduced) return;
        for (ObjectAnimator a : pendingLoops) {
            a.start();
            loops.add(a);
        }
    }

    // ---------------------------------------------------------------- Live drawing

    private void onLive(Bitmap picture, boolean drawing) {
        if (!running) return;
        handler.removeCallbacks(backToLayout);
        if (picture != null) {
            liveImage.setImageBitmap(picture);
            liveImage.invalidate();
        }
        if (drawing) {
            if (drawingLabel != null) drawingLabel.setText(SketchStore.drawingText());
            if (!live) {
                live = true;
                liveLayer.animate().cancel();
                liveLayer.setVisibility(View.VISIBLE);
                liveLayer.animate().alpha(1f).setDuration(400).start();
                layoutView.animate().alpha(0f).setDuration(400).start();
            }
        } else if (live) {
            handler.postDelayed(backToLayout, LIVE_HOLD_MS);
        }
    }
}
