package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Controller launcher on the phone (round-43 frame b5): hero behind, light vignette,
 * logo above, a row with the focused game as a landscape cover and square covers either
 * side falling off in size, "Last played ..." line (or PC is off message) and A/B hints.
 */
final class PadLauncher extends FrameLayout {
    interface Listener {
        void onPlay(KynthosApi.LibraryEntry game);
        void onWake();
        void onLeave();
    }

    private static final int COLOR_CRIMSON = Color.parseColor("#e2263f");
    private static final int COLOR_KEY_A = Color.parseColor("#1f8f4e");
    private static final int COLOR_KEY_B = Color.parseColor("#b3262f");

    private final Activity a;
    private final KynthosApi api;
    private final Listener listener;
    private final List<KynthosApi.LibraryEntry> games = new ArrayList<>();
    private int focusedIndex;
    private boolean pcAwake = true;

    private ImageView heroView;
    private ImageView heroBack;
    private View vigView;
    private ImageView logoView;
    private TextView fallbackTitleView;
    private PadCarouselView carousel;
    private TextView metaText;
    private TextView hintALabel;
    private TextView hintBLabel;

    private float cqw;
    private float minSp;

    PadLauncher(Activity activity, KynthosApi api, Listener listener) {
        super(activity);
        this.a = activity;
        this.api = api;
        this.listener = listener;
        setBackgroundColor(Color.parseColor("#06050a"));
        initDimensions();
        buildLayers();
    }

    private void initDimensions() {
        int widthPx = a.getResources().getDisplayMetrics().widthPixels;
        int heightPx = a.getResources().getDisplayMetrics().heightPixels;
        int w = Math.max(widthPx, heightPx);
        float density = a.getResources().getDisplayMetrics().density;
        cqw = w / 100f;
        minSp = PadMode.minimumTextSp(w, density);
    }

    private void buildLayers() {
        heroBack = new ImageView(a);
        heroBack.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroBack.setAlpha(0f);
        addView(heroBack, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        heroView = new ImageView(a);
        heroView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        addView(heroView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        vigView = new View(a);
        GradientDrawable vig = new GradientDrawable();
        vig.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        vig.setGradientCenter(0.5f, 0.5f);
        vig.setGradientRadius(px(55f));
        vig.setColors(new int[]{Color.TRANSPARENT, Color.argb(153, 0, 0, 0)});
        vigView.setBackground(vig);
        addView(vigView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildLogo();
        buildCarousel();
        buildMetaAndHints();
    }

    private void buildLogo() {
        logoView = new ImageView(a);
        logoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(30f), px(PadMode.LOGO_MAX_HEIGHT_CQW), Gravity.CENTER_HORIZONTAL);
        lp.topMargin = px(PadMode.LOGO_TOP_CQW);
        addView(logoView, lp);

        fallbackTitleView = KynthosUi.text(a, "", Math.max(minSp, sp(4.5f)), Color.WHITE, KynthosUi.Weight.BOLD, 1);
        fallbackTitleView.setGravity(Gravity.CENTER);
        fallbackTitleView.setVisibility(View.GONE);
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(PadMode.LOGO_MAX_HEIGHT_CQW), Gravity.CENTER_HORIZONTAL);
        fp.topMargin = px(PadMode.LOGO_TOP_CQW);
        addView(fallbackTitleView, fp);
    }

    private void buildCarousel() {
        carousel = new PadCarouselView(a, api);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(PadMode.FOCUSED_HEIGHT_CQW));
        lp.topMargin = px(PadMode.ROW_TOP_CQW);
        addView(carousel, lp);
    }

    private void buildMetaAndHints() {
        metaText = KynthosUi.text(a, "", Math.max(minSp, sp(PadMode.TEXT_SIZE_CQW)), Color.parseColor("#f3f1f6"), KynthosUi.Weight.MEDIUM, 1);
        metaText.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL);
        mp.topMargin = px(PadMode.META_TOP_CQW);
        addView(metaText, mp);

        LinearLayout hints = new LinearLayout(a);
        hints.setOrientation(LinearLayout.HORIZONTAL);
        hints.setGravity(Gravity.CENTER);

        hints.addView(buildKeyBadge("A", COLOR_KEY_A));
        hintALabel = KynthosUi.text(a, PadMode.HINT_PLAY, Math.max(minSp, sp(PadMode.TEXT_SIZE_CQW)), Color.parseColor("#f3f1f6"), KynthosUi.Weight.MEDIUM, 1);
        hints.addView(hintALabel);

        hints.addView(spacer(px(3.2f)));

        hints.addView(buildKeyBadge("B", COLOR_KEY_B));
        hintBLabel = KynthosUi.text(a, PadMode.HINT_LEAVE, Math.max(minSp, sp(PadMode.TEXT_SIZE_CQW)), Color.parseColor("#f3f1f6"), KynthosUi.Weight.MEDIUM, 1);
        hints.addView(hintBLabel);

        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL);
        hp.topMargin = px(PadMode.HINTS_TOP_CQW);
        addView(hints, hp);
    }

    private View buildKeyBadge(String letter, int color) {
        TextView k = KynthosUi.text(a, letter, Math.max(minSp, sp(1.9f)), Color.WHITE, KynthosUi.Weight.BOLD, 1);
        k.setGravity(Gravity.CENTER);
        k.setBackground(KynthosUi.rounded(color, 0, px(1.8f), a));
        int size = px(3.6f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.setMarginEnd(px(0.9f));
        k.setLayoutParams(lp);
        return k;
    }

    void setGames(List<KynthosApi.LibraryEntry> list, boolean awake) {
        KynthosApi.LibraryEntry before = focusedGame();
        games.clear();
        if (list != null) games.addAll(list);
        // A refreshed list may come in another order: stay on the same game, not on the same place.
        for (int i = 0; before != null && i < games.size(); i++) {
            if (java.util.Objects.equals(games.get(i).game_key, before.game_key)) {
                focusedIndex = i;
                break;
            }
        }
        if (focusedIndex >= games.size()) focusedIndex = Math.max(0, games.size() - 1);
        pcAwake = awake;
        updateDisplay();
    }

    KynthosApi.LibraryEntry focusedGame() {
        if (games.isEmpty() || focusedIndex < 0 || focusedIndex >= games.size()) return null;
        return games.get(focusedIndex);
    }

    void moveLeft() {
        moveLeft(false);
    }

    void moveRight() {
        moveRight(false);
    }

    /** {@code fast}: the key is being held, so the motion shortens to keep up. */
    void moveLeft(boolean fast) {
        navigate(-1, fast);
    }

    void moveRight(boolean fast) {
        navigate(1, fast);
    }

    private void navigate(int dir, boolean fast) {
        if (games.isEmpty()) return;
        focusedIndex = (focusedIndex + dir + games.size()) % games.size();
        KynthosApi.LibraryEntry current = games.get(focusedIndex);
        carousel.step(dir, fast);
        swapHero(current, dir, fast);
        swapLogo(current, dir, fast);
        renderMeta(current);
    }

    void onKeyA() {
        if (!pcAwake) {
            if (listener != null) listener.onWake();
            return;
        }
        KynthosApi.LibraryEntry g = focusedGame();
        if (g != null && listener != null) listener.onPlay(g);
    }

    void onKeyB() {
        if (listener != null) listener.onLeave();
    }

    private void updateDisplay() {
        initDimensions();
        if (games.isEmpty()) {
            metaText.setText("No games installed on your PC");
            hintALabel.setText(PadMode.HINT_PLAY);
            hintBLabel.setText(PadMode.HINT_LEAVE);
            carousel.setGames(games, 0);
            return;
        }

        KynthosApi.LibraryEntry current = games.get(focusedIndex);
        loadHero(current);
        loadLogo(current);
        carousel.setGames(games, focusedIndex);
        renderMeta(current);
    }

    /** The old hero drifts out one way while the new one drifts in from the other and settles (round 46). */
    private void swapHero(KynthosApi.LibraryEntry g, int dir, boolean fast) {
        ImageView old = heroView;
        ImageView next = heroBack;
        heroBack = old;
        heroView = next;
        old.animate().cancel();
        next.animate().cancel();
        removeView(next);
        addView(next, 1, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        next.setImageDrawable(null);
        loadHero(g);
        float slide = px(GameMotionConstants.HERO_SLIDE_CQ) * dir;
        long d = GameMotionConstants.scaledDuration(GameMotionConstants.HERO_FADE_MS, fast, false);
        next.setTranslationX(slide);
        next.setScaleX(GameMotionConstants.HERO_SCALE_START);
        next.setScaleY(GameMotionConstants.HERO_SCALE_START);
        next.setAlpha(0f);
        next.animate().alpha(1f).translationX(0f).scaleX(1f).scaleY(1f).setDuration(d)
                .setInterpolator(GameMotionConstants.EASE).start();
        old.animate().alpha(0f).translationX(-slide).setDuration(d)
                .setInterpolator(GameMotionConstants.EASE).start();
    }

    /** The logo fades out sliding one way and the next one fades in from the other side. */
    private void swapLogo(KynthosApi.LibraryEntry g, int dir, boolean fast) {
        float slide = px(GameMotionConstants.LOGO_SLIDE_CQ) * dir;
        long out = GameMotionConstants.scaledDuration(180L, fast, false);
        long in = GameMotionConstants.scaledDuration(GameMotionConstants.LOGO_FADE_MS, fast, false);
        logoView.animate().cancel();
        fallbackTitleView.animate().cancel();
        logoView.animate().alpha(0f).translationX(-slide).setDuration(out)
                .setInterpolator(GameMotionConstants.EASE)
                .withEndAction(() -> {
                    loadLogo(g);
                    logoView.setTranslationX(slide);
                    logoView.animate().alpha(1f).translationX(0f).setDuration(in)
                            .setInterpolator(GameMotionConstants.EASE).start();
                }).start();
    }

    private void loadHero(KynthosApi.LibraryEntry g) {
        FocalCrop.apply(heroView, g.focus);
        String heroUrl = KynthosApi.artPath(g.game_key, "hero", px(100f));
        KynthosImages.load(a, api, heroUrl, heroView, px(100f));
    }

    private void loadLogo(KynthosApi.LibraryEntry g) {
        FocalCrop.applyLogoStyle(logoView, g.logo_style);
        String logoUrl = KynthosApi.artPath(g.game_key, "logo", px(30f));
        logoView.setVisibility(View.VISIBLE);
        fallbackTitleView.setVisibility(View.GONE);
        KynthosImages.load(a, api, logoUrl, logoView, px(30f));
    }

    private void renderMeta(KynthosApi.LibraryEntry g) {
        if (!pcAwake) {
            metaText.setText(PadMode.PC_OFF_MESSAGE);
            hintALabel.setText(PadMode.HINT_WAKE);
            hintBLabel.setText(PadMode.HINT_LEAVE);
        } else {
            // The title is already the logo (or the big type when a game has no logo), so nothing is repeated here.
            metaText.setText("");
            hintALabel.setText(PadMode.HINT_PLAY);
            hintBLabel.setText(PadMode.HINT_LEAVE);
        }
    }

    private int px(float valCqw) {
        return Math.round(valCqw * cqw);
    }

    private float sp(float valCqw) {
        float density = a.getResources().getDisplayMetrics().density;
        return (valCqw * cqw) / density;
    }

    private View spacer(int widthPx) {
        View v = new View(a);
        v.setLayoutParams(new LinearLayout.LayoutParams(widthPx, 1));
        return v;
    }
}
