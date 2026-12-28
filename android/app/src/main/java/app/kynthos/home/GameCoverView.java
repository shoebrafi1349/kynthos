package app.kynthos.home;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * Cover view for games in the TV Game page wheel (round 44 and 46).
 * Contains both a landscape layer and a square layer that cross-fade (550 ms),
 * while size and position animate with a follow-through stagger.
 */
final class GameCoverView extends FrameLayout {
    private final TvUi ui;
    private final FrameLayout landscapeLayer;
    private final ImageView landscapeImage;
    private final TextView landscapeTitleFallback;

    private final FrameLayout squareLayer;
    private final ImageView squareImage;
    private final TextView squareTitleFallback;
    private final TextView footer;
    private final TextView starBadge;
    private final TextView newBadge;
    private final View miniDot;

    private KynthosApi.LibraryEntry game;
    private int currentDistance = Integer.MAX_VALUE;

    GameCoverView(Context context, TvUi ui) {
        super(context);
        this.ui = ui;
        setupOutline();

        landscapeLayer = new FrameLayout(context);
        landscapeLayer.setLayoutParams(HomeViews.match());
        landscapeImage = new ImageView(context);
        landscapeImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        landscapeLayer.addView(landscapeImage, HomeViews.match());
        landscapeTitleFallback = ui.text("", 1.6f, TvUi.TEXT, KynthosUi.Weight.BOLD, 2);
        landscapeTitleFallback.setGravity(Gravity.CENTER);
        landscapeTitleFallback.setVisibility(View.GONE);
        landscapeLayer.addView(landscapeTitleFallback, HomeViews.match());
        addView(landscapeLayer);

        squareLayer = new FrameLayout(context);
        squareLayer.setLayoutParams(HomeViews.match());
        squareImage = new ImageView(context);
        squareImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        squareLayer.addView(squareImage, HomeViews.match());
        squareTitleFallback = ui.text("", 1.2f, TvUi.TEXT, KynthosUi.Weight.BOLD, 2);
        squareTitleFallback.setGravity(Gravity.CENTER);
        squareTitleFallback.setVisibility(View.GONE);
        squareLayer.addView(squareTitleFallback, HomeViews.match());

        footer = buildFooter();
        squareLayer.addView(footer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        starBadge = buildStarBadge(context);
        squareLayer.addView(starBadge);
        newBadge = buildNewBadge(context);
        squareLayer.addView(newBadge);
        miniDot = buildMiniDot(context);
        squareLayer.addView(miniDot);

        addView(squareLayer);
        setClickable(true);
    }

    private void setupOutline() {
        final int rad = ui.cq(1.1f);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), rad);
            }
        });
        setClipToOutline(true);
    }

    private TextView buildFooter() {
        TextView ft = ui.text("", 1.05f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        ft.setGravity(Gravity.CENTER_VERTICAL);
        ft.setPadding(ui.cq(0.55f), ui.cq(0.2f), ui.cq(0.55f), ui.cq(0.35f));
        GradientDrawable fbg = new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{TvUi.page(224), TvUi.page(0)});
        ft.setBackground(fbg);
        ft.setVisibility(View.GONE);
        return ft;
    }

    private TextView buildStarBadge(Context c) {
        TextView star = new TextView(c);
        star.setText("★");
        star.setTextColor(TvUi.DARK_TEXT);
        star.setGravity(Gravity.CENTER);
        star.setTypeface(KynthosUi.font(c, KynthosUi.Weight.BOLD));
        star.setVisibility(View.GONE);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setShape(GradientDrawable.OVAL);
        sbg.setColor(TvUi.WARN);
        star.setBackground(sbg);
        return star;
    }

    private TextView buildNewBadge(Context c) {
        TextView nb = new TextView(c);
        nb.setText("New");
        nb.setTextColor(TvUi.ACCENT);
        nb.setGravity(Gravity.CENTER);
        nb.setTypeface(KynthosUi.font(c, KynthosUi.Weight.BOLD));
        nb.setTextSize(TypedValue.COMPLEX_UNIT_PX, ui.cq(1.05f));
        nb.setPadding(ui.cq(0.5f), ui.cq(0.15f), ui.cq(0.5f), ui.cq(0.15f));
        GradientDrawable nbg = new GradientDrawable();
        nbg.setColor(TvUi.CHOSEN);
        nbg.setCornerRadius(ui.cq(0.35f));
        nb.setBackground(nbg);
        nb.setVisibility(View.GONE);
        return nb;
    }

    private View buildMiniDot(Context c) {
        View dot = new View(c);
        dot.setVisibility(View.GONE);
        return dot;
    }

    void bind(KynthosApi.LibraryEntry entry, KynthosApi api, int distance,
              boolean isRunning, boolean isFav, String recentText, boolean isInstalled) {
        this.game = entry;
        this.currentDistance = distance;

        String cleanTitle = KynthosLaunch.cleanName(entry);
        landscapeTitleFallback.setText(cleanTitle);
        squareTitleFallback.setText(cleanTitle);

        if (DesktopTile.isTile(entry)) {
            // The pictures picked for the desktop on the PC, else the blue tile with the four-pane logo.
            String key = DesktopTile.artKey(entry);
            WindowsLogo.loadOver(getContext(), api, key, landscapeImage,
                    ui.cq(GamePageLogic.focusedCoverWidthCq()), "landscape", "hero", "portrait");
            WindowsLogo.loadOver(getContext(), api, key, squareImage,
                    ui.cq(GamePageLogic.squareSizeCq(1)), "square", "portrait");
            landscapeTitleFallback.setVisibility(View.GONE);
            squareTitleFallback.setVisibility(View.GONE);
        } else {
            int landW = ui.cq(GamePageLogic.focusedCoverWidthCq());
            CoverArtLoader.loadLandscape(getContext(), api, entry, landscapeImage, landscapeTitleFallback, landW);

            int sqW = ui.cq(GamePageLogic.squareSizeCq(1));
            KynthosImages.load(getContext(), api, KynthosApi.artPath(entry.game_key, "square", sqW), squareImage, sqW);
        }

        float sizeCq = GamePageLogic.squareSizeCq(distance);
        boolean isMini = GamePageLogic.isMiniSquare(sizeCq);
        boolean hasHistory = recentText != null || entry.exe_exists;
        GamePageLogic.CoverState state = GamePageLogic.determineState(
                isRunning, isInstalled, hasHistory, recentText != null);

        applyBadges(state, isFav, recentText, isMini);
        updateCrossFadeImmediate(distance == 0);
    }

    private void applyBadges(GamePageLogic.CoverState state, boolean isFav,
                            String recentText, boolean isMini) {
        applyRunningState(state == GamePageLogic.CoverState.RUNNING, isMini);
        applyFavoriteBadge(isFav, isMini);
        applyNewBadge(state == GamePageLogic.CoverState.NEW_GAME, isMini);
        applyInstalledState(state != GamePageLogic.CoverState.NOT_INSTALLED);

        if (state == GamePageLogic.CoverState.RECENT && !isMini && recentText != null) {
            footer.setText(recentText);
            footer.setTextColor(TvUi.SOFT_TEXT);
            footer.setVisibility(View.VISIBLE);
        } else if (state != GamePageLogic.CoverState.RUNNING) {
            footer.setVisibility(View.GONE);
        }
    }

    private void applyRunningState(boolean running, boolean isMini) {
        if (running) {
            GradientDrawable runRing = new GradientDrawable();
            runRing.setCornerRadius(ui.cq(1.0f));
            runRing.setStroke(ui.cq(0.20f), TvUi.OK);
            squareLayer.setForeground(runRing);
            if (!isMini) {
                footer.setText("● Running");
                footer.setTextColor(TvUi.OK);
                footer.setVisibility(View.VISIBLE);
                miniDot.setVisibility(View.GONE);
            } else {
                footer.setVisibility(View.GONE);
                setMiniDotColor(TvUi.OK);
            }
        } else {
            squareLayer.setForeground(null);
            if (miniDot.getVisibility() == View.VISIBLE && miniDot.getTag() != null
                    && "run".equals(miniDot.getTag())) {
                miniDot.setVisibility(View.GONE);
            }
        }
    }

    private void applyFavoriteBadge(boolean fav, boolean isMini) {
        if (!fav) {
            starBadge.setVisibility(View.GONE);
            return;
        }
        int sz = ui.cq(isMini ? 1.2f : 1.9f);
        starBadge.setTextSize(TypedValue.COMPLEX_UNIT_PX, ui.cq(isMini ? 0.7f : 1.1f));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(sz, sz, Gravity.TOP | Gravity.END);
        int m = ui.cq(isMini ? 0.3f : 0.5f);
        sp.topMargin = m;
        sp.rightMargin = m;
        starBadge.setLayoutParams(sp);
        starBadge.setVisibility(View.VISIBLE);
    }

    private void applyNewBadge(boolean isNew, boolean isMini) {
        if (!isNew) {
            newBadge.setVisibility(View.GONE);
            return;
        }
        if (isMini) {
            newBadge.setVisibility(View.GONE);
            setMiniDotColor(TvUi.ACCENT);
        } else {
            FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            int m = ui.cq(0.4f);
            np.topMargin = m;
            np.rightMargin = m;
            newBadge.setLayoutParams(np);
            newBadge.setVisibility(View.VISIBLE);
        }
    }

    private void setMiniDotColor(int color) {
        int dotSize = ui.cq(1.15f);
        GradientDrawable rbg = new GradientDrawable();
        rbg.setShape(GradientDrawable.OVAL);
        rbg.setColor(color);
        miniDot.setBackground(rbg);
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(dotSize, dotSize, Gravity.BOTTOM | Gravity.END);
        rp.bottomMargin = ui.cq(0.3f);
        rp.rightMargin = ui.cq(0.3f);
        miniDot.setLayoutParams(rp);
        miniDot.setVisibility(View.VISIBLE);
    }

    private void applyInstalledState(boolean installed) {
        if (!installed) {
            GradientDrawable dash = new GradientDrawable();
            dash.setCornerRadius(ui.cq(1.0f));
            dash.setStroke(ui.cq(0.15f), Color.argb(128, 255, 255, 255), ui.cq(0.4f), ui.cq(0.3f));
            squareLayer.setForeground(dash);
            squareImage.setAlpha(0.5f);
        } else {
            squareImage.setAlpha(1.0f);
        }
    }

    private void updateCrossFadeImmediate(boolean focused) {
        landscapeLayer.setAlpha(focused ? 1.0f : 0.0f);
        squareLayer.setAlpha(focused ? 0.0f : 1.0f);
    }

    void cancelAnimations() {
        animate().cancel();
        landscapeLayer.animate().cancel();
        squareLayer.animate().cancel();
    }

    void animateToSlot(int distance, boolean fast, boolean reduced) {
        this.currentDistance = distance;
        cancelAnimations();

        final boolean isFocus = distance == 0;
        setZ(isFocus ? 2f : 1f);

        int targetW = ui.cq(GamePageLogic.slotWidthCq(distance));
        int targetH = ui.cq(GamePageLogic.slotHeightCq(distance));
        float targetTop = ui.cq(GamePageLogic.slotTopCq(distance));
        float targetOp = GamePageLogic.slotOpacity(distance);

        if (reduced) {
            applyReducedSlot(targetW, targetH, targetTop, targetOp, isFocus);
            return;
        }

        long delay = Math.abs(distance) * GameMotionConstants.STAGGER_MS;
        long settleDur = GameMotionConstants.scaledDuration(
                GameMotionConstants.WHEEL_SETTLE_MS, fast, false);
        long fadeDur = GameMotionConstants.scaledDuration(
                GameMotionConstants.COVER_CROSSFADE_MS, fast, false);

        animate().y(targetTop).alpha(targetOp).setDuration(settleDur)
                .setInterpolator(GameMotionConstants.SPRING).setStartDelay(delay).withLayer().start();

        landscapeLayer.animate().alpha(isFocus ? 1.0f : 0.0f).setDuration(fadeDur)
                .setInterpolator(GameMotionConstants.EASE).setStartDelay(delay).start();

        squareLayer.animate().alpha(isFocus ? 0.0f : 1.0f).setDuration(fadeDur)
                .setInterpolator(GameMotionConstants.EASE).setStartDelay(delay).start();

        animateSize(targetW, targetH, settleDur, delay);
    }

    private void applyReducedSlot(int targetW, int targetH, float targetTop, float targetOp, boolean isFocus) {
        ViewGroup.LayoutParams lp = getLayoutParams();
        if (lp != null) {
            lp.width = targetW;
            lp.height = targetH;
            // The slot is the layout margin; a translation on top of it would count the offset twice before the first layout.
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) lp).topMargin = Math.round(targetTop);
            }
            setLayoutParams(lp);
        }
        setTranslationY(0f);
        setAlpha(targetOp);
        updateCrossFadeImmediate(isFocus);
    }

    private void animateSize(int targetW, int targetH, long dur, long delay) {
        ViewGroup.LayoutParams lp = getLayoutParams();
        if (lp == null || (lp.width == targetW && lp.height == targetH)) return;
        final int startW = lp.width;
        final int startH = lp.height;
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(dur);
        va.setStartDelay(delay);
        va.setInterpolator(GameMotionConstants.EASE);
        va.addUpdateListener(anim -> {
            float f = anim.getAnimatedFraction();
            ViewGroup.LayoutParams p = getLayoutParams();
            if (p != null) {
                p.width = Math.round(startW + (targetW - startW) * f);
                p.height = Math.round(startH + (targetH - startH) * f);
                setLayoutParams(p);
            }
        });
        va.start();
    }

    KynthosApi.LibraryEntry getGame() {
        return game;
    }

    int getCurrentDistance() {
        return currentDistance;
    }
}
