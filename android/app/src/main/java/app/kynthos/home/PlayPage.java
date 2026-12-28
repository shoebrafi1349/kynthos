package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The lower half of the round 88 Play page (approved 2026-11-30): the "Your games" title with its Recent | A to Z
 * switch, and the grid cells, 2:3 covers with the name and when each was last played. The hero is {@link PlayHero},
 * the chips are {@link PlayChips}; {@link KynthosActivity} passes in what each tap does.
 */
final class PlayPage {
    /** The two orders of the grid, in the order of the switch. */
    static final String[] SORT_LABELS = {"Recent", "A to Z"};

    private static final int COVER_RADIUS_DP = 18;

    private PlayPage() {}

    /** The switch's position for a saved order (anything but A to Z is Recent). */
    static int sortIndex(PlaySort.Mode mode) {
        return mode == PlaySort.Mode.A_TO_Z ? 1 : 0;
    }

    /** The order for a switch position. */
    static PlaySort.Mode sortMode(int index) {
        return index == 1 ? PlaySort.Mode.A_TO_Z : PlaySort.Mode.RECENT;
    }

    /** "Your games" on the left, the segmented Recent | A to Z on the right. */
    static View gamesTitle(Activity a, PlaySort.Mode mode, KynthosUi.OnPick onPick) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = KynthosUi.text(a, "Your games", 18, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(KynthosBlocks.seg(a, SORT_LABELS, sortIndex(mode), onPick));
        return row;
    }

    /** Collection filter chips above the games grid; hidden on TV or when no collections are visible. */
    static View collectionChips(Activity a, int totalGames, java.util.List<CollectionChips.Chip> visible,
                                String selectedId, CollectionChips.OnSelect onSelect) {
        return CollectionChips.row(a, totalGames, visible, selectedId, onSelect);
    }

    /**
     * One grid cell: the 2:3 cover (shown whole, never cropped) with a hairline, a chip when it is the running
     * game, then its name and when it was last played. {@code chip} is null for a game that is not running.
     */
    static View cell(Activity a, KynthosApi api, KynthosApi.LibraryEntry game, KynthosApi.PlayedGame played, int widthPx, String chip) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);

        FrameLayout art = new FrameLayout(a);
        art.setBackgroundColor(KynthosUi.SURFACE_2);
        PlayTiles.roundPx(art, KynthosUi.dp(a, COVER_RADIUS_DP));
        ImageView img = new ImageView(a);
        img.setScaleType(ImageView.ScaleType.FIT_XY); // the box is the art's own 2:3
        boolean missing = GameFinds.isMissing(game);
        if (missing) {
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0f);
            img.setColorFilter(new ColorMatrixColorFilter(cm));
            img.setAlpha(0.45f);
        }
        art.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        KynthosImages.load(a, api, KynthosApi.artPath(game.game_key, "portrait", widthPx), img, widthPx);
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            art.setForeground(KynthosUi.rounded(Color.TRANSPARENT, Color.argb(41, 255, 255, 255), COVER_RADIUS_DP, a));
        }
        if (missing) art.addView(chipView(a, "Not on this PC"));
        else if (chip != null) art.addView(chipView(a, chip));
        else if (game.update != null) art.addView(PlayTiles.badge(a, "UPDATE"));
        box.addView(art, new LinearLayout.LayoutParams(widthPx, PlayTiles.coverHeight(widthPx)));

        TextView name = KynthosUi.text(a, KynthosText.cleanTitle(game.title), 12, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        if (missing) name.setAlpha(0.65f);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = KynthosUi.dp(a, 7);
        box.addView(name, np);
        box.addView(KynthosUi.text(a, ago(played), 11, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1),
                new LinearLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.setContentDescription(game.title);
        KynthosMotion.press(box, art);
        return box;
    }

    /** "today", "yesterday", a weekday or a date; "Not played yet" for a new game. */
    static String ago(KynthosApi.PlayedGame played) {
        if (played == null || played.last_played == null) return "Not played yet";
        String when = Widgets.when(played.last_played);
        return when.isEmpty() ? "" : Character.toUpperCase(when.charAt(0)) + when.substring(1);
    }

    private static View chipView(Activity a, String text) {
        TextView t = KynthosUi.text(a, text, 10, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        t.setBackground(KynthosUi.rounded(Color.argb(170, 0, 0, 0), Color.argb(46, 255, 255, 255), 99, a));
        t.setPadding(KynthosUi.dp(a, 8), KynthosUi.dp(a, 4), KynthosUi.dp(a, 8), KynthosUi.dp(a, 4));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        lp.setMargins(KynthosUi.dp(a, 8), KynthosUi.dp(a, 8), 0, 0);
        t.setLayoutParams(lp);
        return t;
    }
}
