package app.kynthos.home;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.List;

/**
 * The art picker of a game's page (round 57 "pics" sheet): Cover, Wide, Square, Hero and Logo, a note about
 * SteamGridDB, and the pictures SteamGridDB offers for the chosen shape in a three column grid. A tap saves it on the PC,
 * so the TV, the widgets and the PC app show the same choice.
 */
final class GamePicsSheet {
    private static final String[] LABELS = {"Cover", "Wide", "Square", "Hero", "Logo"};
    private static final String[] SHAPES = {"portrait", "landscape", "square", "hero", "logo"};
    private static final int COLUMNS = 3;
    private static final int FIRST_SHOWN = 6;

    private final Activity activity;
    private final KynthosApi api;
    private final KynthosApi.LibraryEntry game;
    private final Runnable changed;
    private final LinearLayout body;
    private BottomSheetDialog dialog;
    private LinearLayout segHost;
    private LinearLayout grid;
    private int shape;
    private List<KynthosApi.ArtCandidate> candidates;

    static void open(Activity activity, KynthosApi api, KynthosApi.LibraryEntry game, Runnable changed) {
        new GamePicsSheet(activity, api, game, changed).show();
    }

    private GamePicsSheet(Activity activity, KynthosApi api, KynthosApi.LibraryEntry game, Runnable changed) {
        this.activity = activity;
        this.api = api;
        this.game = game;
        this.changed = changed;
        this.body = new LinearLayout(activity);
    }

    private void show() {
        dialog = KynthosBlocks.sheet(activity, body);
        body.addView(KynthosBlocks.text(activity, "Pictures", 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        segHost = new LinearLayout(activity);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = KynthosBlocks.cqw(activity, 1.5f);
        sp.bottomMargin = KynthosBlocks.cqw(activity, 3);
        body.addView(segHost, sp);
        TextView note = KynthosBlocks.text(activity, "From game pictures online, or your own. The TV, widgets and the PC app use the same choice.",
                3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        note.setLineSpacing(0, 1.4f);
        LinearLayout.LayoutParams np = KynthosUi.matchWidth();
        np.topMargin = KynthosBlocks.cqw(activity, 2);
        np.bottomMargin = KynthosBlocks.cqw(activity, 2);
        body.addView(note, np);
        grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.VERTICAL);
        body.addView(grid, KynthosUi.matchWidth());
        drawSeg();
        dialog.show();
        load();
    }

    private void drawSeg() {
        segHost.removeAllViews();
        segHost.addView(KynthosBlocks.seg(activity, LABELS, shape, i -> {
            shape = i;
            drawSeg();
            load();
        }));
    }

    private void load() {
        int asked = shape;
        candidates = null;
        grid.removeAllViews();
        grid.addView(KynthosBlocks.text(activity, "Looking for game pictures...", 3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        KynthosTasks.run(activity, () -> api.artCandidates(game.game_key, SHAPES[asked]), list -> {
            if (asked != shape || !dialog.isShowing()) return;
            candidates = list;
            drawGrid();
        });
    }

    private void drawGrid() {
        grid.removeAllViews();
        if (candidates == null || candidates.isEmpty()) {
            grid.addView(KynthosBlocks.text(activity, "No " + LABELS[shape].toLowerCase(java.util.Locale.US) + " picture was found for this game.",
                    3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
            return;
        }
        int gap = KynthosBlocks.cqw(activity, 1.6f);
        int cell = (activity.getResources().getDisplayMetrics().widthPixels - 2 * KynthosBlocks.cqw(activity, 5) - (COLUMNS - 1) * gap) / COLUMNS;
        int first = Math.min(FIRST_SHOWN, candidates.size());
        addThumbRows(grid, 0, first, cell, gap);
        if (candidates.size() > first) {
            // The prototype shows the grid alone; the rest wait behind one named row.
            LinearLayout rest = SetBlocks.more(activity, grid, "More pictures (" + (candidates.size() - first) + ")");
            addThumbRows(rest, first, candidates.size(), cell, gap);
        }
    }

    /** Thumbnails {@code from} to {@code to} in rows of {@link #COLUMNS} square cells. */
    private void addThumbRows(LinearLayout into, int from, int to, int cell, int gap) {
        int shownCount = to;
        for (int i = from; i < shownCount; i += COLUMNS) {
            LinearLayout row = KynthosUi.row(activity);
            for (int j = i; j < i + COLUMNS; j++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cell, cell);
                if (j > i) lp.setMarginStart(gap);
                if (j >= shownCount) {
                    row.addView(new View(activity), lp);
                    continue;
                }
                row.addView(thumb(candidates.get(j), cell), lp);
            }
            LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
            if (i > 0) rp.topMargin = gap;
            into.addView(row, rp);
        }
    }

    private ImageView thumb(KynthosApi.ArtCandidate c, int cell) {
        ImageView image = new ImageView(activity);
        // The logo is drawn to fit, so it keeps its own shape; the others fill the square.
        boolean logo = "logo".equals(SHAPES[shape]);
        image.setScaleType(logo ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
        image.setBackground(KynthosBlocks.shape(0x14FFFFFF, 0, 1.6f, activity));
        PlayTiles.round(image, activity);
        KynthosImages.load(activity, api, c.thumb != null ? c.thumb : c.url, image, cell);
        KynthosViews.focusable(image);
        image.setOnClickListener(v -> save(c));
        return image;
    }

    private void save(KynthosApi.ArtCandidate c) {
        String chosen = SHAPES[shape];
        KynthosTasks.run(activity, () -> {
            if ("portrait".equals(chosen)) api.setCover(game.game_key, c.url);
            else api.setArt(game.game_key, chosen, c.url);
            return null;
        }, r -> {
            KynthosImages.forget(KynthosApi.artPath(game.game_key, chosen, 0));
            if (game.cover != null) KynthosImages.forget(game.cover);
            KynthosTasks.toast(activity, LABELS[shape] + " saved");
            dialog.dismiss();
            changed.run();
        });
    }
}
