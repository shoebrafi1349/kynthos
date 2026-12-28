package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * Round 134 (version B): three quarters of a game's wide art across the screen, melting into its own blurred
 * reflection below. Filling the whole top used to cut two thirds of the picture away on an upright phone.
 */
final class HeroArt {
    /** Height for each unit of width: 178 on the mock-up's 412. The art itself is 0.32. */
    static final float SHOWN = 178f / 412f;
    /** Where the melt starts, and with it the reflection. */
    private static final float MELT = 0.72f;
    private static final int BLUR_DP = 14;
    private static final int TINY_W = 48;

    private HeroArt() {}

    /** The art's height in a box of {@code w} by {@code h}: the whole box when that already shows enough of it. */
    static int artHeight(int w, int h) {
        int art = Math.round(w * SHOWN);
        return art > h * 0.85f ? h : art;
    }

    /** The box's height: the art and {@code below} for the words under it, never more than {@code max}. */
    static int boxHeight(int w, int below, int max) {
        return Math.min(max, Math.round(w * SHOWN) + below);
    }

    /** The dark that keeps the clock, the logo and the words readable, placed around the art's foot. */
    static View shade(Activity a, int w, int h) {
        float foot = artHeight(w, h) / (float) h;
        int p = KynthosUi.PAGE;
        View v = new View(a);
        v.setBackground(foot >= 1f
                ? PlayCards.fade(new int[]{Color.argb(110, 0, 0, 0), Color.TRANSPARENT, Color.TRANSPARENT,
                        Color.argb(170, 0, 0, 0), Color.argb(228, 0, 0, 0)}, new float[]{0f, 0.2f, 0.32f, 0.68f, 1f})
                : PlayCards.fade(new int[]{Color.argb(110, 0, 0, 0), p & 0xFFFFFF, p & 0xFFFFFF, (p & 0xFFFFFF) | (153 << 24),
                        (p & 0xFFFFFF) | (238 << 24)}, new float[]{0f, foot * 0.5f, foot - 0.14f, Math.min(0.95f, foot + 0.04f), 1f}));
        return v;
    }

    static FrameLayout build(Activity a, KynthosApi api, KynthosApi.LibraryEntry game, int w, int h, int loadW) {
        FrameLayout box = new FrameLayout(a);
        String path = KynthosApi.artPath(game.game_key, "hero", loadW);
        int artH = artHeight(w, h);
        if (artH < h) {
            box.setBackgroundColor(KynthosUi.PAGE);
            ImageView below = new ImageView(a);
            FocalCrop.apply(below, game.focus);
            below.setScaleY(-1f);
            int top = Math.round(artH * MELT);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h - top);
            lp.topMargin = top;
            box.addView(below, lp);
            if (Build.VERSION.SDK_INT >= 31) {
                float r = KynthosUi.dp(a, BLUR_DP);
                below.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP));
                KynthosImages.load(a, api, path, below, loadW);
            } else {
                // Older phones: a tiny picture scaled up is soft by itself.
                KynthosImages.load(a, api, KynthosApi.artPath(game.game_key, "hero", TINY_W), below, TINY_W);
            }
        }
        ImageView art = artH < h ? new PlayHero.FadeImage(a, 1f - MELT) : new ImageView(a);
        FocalCrop.apply(art, game.focus);
        box.addView(art, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, artH));
        KynthosImages.load(a, api, path, art, loadW);
        return box;
    }
}
