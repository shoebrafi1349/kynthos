package app.kynthos.home;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Round 88 hero (version B, "Banner + cover"): the game's wide art across the full screen width at its own ratio,
 * a blurred copy of it glowing behind and below, and a row over the banner's foot with the portrait cover, the game's
 * logo, the "Continue" line and the buttons. Nothing is cropped to another shape. While the list scrolls the banner
 * drifts down and grows a little and the glow fades out.
 */
final class PlayHero {
    /** What taps on the hero do. */
    interface Actions {
        void onOpen();

        /** The main button when nothing needs fixing: Play here. */
        void onPlay();

        /** The main button when it carries a fix (Resume, Stop on TV, Take over, Wake and play, Check again). */
        void onFix(LaptopStatus.Fix fix);

        void onTv();

        /** Close the running game on the PC, from outside the stream. */
        void onQuit();
    }

    /** The views the scroll moves. */
    static final class Parts {
        final View root;
        final View banner;
        final View ambient;

        Parts(View root, View banner, View ambient) {
            this.root = root;
            this.banner = banner;
            this.ambient = ambient;
        }
    }

    private static final float BANNER_RATIO = 620f / 1920f;
    private static final int OVERLAP_DP = 58;
    private static final int COVER_W_DP = 100;
    private static final int LOGO_MAX_DP = 46;
    private static final int ART_MAX_PX = 1920;
    private static final float AMBIENT_SCALE = 1.25f;
    private static final float AMBIENT_ALPHA = 0.5f;
    private static final int BLUR_DP = 30;
    private static final int TINY_W = 48;
    private static final float FADE_FRACTION = 0.22f;
    private static final float PARALLAX_MOVE = 0.35f;
    private static final float PARALLAX_GROW = 0.2f;
    private static final float PARALLAX_RANGE_PX = 500f;

    private PlayHero() {}

    /** The banner's height for a screen width. */
    static int bannerHeight(int widthPx) {
        return Math.round(widthPx * BANNER_RATIO);
    }

    /**
     * @param running     how the hero's game runs now (NONE when it does not)
     * @param leftLine    said in place of the "Continue" line when the game was left running
     * @param ring        true in "Laptop ring" mode, where the main button carries the laptop's fix
     */
    static Parts build(Activity a, KynthosApi api, KynthosApi.LibraryEntry game, KynthosApi.PlayedGame played, LaptopStatus.Info info,
                       LeftRunning.Kind running, String leftLine, boolean ring, View top, int topInset, Actions actions) {
        if (PhoneTheme.look()) return cinematic(a, api, game, played, info, running, leftLine, ring, top, topInset, actions);
        int screenW = a.getResources().getDisplayMetrics().widthPixels;
        int bannerH = bannerHeight(screenW);
        int overlap = KynthosUi.dp(a, OVERLAP_DP);
        FrameLayout root = new FrameLayout(a);
        root.setClipChildren(true);
        String hero = KynthosApi.artPath(game.game_key, "hero", screenW);

        FrameLayout ambient = ambient(a, api, hero, screenW, bannerH);
        root.addView(ambient, new FrameLayout.LayoutParams(screenW, Math.round(bannerH * AMBIENT_SCALE) + overlap));

        FrameLayout bannerBox = new FrameLayout(a);
        FadeImage banner = new FadeImage(a);
        banner.setScaleType(ImageView.ScaleType.FIT_XY); // the box is exactly the art's own ratio
        bannerBox.addView(banner, new FrameLayout.LayoutParams(screenW, bannerH));
        KynthosImages.load(a, api, hero, banner, screenW);
        bannerBox.setPivotX(screenW / 2f);
        bannerBox.setPivotY(0f);
        bannerBox.setOnClickListener(v -> actions.onOpen());
        KynthosViews.focusable(bannerBox);
        bannerBox.setContentDescription(game.title);
        root.addView(bannerBox, new FrameLayout.LayoutParams(screenW, bannerH));
        String chip = LeftRunning.chip(running);
        if (chip != null) root.addView(runningChip(a, PcWord.word(a, chip)));

        LinearLayout meta = new LinearLayout(a);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.BOTTOM);
        int side = KynthosUi.dp(a, 16);
        meta.setPadding(side, 0, side, KynthosUi.dp(a, 10));
        meta.addView(cover(a, api, game, actions));
        meta.addView(column(a, api, game, played, info, running, leftLine, ring, actions),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.topMargin = bannerH - overlap;
        root.addView(meta, mp);
        root.setLayoutParams(new ViewGroup.LayoutParams(screenW, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new Parts(root, bannerBox, ambient);
    }

    /** The room the page has beside the side rail. */
    static int pageWidth(Activity a) {
        return a.getResources().getDisplayMetrics().widthPixels - (NavBar.isRail(a) ? KynthosUi.dp(a, NavBar.RAIL_DP) : 0);
    }

    static boolean isShort(Activity a) {
        return a.getResources().getConfiguration().screenHeightDp <= 480;
    }

    /**
     * Round 131: the game's wide art behind everything, up to the top edge, with its small cover, its logo and the
     * buttons in front, the PC's state and Settings on the picture, and the mountain line at the foot.
     */
    private static Parts cinematic(Activity a, KynthosApi api, KynthosApi.LibraryEntry game, KynthosApi.PlayedGame played,
                                   LaptopStatus.Info info, LeftRunning.Kind running, String leftLine, boolean ring,
                                   View top, int topInset, Actions actions) {
        int w = pageWidth(a);
        int screenH = a.getResources().getDisplayMetrics().heightPixels;
        int h = isShort(a) ? Math.round(screenH * 0.88f) :
                HeroArt.boxHeight(w, KynthosUi.dp(a, NavBar.isRail(a) ? 230 : 190), Math.min(Math.round(screenH * 0.58f), KynthosUi.dp(a, 480)));
        FrameLayout root = new FrameLayout(a);
        root.setClipChildren(true);

        int artW = Math.max(w, Math.min(ART_MAX_PX, Math.round(HeroArt.artHeight(w, h) / BANNER_RATIO)));
        FrameLayout picture = HeroArt.build(a, api, game, w, h, artW);
        picture.setPivotX(w / 2f);
        picture.setPivotY(0f);
        picture.setOnClickListener(v -> actions.onOpen());
        KynthosViews.focusable(picture);
        picture.setContentDescription(game.title);
        root.addView(picture, new FrameLayout.LayoutParams(w, h));

        View shade = HeroArt.shade(a, w, h);
        root.addView(shade, new FrameLayout.LayoutParams(w, h));
        View ridge = new View(a);
        ridge.setBackground(new KynthosScene.Ridge(PhoneTheme.current()));
        int ridgeH = KynthosUi.dp(a, 40);
        root.addView(ridge, new FrameLayout.LayoutParams(w, ridgeH, Gravity.BOTTOM));

        LinearLayout meta = new LinearLayout(a);
        meta.setGravity(Gravity.BOTTOM);
        int side = KynthosUi.dp(a, 16);
        meta.setPadding(side, 0, side, 0);
        meta.addView(cover(a, api, game, actions));
        meta.addView(column(a, api, game, played, info, running, leftLine, ring, actions),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        mp.bottomMargin = ridgeH + KynthosUi.dp(a, 4);
        root.addView(meta, mp);
        if (top != null) {
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
            tp.topMargin = topInset + KynthosUi.dp(a, 6);
            root.addView(top, tp);
        }
        root.setMinimumHeight(h);
        root.setLayoutParams(new ViewGroup.LayoutParams(w, h));
        return new Parts(root, picture, null);
    }

    /** The scroll's effect: the banner moves down by 0.35 of the scroll and grows to 1.2, the glow fades out. */
    static void parallax(Parts p, int scrollY) {
        if (p == null) return;
        if (KynthosMotion.reduced(p.root.getContext())) {
            p.banner.setTranslationY(0f);
            p.banner.setScaleX(1f);
            p.banner.setScaleY(1f);
            if (p.ambient != null) p.ambient.setAlpha(AMBIENT_ALPHA);
            return;
        }
        float t = Math.max(0f, Math.min(1f, scrollY / PARALLAX_RANGE_PX));
        p.banner.setTranslationY(scrollY * PARALLAX_MOVE);
        float scale = 1f + PARALLAX_GROW * t;
        p.banner.setScaleX(scale);
        p.banner.setScaleY(scale);
        if (p.ambient != null) p.ambient.setAlpha(AMBIENT_ALPHA * (1f - t));
    }

    // ---------------------------------------------------------------- pieces

    /** The glow: the same art, 1.25 times bigger from the top edge, blurred, and faded into the page's black. */
    private static FrameLayout ambient(Activity a, KynthosApi api, String hero, int screenW, int bannerH) {
        FrameLayout box = new FrameLayout(a);
        box.setAlpha(AMBIENT_ALPHA); // on the box: the picture's own fade-in would otherwise reset it
        ImageView img = new ImageView(a);
        img.setScaleType(ImageView.ScaleType.FIT_XY);
        // The picture fills the whole glow box once scaled, so it never ends in a hard line before the fade is done.
        int boxH = Math.round(bannerH * AMBIENT_SCALE) + KynthosUi.dp(a, OVERLAP_DP);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(screenW, Math.round(boxH / AMBIENT_SCALE));
        img.setPivotX(screenW / 2f);
        img.setPivotY(0f);
        img.setScaleX(AMBIENT_SCALE);
        img.setScaleY(AMBIENT_SCALE);
        box.addView(img, lp);
        boolean blurred = android.os.Build.VERSION.SDK_INT >= 31;
        if (blurred) {
            float r = KynthosUi.dp(a, BLUR_DP);
            img.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP));
            KynthosImages.load(a, api, hero, img, screenW);
        } else {
            // Older phones: a tiny picture scaled up is soft by itself.
            KynthosImages.load(a, api, hero, img, TINY_W);
        }
        View fade = new View(a);
        fade.setBackground(PlayCards.fade(new int[]{Color.TRANSPARENT, KynthosUi.PAGE}, new float[]{0.35f, 1f}));
        box.addView(fade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return box;
    }

    private static View cover(Activity a, KynthosApi api, KynthosApi.LibraryEntry game, Actions actions) {
        int w = KynthosUi.dp(a, !PhoneTheme.look() ? COVER_W_DP : isShort(a) ? 102 : NavBar.isRail(a) ? 160 : 115);
        int h = Math.round(w * 1.5f);
        FrameLayout f = new FrameLayout(a);
        ImageView img = new ImageView(a);
        img.setScaleType(ImageView.ScaleType.FIT_XY); // the box is the 2:3 of the art
        img.setBackgroundColor(KynthosUi.SURFACE_2);
        PlayTiles.roundPx(img, KynthosUi.dp(a, 14));
        if (android.os.Build.VERSION.SDK_INT >= 23) img.setForeground(KynthosUi.rounded(Color.TRANSPARENT, Color.argb(41, 255, 255, 255), 14, a));
        f.addView(img, new FrameLayout.LayoutParams(w, h));
        KynthosImages.load(a, api, KynthosApi.artPath(game.game_key, "portrait", w), img, w);
        f.setElevation(KynthosUi.dp(a, 8));
        f.setOnClickListener(v -> actions.onOpen());
        KynthosViews.focusable(f);
        KynthosMotion.press(f);
        f.setContentDescription(game.title);
        f.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        return f;
    }

    private static LinearLayout column(Activity a, KynthosApi api, KynthosApi.LibraryEntry game, KynthosApi.PlayedGame played,
                                       LaptopStatus.Info info, LeftRunning.Kind running, String leftLine, boolean ring,
                                       Actions actions) {
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.BOTTOM);
        col.setPadding(KynthosUi.dp(a, 14), 0, 0, 0);

        boolean look = PhoneTheme.look();
        String state = look ? LeftRunning.chip(running) : null;
        if (state != null) {
            TextView pill = KynthosUi.text(a, PcWord.word(a, state), 12, KynthosUi.OK, KynthosUi.Weight.SEMIBOLD, 1);
            pill.setBackground(KynthosUi.rounded(KynthosUi.ON_ART, 0, 8, a));
            pill.setPadding(KynthosUi.dp(a, 9), KynthosUi.dp(a, 4), KynthosUi.dp(a, 9), KynthosUi.dp(a, 4));
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.bottomMargin = KynthosUi.dp(a, 8);
            col.addView(pill, sp);
        }
        int logoMax = KynthosUi.dp(a, !look ? LOGO_MAX_DP : isShort(a) ? 48 : 72);
        FrameLayout logoBox = new FrameLayout(a);
        ImageView logo = new ImageView(a);
        logo.setScaleType(ImageView.ScaleType.FIT_START);
        logo.setAdjustViewBounds(true);
        FocalCrop.applyLogoStyle(logo, game.logo_style);
        logoBox.addView(logo, new FrameLayout.LayoutParams(look && NavBar.isRail(a) ? KynthosUi.dp(a, 240) : ViewGroup.LayoutParams.MATCH_PARENT, logoMax, Gravity.BOTTOM | Gravity.START));
        TextView title = KynthosUi.text(a, KynthosText.cleanTitle(game.title), 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 2);
        title.setVisibility(View.GONE);
        logoBox.addView(title, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START));
        int logoW = a.getResources().getDisplayMetrics().widthPixels / 2;
        KynthosImages.load(a, api, KynthosApi.artPath(game.game_key, "logo", logoW), logo, logoW, () -> {
            logo.setVisibility(View.GONE);
            title.setVisibility(View.VISIBLE);
        });
        col.addView(logoBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView line = KynthosUi.text(a, running == LeftRunning.Kind.LEFT ? leftLine : continueLine(played), look ? 13 : 12,
                look ? KynthosUi.TEXT : KynthosUi.MUTED, KynthosUi.Weight.REGULAR, look ? 2 : 1);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = KynthosUi.dp(a, 6);
        col.addView(line, lp);

        LinearLayout buttons = new LinearLayout(a);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        buttons.addView(mainButton(a, info, running, ring, actions));
        View tv = tvButton(a, actions);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 40), KynthosUi.dp(a, 40));
        tp.setMarginStart(KynthosUi.dp(a, 8));
        buttons.addView(tv, tp);
        if (running != LeftRunning.Kind.NONE) {
            LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            qp.setMarginStart(KynthosUi.dp(a, 8));
            LinearLayout quit = pill(a, "Quit", null, false, v -> actions.onQuit());
            quit.setPadding(KynthosUi.dp(a, 14), 0, KynthosUi.dp(a, 14), 0); // three buttons fit beside the cover
            quit.setContentDescription("Quit " + game.title);
            buttons.addView(quit, qp);
        }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = KynthosUi.dp(a, 10);
        col.addView(buttons, bp);
        return col;
    }

    /** "Continue · yesterday · 38 h played", or just "Continue" for a game never played. */
    static String continueLine(KynthosApi.PlayedGame p) {
        if (p == null) return "Continue";
        long hours = PlaytimeFormat.wholeHours(p.total_seconds);
        String time = hours >= 1 ? hours + " h played" : (p.total_seconds / 60) + " min played";
        return p.last_played == null ? "Continue · " + time : "Continue · " + Widgets.when(p.last_played) + " · " + time;
    }

    /** The main button: Play here, or the fix the state needs. */
    private static View mainButton(Activity a, LaptopStatus.Info info, LeftRunning.Kind running, boolean ring,
                                   Actions actions) {
        LaptopStatus.State s = info.state;
        if (running == LeftRunning.Kind.HERE || running == LeftRunning.Kind.LEFT) return pill(a, "Resume", null, true, v -> actions.onFix(LaptopStatus.Fix.RESUME));
        if (running == LeftRunning.Kind.ON_TV) {
            // The phone joins the TV's game (both screens, both take input), it does not stop it.
            return pill(a, "Play here", null, true, v -> actions.onFix(LaptopStatus.Fix.RESUME));
        }
        if (ring) {
            if (s == LaptopStatus.State.ASLEEP) return pill(a, "Wake and play", null, true, v -> actions.onFix(LaptopStatus.Fix.WAKE));
            if (s == LaptopStatus.State.OTHER_DEVICE) return pill(a, "Take over", null, true, v -> actions.onFix(LaptopStatus.Fix.TAKE_OVER));
            if (s == LaptopStatus.State.OFF || s == LaptopStatus.State.HOST_STUCK) {
                return pill(a, "Check again", null, false, v -> actions.onFix(LaptopStatus.Fix.CHECK_AGAIN));
            }
            if (s == LaptopStatus.State.WAKING) {
                View waiting = pill(a, "Waking...", null, false, null);
                waiting.setAlpha(0.6f);
                return waiting;
            }
        }
        return pill(a, "Play here", null, true, v -> actions.onPlay());
    }

    private static LinearLayout pill(Activity a, String label, KynthosBlocks.Icon icon, boolean accent, View.OnClickListener onClick) {
        LinearLayout b = new LinearLayout(a);
        b.setGravity(Gravity.CENTER);
        boolean look = PhoneTheme.look();
        b.setBackground(KynthosUi.rounded(accent ? KynthosUi.DAY : look ? KynthosUi.ON_ART : Color.argb(41, 255, 255, 255),
                accent || look ? 0 : Color.argb(41, 255, 255, 255), 99, a));
        b.setPadding(KynthosUi.dp(a, 20), 0, KynthosUi.dp(a, 20), 0);
        b.setMinimumHeight(KynthosUi.dp(a, 40));
        if (icon != null) {
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ip.setMarginEnd(KynthosUi.dp(a, 6));
            b.addView(KynthosBlocks.icon(a, icon, 3.6f, KynthosUi.TEXT), ip);
        }
        b.addView(KynthosUi.text(a, label, 14, accent ? KynthosUi.DAY_INK : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
        b.setContentDescription(label);
        if (onClick != null) {
            b.setOnClickListener(v -> {
                if (accent) KynthosMotion.tick(v);
                onClick.onClick(v);
            });
            KynthosViews.focusable(b);
            KynthosMotion.press(b);
        }
        return b;
    }

    private static View tvButton(Activity a, Actions actions) {
        FrameLayout f = new FrameLayout(a);
        f.setBackground(PhoneTheme.look() ? KynthosUi.rounded(KynthosUi.ON_ART, 0, 99, a)
                : KynthosUi.rounded(Color.argb(41, 255, 255, 255), Color.argb(41, 255, 255, 255), 99, a));
        f.addView(KynthosBlocks.icon(a, KynthosBlocks.Icon.TV_PLAY, 5f, KynthosUi.TEXT),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        f.setContentDescription("Play on TV");
        f.setOnClickListener(v -> actions.onTv());
        KynthosViews.focusable(f);
        KynthosMotion.press(f);
        return f;
    }

    private static View runningChip(Activity a, String text) {
        TextView t = KynthosUi.text(a, text, 11, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        t.setBackground(KynthosUi.rounded(Color.argb(150, 0, 0, 0), Color.argb(46, 255, 255, 255), 99, a));
        t.setPadding(KynthosUi.dp(a, 10), KynthosUi.dp(a, 5), KynthosUi.dp(a, 10), KynthosUi.dp(a, 5));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        lp.setMargins(0, KynthosUi.dp(a, 12), KynthosUi.dp(a, 12), 0);
        t.setLayoutParams(lp);
        return t;
    }

    /** An image whose last 22 percent fades to transparent, so the glow behind it shows through. */
    static final class FadeImage extends ImageView {
        private final Paint mask = new Paint();
        private final float part;

        FadeImage(android.content.Context c) {
            this(c, FADE_FRACTION);
        }

        /** {@code part}: how much of the height, at the foot, melts away. */
        FadeImage(android.content.Context c, float part) {
            super(c);
            this.part = part;
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int saved = canvas.saveLayer(0, 0, getWidth(), getHeight(), null);
            super.onDraw(canvas);
            float h = getHeight();
            mask.setShader(new LinearGradient(0, h * (1f - part), 0, h,
                    Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, getWidth(), h, mask);
            canvas.restoreToCount(saved);
        }
    }
}
