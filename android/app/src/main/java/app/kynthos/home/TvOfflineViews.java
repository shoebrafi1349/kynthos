package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * The parts of the TV offline screens (round 17, frames 1a to 1c) that are drawn from saved data: the
 * dimmed poster grid, the dimmed download rows and the two route buttons. What to show for which state
 * is decided in {@link TvOffline}; {@link PcOffView} owns the banner and the re-checking.
 */
final class TvOfflineViews {
    private static final int COLUMNS = 6;
    private static final float DIM = 0.62f;
    private static final float ROW_DIM = 0.8f;

    /** What a saved poster does when it is pressed. */
    interface OnGame {
        void pressed(KynthosApi.LibraryEntry game);
    }

    private TvOfflineViews() {}

    /** Stream settings and PCs and pairing: both work without the PC. */
    static View routes(Activity a, TvUi ui) {
        LinearLayout row = new LinearLayout(a);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        // Room above and below for a focused button to grow.
        row.setPadding(0, ui.cq(0.6f), 0, ui.cq(0.6f));
        addRoute(a, ui, row, TvOffline.ROUTE_STREAM, app.kynthos.stream.preferences.StreamSettings.class);
        addRoute(a, ui, row, TvOffline.ROUTE_PAIRING, app.kynthos.stream.PcView.class);
        return row;
    }

    private static void addRoute(Activity a, TvUi ui, LinearLayout row, String label, Class<?> target) {
        TextView b = ui.button(label);
        b.setOnClickListener(v -> a.startActivity(new Intent(a, target)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (row.getChildCount() > 0) lp.setMarginStart(ui.cq(1.2f));
        row.addView(b, lp);
    }

    /** The saved library: a dimmed poster grid, then the routes, in one list that scrolls under the banner. */
    static View library(Activity a, TvUi ui, KynthosApi api, List<KynthosApi.LibraryEntry> games, OnGame onGame) {
        LinearLayout box = box(a, ui);
        int gapPx = ui.cq(1.3f);
        int w = (ui.screenW - ui.cq(8) - gapPx * (COLUMNS - 1)) / COLUMNS;
        int h = Math.round(w * 3f / 2f);
        GridLayout grid = new GridLayout(a);
        grid.setColumnCount(COLUMNS);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        for (KynthosApi.LibraryEntry g : games) {
            TvUi.Tile t = ui.tile(w, h, g.title);
            KynthosImages.load(a, api, KynthosApi.artPath(g.game_key, "portrait", w), t.image, w);
            t.view.setOnClickListener(v -> onGame.pressed(g));
            t.view.setOnFocusChangeListener(dimmed(t.view.getOnFocusChangeListener(), DIM));
            t.view.setAlpha(DIM);
            grid.addView(t.view, cell(w, h, gapPx, grid.getChildCount()));
        }
        box.addView(grid);
        box.addView(routes(a, ui), below(ui));
        return scroller(a, ui, box);
    }

    private static LinearLayout box(Activity a, TvUi ui) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(0, ui.cq(1f), 0, ui.cq(4f));
        return box;
    }

    private static ScrollView scroller(Activity a, TvUi ui, LinearLayout box) {
        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        scroll.addView(box);
        return scroll;
    }

    private static LinearLayout.LayoutParams below(TvUi ui) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.cq(1.5f);
        return lp;
    }

    private static GridLayout.LayoutParams cell(int w, int h, int gapPx, int index) {
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = w;
        lp.height = h;
        lp.setMargins(index % COLUMNS == 0 ? 0 : gapPx, index < COLUMNS ? 0 : gapPx, 0, 0);
        return lp;
    }

    /** The tile's own focus look, plus full brightness while it is focused (the grid is dimmed). */
    private static View.OnFocusChangeListener dimmed(View.OnFocusChangeListener own, float dim) {
        return (v, has) -> {
            if (own != null) own.onFocusChange(v, has);
            v.setAlpha(has ? 1f : dim);
        };
    }
}
