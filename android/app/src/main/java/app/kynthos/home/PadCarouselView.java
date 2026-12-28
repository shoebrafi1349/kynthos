package app.kynthos.home;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.util.List;

/**
 * The controller launcher's row of games (round 43 B5) with the approved motion (round 46): nine
 * persistent covers (the seven you see and one hidden on each side) travel through a fixed focus
 * slot. A cover that reaches the focus grows into a landscape card and cross-fades from its square
 * art; the one leaving shrinks back. Covers follow one another with a small stagger and settle with
 * a soft spring. A step during a step finishes the first at once, so a held key keeps up.
 */
final class PadCarouselView extends FrameLayout {
    private static final int HALF = 4;
    private static final int COUNT = HALF * 2 + 1;
    private static final long STAGGER_MS = 28L;
    private static final long PULSE_UP_MS = 140L;
    private static final long PULSE_DOWN_MS = 420L;

    private final Activity a;
    private final KynthosApi api;
    private final Card[] cards = new Card[COUNT];
    private final Geom[] slots = new Geom[COUNT];
    private List<KynthosApi.LibraryEntry> games;
    private int focusedIndex;
    private int rowHeightPx;
    private int gapPx;

    private ValueAnimator animator;
    private StepState step;

    /** One cover: a landscape layer, a square layer, and the focus ring that belongs to the landscape card. */
    private static final class Card {
        FrameLayout view;
        ImageView landscape;
        ImageView square;
        View ring;
        int offset;
    }

    private static final class Geom {
        final float x;
        final float w;
        final float h;
        final float alpha;

        Geom(float x, float w, float h, float alpha) {
            this.x = x;
            this.w = w;
            this.h = h;
            this.alpha = alpha;
        }
    }

    /** What one step is doing, so it can be finished early. */
    private static final class StepState {
        int dir;
        Geom[] from = new Geom[COUNT];
        Geom[] to = new Geom[COUNT];
        float[] landFrom = new float[COUNT];
        float[] landTo = new float[COUNT];
        long[] delay = new long[COUNT];
        long duration;
    }

    PadCarouselView(Activity activity, KynthosApi api) {
        super(activity);
        this.a = activity;
        this.api = api;
        setClipChildren(false);
        setClipToPadding(false);
        for (int i = 0; i < COUNT; i++) {
            cards[i] = newCard();
            cards[i].offset = i - HALF;
            addView(cards[i].view, new LayoutParams(1, 1));
        }
    }

    private static int mod(int v, int n) {
        return ((v % n) + n) % n;
    }

    private int px(float cqw) {
        int w = Math.max(a.getResources().getDisplayMetrics().widthPixels, a.getResources().getDisplayMetrics().heightPixels);
        return Math.round(cqw * w / 100f);
    }

    private Card newCard() {
        Card c = new Card();
        c.view = new FrameLayout(a);
        // One corner for the card, its ring and the clip: 1.1 percent of the width (the mock-up), in pixels.
        final float radius = px(1.1f);
        final float radiusDp = radius / a.getResources().getDisplayMetrics().density;
        c.view.setBackground(KynthosUi.rounded(Color.parseColor("#151419"), Color.parseColor("#2a2530"), radiusDp, a));
        c.view.setClipChildren(true);
        // The art follows the rounded corners: clip the whole card to the rounded outline, not just its box.
        c.view.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        c.view.setClipToOutline(true);
        c.square = new ImageView(a);
        c.square.setScaleType(ImageView.ScaleType.CENTER_CROP);
        c.landscape = new ImageView(a);
        c.landscape.setScaleType(ImageView.ScaleType.CENTER_CROP);
        c.ring = new View(a);
        c.ring.setBackground(KynthosUi.rounded(Color.TRANSPARENT, Color.parseColor("#e2263f"), radiusDp, a));
        c.view.addView(c.square, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        c.view.addView(c.landscape, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        c.view.addView(c.ring, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return c;
    }

    private void computeSlots() {
        int width = px(100f);
        float fw = px(PadMode.FOCUSED_WIDTH_CQW);
        float fh = px(PadMode.FOCUSED_HEIGHT_CQW);
        gapPx = px(PadMode.ROW_GAP_CQW);
        rowHeightPx = Math.round(fh);
        float[] sw = {fw, px(PadMode.SQR_1_WIDTH_CQW), px(PadMode.SQR_2_WIDTH_CQW), px(PadMode.SQR_3_WIDTH_CQW), px(PadMode.SQR_3_WIDTH_CQW)};
        float[] op = {1f, PadMode.SQR_1_OPACITY, PadMode.SQR_2_OPACITY, PadMode.SQR_3_OPACITY, 0f};
        float x0 = (width - fw) / 2f;
        slots[HALF] = new Geom(x0, fw, fh, 1f);
        float xr = x0 + fw;
        float xl = x0;
        for (int k = 1; k <= HALF; k++) {
            xr += gapPx;
            slots[HALF + k] = new Geom(xr, sw[k], sw[k], op[k]);
            xr += sw[k];
            xl -= gapPx + sw[k];
            slots[HALF - k] = new Geom(xl, sw[k], sw[k], op[k]);
        }
    }

    /** Lays the nine covers out for {@code focused} with no motion (first show, new list, rotation). */
    void setGames(List<KynthosApi.LibraryEntry> list, int focused) {
        finishStep();
        games = list;
        focusedIndex = focused;
        computeSlots();
        ViewGroup.LayoutParams own = getLayoutParams();
        if (own != null && own.height != rowHeightPx) {
            own.height = rowHeightPx;
            setLayoutParams(own);
        }
        if (games == null || games.isEmpty()) {
            for (Card c : cards) c.view.setVisibility(View.GONE);
            return;
        }
        for (int i = 0; i < COUNT; i++) {
            Card c = cards[i];
            c.offset = i - HALF;
            c.view.setVisibility(View.VISIBLE);
            bind(c, mod(focusedIndex + c.offset, games.size()));
            place(c, slots[i], c.offset == 0 ? 1f : 0f);
        }
    }

    private void bind(Card c, int gameIdx) {
        KynthosApi.LibraryEntry g = games.get(gameIdx);
        c.landscape.setImageDrawable(null);
        c.square.setImageDrawable(null);
        FocalCrop.apply(c.landscape, g.focus);
        int lw = px(PadMode.FOCUSED_WIDTH_CQW);
        int sw = px(PadMode.SQR_1_WIDTH_CQW);
        KynthosImages.load(a, api, KynthosApi.artPath(g.game_key, "landscape", lw), c.landscape, lw);
        KynthosImages.load(a, api, KynthosApi.artPath(g.game_key, "square", sw), c.square, sw);
    }

    private void place(Card c, Geom g, float land) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) c.view.getLayoutParams();
        int w = Math.round(g.w);
        int h = Math.round(g.h);
        if (lp.width != w || lp.height != h) {
            lp.width = w;
            lp.height = h;
            c.view.setLayoutParams(lp);
        }
        c.view.setTranslationX(g.x);
        c.view.setTranslationY((rowHeightPx - g.h) / 2f);
        c.view.setAlpha(g.alpha);
        c.landscape.setAlpha(land);
        c.square.setAlpha(1f - land);
        c.ring.setAlpha(land);
    }

    /** One step: +1 moves the focus to the next game, -1 to the previous. */
    void step(int dir, boolean fast) {
        if (games == null || games.isEmpty()) return;
        finishStep();
        focusedIndex = mod(focusedIndex + dir, games.size());

        StepState s = new StepState();
        s.dir = dir;
        for (int i = 0; i < COUNT; i++) {
            Card c = cards[i];
            int off = c.offset;
            int next = off - dir;
            s.from[i] = slots[off + HALF];
            s.landFrom[i] = off == 0 ? 1f : 0f;
            if (Math.abs(next) > HALF) {
                Geom edge = dir > 0 ? slots[0] : slots[COUNT - 1];
                float x = dir > 0 ? edge.x - gapPx - edge.w : edge.x + edge.w + gapPx;
                s.to[i] = new Geom(x, edge.w, edge.h, 0f);
                s.landTo[i] = 0f;
            } else {
                s.to[i] = slots[next + HALF];
                s.landTo[i] = next == 0 ? 1f : 0f;
            }
            s.delay[i] = Math.round(Math.abs(next) * STAGGER_MS * (fast ? GameMotionConstants.FAST_FACTOR : 1f));
        }
        s.duration = GameMotionConstants.scaledDuration(GameMotionConstants.WHEEL_SETTLE_MS, fast, false);
        step = s;

        if (!animationsEnabled()) {
            applyFrame(s, s.duration + 10_000L);
            finishStep();
            return;
        }
        long total = s.duration + Math.round(HALF * STAGGER_MS);
        animator = ValueAnimator.ofInt(0, (int) total);
        animator.setDuration(total);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(v -> applyFrame(s, (int) v.getAnimatedValue()));
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                finishStep();
            }
        });
        animator.start();
    }

    private static boolean animationsEnabled() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled();
    }

    private void applyFrame(StepState s, long elapsed) {
        for (int i = 0; i < COUNT; i++) {
            float t = Math.max(0f, Math.min(1f, (elapsed - s.delay[i]) / (float) Math.max(1L, s.duration)));
            float pos = GameMotionConstants.SPRING.getInterpolation(t);
            float ease = GameMotionConstants.EASE.getInterpolation(t);
            Geom f = s.from[i];
            Geom g = s.to[i];
            Geom now = new Geom(lerp(f.x, g.x, pos), lerp(f.w, g.w, ease), lerp(f.h, g.h, ease), lerp(f.alpha, g.alpha, ease));
            place(cards[i], now, lerp(s.landFrom[i], s.landTo[i], ease));
            cards[i].view.setZ(cards[i].offset == 0 || s.landTo[i] > 0.5f ? 2f : 1f);
        }
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** Ends a running step at once: covers jump to their final slots and the far ones are recycled. */
    void finishStep() {
        StepState s = step;
        if (s == null) return;
        step = null;
        ValueAnimator running = animator;
        animator = null;
        if (running != null) {
            running.removeAllUpdateListeners();
            running.removeAllListeners();
            running.cancel();
        }
        Card[] old = cards.clone();
        for (int i = 0; i < COUNT; i++) old[i].offset -= s.dir;
        if (s.dir > 0) {
            System.arraycopy(old, 1, cards, 0, COUNT - 1);
            cards[COUNT - 1] = old[0];
            cards[COUNT - 1].offset = HALF;
        } else {
            System.arraycopy(old, 0, cards, 1, COUNT - 1);
            cards[0] = old[COUNT - 1];
            cards[0].offset = -HALF;
        }
        Card recycled = s.dir > 0 ? cards[COUNT - 1] : cards[0];
        bind(recycled, mod(focusedIndex + recycled.offset, games.size()));
        for (int i = 0; i < COUNT; i++) {
            place(cards[i], slots[i], cards[i].offset == 0 ? 1f : 0f);
            cards[i].view.setZ(cards[i].offset == 0 ? 2f : 1f);
        }
        pulseFocus();
    }

    /** A short glow-and-grow on the focused card once it has landed, then a soft settle. */
    private void pulseFocus() {
        if (!animationsEnabled()) return;
        View v = cards[HALF].view;
        v.animate().cancel();
        v.animate().scaleX(GameMotionConstants.RING_PULSE_SCALE).scaleY(GameMotionConstants.RING_PULSE_SCALE)
                .setDuration(PULSE_UP_MS).setInterpolator(GameMotionConstants.EASE)
                .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(PULSE_DOWN_MS)
                        .setInterpolator(GameMotionConstants.SPRING).start())
                .start();
    }
}
