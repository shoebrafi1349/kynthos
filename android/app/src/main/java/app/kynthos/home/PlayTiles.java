package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Outline;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The game tiles of the Play tab (round 57 .g): a 2:3 cover with no caption, and the first game as a wide 920:430
 * banner with its name and "yesterday, 38 h" over a fade. Sizes are cqw through {@link KynthosBlocks}.
 */
final class PlayTiles {
    static final float GAP_CQW = 2.6f;
    private static final float RADIUS_CQW = 2.6f;
    private static final int TILE_BG = Color.parseColor("#15111B");
    private static final float WIDE_RATIO = 430f / 920f;

    private PlayTiles() {}

    /** Clips a view to the tile's rounded corners. */
    static void round(View v, Activity a) {
        // The round 79 look draws its tiles and borders at RADIUS_INNER: the picture is clipped to the same corner, so
        // the border and the picture meet exactly (a smaller clip let the border's corners show past the picture).
        roundPx(v, PhoneTheme.isV79(a) ? KynthosUi.dp(a, KynthosUi.RADIUS_INNER) : KynthosBlocks.cqw(a, RADIUS_CQW));
    }

    /** Clips {@code v} to a rounded rectangle of {@code r} pixels. */
    static void roundPx(View v, float r) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
        v.setClipToOutline(true);
    }

    /** The tile's width for a grid of {@code columns}: 5cqw of margin each side and a 2.6cqw gap. */
    static int cellWidth(Activity a, int columns) {
        int screen = a.getResources().getDisplayMetrics().widthPixels;
        return Math.round((screen - 2 * KynthosBlocks.cqw(a, 5) - (columns - 1) * KynthosBlocks.cqw(a, GAP_CQW)) / (float) columns);
    }

    /** Full inner width: 100cqw less the 5cqw margins. */
    static int fullWidth(Activity a) {
        return a.getResources().getDisplayMetrics().widthPixels - 2 * KynthosBlocks.cqw(a, 5);
    }

    /** .g: the cover alone, 2:3, with the UPDATE badge over its corner. The tag is left to the caller. */
    static FrameLayout cover(Activity a, KynthosApi api, KynthosApi.LibraryEntry game, int widthPx) {
        FrameLayout tile = new FrameLayout(a);
        tile.setBackgroundColor(TILE_BG);
        round(tile, a);
        ImageView img = new ImageView(a);
        img.setScaleType(ImageView.ScaleType.FIT_XY); // the box is the art's own 2:3; covers stay whole
        tile.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        KynthosImages.load(a, api, KynthosApi.artPath(game.game_key, "portrait", widthPx), img, widthPx);
        if (game.update != null) tile.addView(badge(a, "UPDATE"));
        tile.setContentDescription(game.title);
        return tile;
    }

    /** .g.big: the wide banner of the first game. */
    static FrameLayout wide(Activity a, KynthosApi api, KynthosApi.LibraryEntry game, KynthosApi.PlayedGame played, int widthPx) {
        FrameLayout tile = new FrameLayout(a);
        tile.setBackgroundColor(TILE_BG);
        round(tile, a);
        ImageView img = new ImageView(a);
        FocalCrop.apply(img, game.focus);
        tile.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        KynthosImages.load(a, api, KynthosApi.artPath(game.game_key, "landscape", widthPx), img, widthPx);
        LinearLayout caption = new LinearLayout(a);
        caption.setOrientation(LinearLayout.VERTICAL);
        caption.setPadding(KynthosBlocks.cqw(a, 2.4f), KynthosBlocks.cqw(a, 6), KynthosBlocks.cqw(a, 2.4f), KynthosBlocks.cqw(a, 2));
        caption.setBackground(PlayCards.fade(new int[]{Color.TRANSPARENT, Color.argb(217, 0, 0, 0)}, new float[]{0f, 1f}));
        caption.addView(KynthosBlocks.text(a, KynthosText.cleanTitle(game.title), 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        String line = wideLine(played);
        if (line != null) caption.addView(KynthosBlocks.text(a, line, 3f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR));
        tile.addView(caption, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        if (game.update != null) tile.addView(badge(a, "UPDATE"));
        tile.setContentDescription(game.title);
        return tile;
    }

    /** "yesterday, 38 h", or null when the game was never played. */
    static String wideLine(KynthosApi.PlayedGame p) {
        if (p == null) return null;
        long hours = PlaytimeFormat.wholeHours(p.total_seconds);
        String time = hours >= 1 ? hours + " h" : (p.total_seconds / 60) + " min";
        return p.last_played == null ? time : Widgets.when(p.last_played) + ", " + time;
    }

    /** Height of the wide banner for a given width. */
    static int wideHeight(int widthPx) {
        return Math.round(widthPx * WIDE_RATIO);
    }

    /** Height of a cover for a given width: 2:3. */
    static int coverHeight(int widthPx) {
        return Math.round(widthPx * 1.5f);
    }

    /** .g .badge: a small mono accent label at the top left. */
    static TextView badge(Activity a, String label) {
        TextView t = KynthosBlocks.text(a, label, 2.6f, KynthosUi.ON_ACCENT, KynthosUi.Weight.MONO);
        t.setPadding(KynthosBlocks.cqw(a, 1.6f), KynthosBlocks.cqw(a, 0.6f), KynthosBlocks.cqw(a, 1.6f), KynthosBlocks.cqw(a, 0.6f));
        t.setBackground(KynthosBlocks.shape(KynthosUi.ACCENT, 0, 2, a));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        lp.setMargins(KynthosBlocks.cqw(a, 2), KynthosBlocks.cqw(a, 2), 0, 0);
        t.setLayoutParams(lp);
        return t;
    }
}
