package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.PaintDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The cards of the Play tab, from the round 57 prototype (.now, .idle, .card) and round 63 (playing on the TV):
 * what is running now, the "nothing running" note, and the Windows Desktop entry. Pure view code; KynthosActivity
 * passes in what to do on each tap. All sizes are cqw through {@link KynthosBlocks}.
 */
final class PlayCards {
    private static final int HERO_WIDTH_PX = 1280;
    private static final int LOGO_WIDTH_PX = 700;
    private static final int PINK_TEXT = Color.parseColor("#FFB3BD");
    private static final int DESKTOP_FROM = Color.parseColor("#3A2A55");
    private static final int DESKTOP_TO = Color.parseColor("#1C1527");

    private PlayCards() {}

    /** Height of the running-game card: .now is 66cqw. */
    static int nowHeight(Activity a) {
        return KynthosBlocks.cqw(a, 66);
    }

    /** A vertical fade with stops, as a drawable (the prototype's linear-gradient(180deg, ...)). */
    static ShapeDrawable fade(int[] colors, float[] stops) {
        PaintDrawable d = new PaintDrawable();
        d.setShape(new android.graphics.drawable.shapes.RectShape());
        d.setShaderFactory(new ShapeDrawable.ShaderFactory() {
            @Override
            public Shader resize(int width, int height) {
                return new LinearGradient(0, 0, 0, height, colors, stops, Shader.TileMode.CLAMP);
            }
        });
        return d;
    }

    /** .idle: the glass note shown when nothing runs. */
    static View idle(Activity a) {
        LinearLayout idle = new LinearLayout(a);
        idle.setOrientation(LinearLayout.VERTICAL);
        idle.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, a));
        int p = KynthosBlocks.cqw(a, 4);
        idle.setPadding(p, p, p, p);
        idle.addView(KynthosBlocks.text(a, "Nothing running", 3.6f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        TextView small = KynthosBlocks.text(a, "Pick a game below. The PC is on and ready.", 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
        sp.topMargin = KynthosBlocks.cqw(a, 1);
        idle.addView(small, sp);
        return idle;
    }

    /** The running game with Resume, TV and Quit (the round 57 .now card). */
    static void bindNow(Activity a, KynthosApi api, FrameLayout box, KynthosApi.CurrentSession session,
                        KynthosApi.LibraryEntry game, Runnable resume, Runnable moveToTv, Runnable quit, Runnable open) {
        box.removeAllViews();
        addHero(a, api, box, game);
        LinearLayout in = inner(a);
        String where = Widgets.connected(session)
                ? "Streaming on " + Widgets.onDevice(session) + ", " + KynthosText.duration(session.seconds)
                : "On the PC, " + KynthosText.duration(session.seconds);
        in.addView(liveChip(a, where, true), KynthosUi.wrap());
        String title = game != null ? KynthosLaunch.shownName(game) : session.app_name;
        in.addView(logo(a, api, game, title), KynthosUi.wrap());
        TextView resumeBtn = KynthosBlocks.button(a, "▶ Resume", true);
        TextView moveBtn = KynthosBlocks.button(a, "⇪ TV", false);
        TextView quitBtn = KynthosBlocks.button(a, "✕", false);
        quitBtn.setTextColor(PINK_TEXT);
        resumeBtn.setOnClickListener(v -> resume.run());
        moveBtn.setOnClickListener(v -> moveToTv.run());
        quitBtn.setOnClickListener(v -> quit.run());
        quitBtn.setContentDescription("Quit the game");
        LinearLayout acts = new LinearLayout(a);
        acts.addView(resumeBtn, KynthosUi.grow());
        acts.addView(moveBtn, gap(a));
        acts.addView(quitBtn, gap(a));
        LinearLayout.LayoutParams ap = KynthosUi.matchWidth();
        ap.topMargin = KynthosBlocks.cqw(a, 3);
        in.addView(acts, ap);
        box.addView(in, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        box.setOnClickListener(v -> open.run());
        KynthosViews.focusable(box);
    }

    /** Round 63: the game runs on the TV. The phone stays a remote; the card offers Play here instead and Stop. */
    static void bindOnTv(Activity a, KynthosApi api, FrameLayout box, KynthosApi.LibraryEntry game, String name,
                         Runnable playHere, Runnable stop, Runnable open) {
        box.removeAllViews();
        addHero(a, api, box, game);
        LinearLayout in = inner(a);
        in.addView(liveChip(a, "PLAYING ON THE TV", false), KynthosUi.wrap());
        in.addView(logo(a, api, game, name == null ? "" : KynthosText.cleanTitle(name)), KynthosUi.wrap());
        TextView padLine = KynthosBlocks.text(a, ControllerLine.PHONE_LEAD + ControllerLine.PHONE_REST, 3f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        LinearLayout.LayoutParams pp = KynthosUi.matchWidth();
        pp.topMargin = KynthosBlocks.cqw(a, 2);
        in.addView(padLine, pp);
        TextView hereBtn = KynthosBlocks.button(a, "▶ Play here instead", true);
        TextView stopBtn = KynthosBlocks.button(a, "■ Stop", false);
        hereBtn.setOnClickListener(v -> playHere.run());
        stopBtn.setOnClickListener(v -> stop.run());
        LinearLayout acts = new LinearLayout(a);
        acts.addView(hereBtn, KynthosUi.grow());
        acts.addView(stopBtn, gap(a));
        LinearLayout.LayoutParams ap = KynthosUi.matchWidth();
        ap.topMargin = KynthosBlocks.cqw(a, 3);
        in.addView(acts, ap);
        box.addView(in, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        box.setOnClickListener(v -> open.run());
        KynthosViews.focusable(box);
    }

    private static LinearLayout.LayoutParams gap(Activity a) {
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.setMarginStart(KynthosBlocks.cqw(a, 2));
        return lp;
    }

    /** .in: 5cqw from the sides, 3cqw above the bottom. */
    private static LinearLayout inner(Activity a) {
        LinearLayout in = new LinearLayout(a);
        in.setOrientation(LinearLayout.VERTICAL);
        in.setPadding(KynthosBlocks.cqw(a, 5), 0, KynthosBlocks.cqw(a, 5), KynthosBlocks.cqw(a, 3));
        return in;
    }

    /** .live: a dark pill with the accent dot. */
    private static View liveChip(Activity a, String text, boolean mixedCase) {
        LinearLayout chip = new LinearLayout(a);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setBackground(KynthosBlocks.shape(Color.argb(115, 0, 0, 0), 0, 4, a));
        chip.setPadding(KynthosBlocks.cqw(a, 2.6f), KynthosBlocks.cqw(a, 1), KynthosBlocks.cqw(a, 2.6f), KynthosBlocks.cqw(a, 1));
        View dot = new View(a);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(KynthosUi.ACCENT);
        dot.setBackground(d);
        int s = KynthosBlocks.cqw(a, 1.8f);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(s, s);
        dp.setMarginEnd(KynthosBlocks.cqw(a, 1.6f));
        chip.addView(dot, dp);
        chip.addView(KynthosBlocks.text(a, text, 3.2f, mixedCase ? KynthosUi.TEXT : KynthosUi.OK, mixedCase ? KynthosUi.Weight.REGULAR : KynthosUi.Weight.MONO));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = KynthosBlocks.cqw(a, 2.4f);
        LinearLayout wrap = new LinearLayout(a);
        wrap.addView(chip, lp);
        return wrap;
    }

    /** The game's logo (13cqw high), or its name in bold when the PC has no logo for it. */
    private static View logo(Activity a, KynthosApi api, KynthosApi.LibraryEntry game, String title) {
        FrameLayout box = new FrameLayout(a);
        TextView name = KynthosBlocks.text(a, KynthosText.cleanTitle(title == null ? "" : title), 6f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        name.setMaxLines(2);
        name.setVisibility(View.GONE);
        ImageView logo = new ImageView(a);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_START);
        logo.setMaxWidth(KynthosBlocks.cqw(a, 70));
        FocalCrop.applyLogoStyle(logo, game != null ? game.logo_style : null);
        box.addView(logo, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, KynthosBlocks.cqw(a, 13)));
        box.addView(name);
        if (game == null || game.game_key == null) {
            logo.setVisibility(View.GONE);
            name.setVisibility(View.VISIBLE);
        } else {
            KynthosImages.load(a, api, KynthosApi.artPath(game.game_key, "logo", LOGO_WIDTH_PX), logo, LOGO_WIDTH_PX, () -> {
                logo.setVisibility(View.GONE);
                name.setVisibility(View.VISIBLE);
            });
        }
        return box;
    }

    /** The game's hero art with the card's fade over it. */
    private static void addHero(Activity a, KynthosApi api, FrameLayout box, KynthosApi.LibraryEntry game) {
        ImageView image = new ImageView(a);
        FocalCrop.apply(image, game != null ? game.focus : null);
        image.setBackgroundColor(KynthosUi.SURFACE_2);
        box.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (game != null) {
            KynthosImages.load(a, api, KynthosApi.artPath(game.game_key, "hero", HERO_WIDTH_PX), image, HERO_WIDTH_PX);
        }
        View shade = new View(a);
        shade.setBackground(fade(new int[]{Color.argb(26, 7, 6, 10), Color.TRANSPARENT, Color.argb(217, 7, 6, 10), KynthosUi.PAGE},
                new float[]{0f, 0.30f, 0.78f, 1f}));
        box.addView(shade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** The Windows Desktop entry: one card at the end of the list that streams the PC's whole screen. */
    static LinearLayout desktopCard(Activity a, String displayName, boolean live, Runnable open) {
        String name = KynthosLaunch.shownName(displayName, "Windows Desktop");
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.4f);
        card.setPadding(p, p, p, p);
        TextView ico = KynthosBlocks.text(a, "▣", 3.6f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        ico.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{DESKTOP_FROM, DESKTOP_TO});
        g.setCornerRadius(KynthosBlocks.cqw(a, 2.6f));
        ico.setBackground(g);
        card.addView(ico, new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 10), KynthosBlocks.cqw(a, 10)));
        LinearLayout text = new LinearLayout(a);
        text.setOrientation(LinearLayout.VERTICAL);
        text.addView(KynthosBlocks.text(a, name, 3.6f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        text.addView(KynthosBlocks.text(a, live ? "streaming now" : "stream the PC's screen", 3.1f,
                live ? KynthosUi.ACCENT : KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        LinearLayout.LayoutParams tp = KynthosUi.grow();
        tp.setMarginStart(KynthosBlocks.cqw(a, 3));
        card.addView(text, tp);
        KynthosViews.focusable(card);
        card.setContentDescription(name);
        card.setOnClickListener(v -> open.run());
        return card;
    }
}
