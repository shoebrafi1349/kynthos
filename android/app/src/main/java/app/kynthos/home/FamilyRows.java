package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The Family home's app rows (round 53): every visible app row of the launcher's layout, with
 * no Add buttons (hold OK on an app opens today's options: Move to row has New row, Edit this row has Pick
 * apps). Only the focused row shows in full; the next one peeks from below, faded; rows above slide away.
 * The focused row always sits in the same place ({@link FamilyLayout#rowTop}). No game tiles here.
 */
final class FamilyRows {
    /** What this home calls the Favorites row. */
    static final String APPS_LABEL = "Your apps";

    static final float WIDTH = 88f;
    private static final float CARD_W = 15f;
    private static final float GAP = 1.8f;
    private static final float PEEK_ALPHA = 0.55f;
    private static final long SLIDE_MS = 600;
    static final String TONIGHT_ID = "tonight";

    /** One built row: its view, its tiles in order, and the tile to return to. */
    static final class Row {
        final String id;
        final Fade view;
        final List<View> tiles = new ArrayList<>();
        /** The row's name, hidden while the row only peeks so it never runs into the focused row's app names (N2). */
        View title;
        int remembered;

        Row(String id, Fade view) {
            this.id = id;
            this.view = view;
        }
    }

    private final HomeHost host;
    private final TvUi ui;
    private final List<Row> rows = new ArrayList<>();
    private TonightRow tonight;
    private FrameLayout stage;
    private int focused;

    FamilyRows(HomeHost host) {
        this.host = host;
        this.ui = host.ui();
    }

    /** Round 64: the Tonight row sits second, under the first apps row (Watch / Play, reasons, Ask for another). */
    void setTonight(TonightRow tonight) {
        this.tonight = tonight;
    }

    List<Row> rows() {
        return rows;
    }

    int focusedRow() {
        return focused;
    }

    /** Removes the old rows and builds every visible app row again (after any layout change). */
    void rebuild(FrameLayout stage, int index) {
        this.stage = stage;
        List<String> oldIds = new ArrayList<>();
        for (Row r : rows) {
            stage.removeView(r.view);
            oldIds.add(r.id);
        }
        int[] memory = new int[rows.size()];
        for (int i = 0; i < rows.size(); i++) memory[i] = rows.get(i).remembered;
        rows.clear();
        LauncherStore store = host.store();
        for (LauncherStore.Row r : store.rows) {
            if (!"apps".equals(r.kind) || !r.visible) continue;
            Row built = build(r);
            if (built == null) continue;
            int old = oldIds.indexOf(r.id);
            if (old >= 0) built.remembered = Math.min(memory[old], built.tiles.size() - 1);
            rows.add(built);
        }
        Row tn = buildTonight();
        if (tn != null) {
            int old = oldIds.indexOf(TONIGHT_ID);
            if (old >= 0) tn.remembered = Math.min(memory[old], tn.tiles.size() - 1);
            rows.add(FamilyLayout.tonightIndex(rows.size()), tn);
        }
        int at = index;
        for (Row r : rows) {
            stage.addView(r.view, at++, new FrameLayout.LayoutParams(ui.cq(WIDTH), ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        focused = Math.max(0, Math.min(focused, rows.size() - 1));
        place(false);
    }

    /** The Tonight row in the same frame as the app rows, or null while it has nothing to show. */
    private Row buildTonight() {
        if (tonight == null) return null;
        View section = tonight.build();
        if (!(section instanceof ViewGroup)) return null;
        Fade frame = new Fade(ui.a());
        frame.setClipChildren(false);
        frame.setPivotX(0f);
        frame.setPivotY(0f);
        float s = FamilyLayout.rowScale();
        frame.setScaleX(s);
        frame.setScaleY(s);
        frame.addView(section, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Row row = new Row(TONIGHT_ID, frame);
        TonightRow.collectTiles(section, row.tiles);
        if (row.tiles.isEmpty()) return null;
        // The head (label and switch) hides while the row only peeks; the first card, not the switch, takes the focus.
        row.title = ((ViewGroup) section).getChildAt(0);
        row.remembered = TonightRow.firstCardIndex(row.tiles);
        return row;
    }

    private Row build(LauncherStore.Row r) {
        List<String> pkgs = host.store().placed.get(r.id);
        if (pkgs == null || pkgs.isEmpty()) return null;
        Fade frame = new Fade(ui.a());
        frame.setClipChildren(false);
        frame.setPivotX(0f);
        frame.setPivotY(0f);
        float s = FamilyLayout.rowScale();
        frame.setScaleX(s);
        frame.setScaleY(s);
        LinearLayout col = new LinearLayout(ui.a());
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        TextView titleView = null;
        if (r.showTitle) {
            String name = LauncherStore.FAVORITES_ID.equals(r.id) ? APPS_LABEL : r.title;
            TextView title = ui.text(name, 1.62f, (TvUi.TEXT & 0x00FFFFFF) | (230 << 24), KynthosUi.Weight.MEDIUM, 1);
            title.setShadowLayer(ui.cq(0.8f), 0, ui.cq(0.1f), Color.argb(153, 0, 0, 0));
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.bottomMargin = ui.cq(1.9f);
            col.addView(title, tp);
            titleView = title;
        }
        HorizontalScrollView strip = new HorizontalScrollView(ui.a());
        strip.setHorizontalScrollBarEnabled(false);
        strip.setFocusable(false);
        strip.setClipChildren(false);
        strip.setClipToPadding(false);
        // Room for the focused card's lift and ring, which the strip would otherwise cut.
        int room = ui.cq(1.2f);
        strip.setPadding(room, room, room, room);
        LinearLayout items = new LinearLayout(ui.a());
        items.setClipChildren(false);
        items.setClipToPadding(false);
        strip.addView(items, new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.leftMargin = -room;
        sp.topMargin = -room;
        col.addView(strip, sp);
        frame.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Row row = new Row(r.id, frame);
        row.title = titleView;
        // Edit this row: Card size S, M or L scales the cards; Cards: Icon makes them narrower, the app's icon on
        // its own colour (the old rows' 9.5 by 7.3 against 13 by 7.3 for a banner).
        boolean icons = "icon".equals(r.cards);
        int cardH = Math.round(ui.cq(CARD_W) * 9f / 16f * r.scale());
        int cardW = icons ? Math.round(cardH * 9.5f / 7.3f) : Math.round(ui.cq(CARD_W) * r.scale());
        for (String pkg : pkgs) {
            if (LauncherStore.isGameTile(pkg)) continue; // the Family home has no games
            if (!LauncherStore.KYNTHOS_TILE.equals(pkg) && !host.store().apps.containsKey(pkg)) continue;
            View card = host.appTile(pkg, icons);
            if (card == null) continue;
            ringOnFocus(card);
            LinearLayout cell = new LinearLayout(ui.a());
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setClipChildren(false);
            int w = cardW;
            cell.addView(card, new LinearLayout.LayoutParams(w, cardH));
            String label = LauncherStore.KYNTHOS_TILE.equals(pkg) ? "Kynthos" : host.store().label(pkg);
            int restName = (TvUi.TEXT & 0x00FFFFFF) | (178 << 24);
            TextView name = ui.text(label, 1.62f, restName, KynthosUi.Weight.MEDIUM, 1);
            name.setShadowLayer(ui.cq(0.6f), 0, ui.cq(0.1f), Color.argb(178, 0, 0, 0));
            name.setPadding(ui.cq(0.3f), 0, 0, 0);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
            np.topMargin = ui.cq(1f);
            cell.addView(name, np);
            View.OnFocusChangeListener was = card.getOnFocusChangeListener();
            card.setOnFocusChangeListener((v, has) -> {
                if (was != null) was.onFocusChange(v, has);
                name.setTextColor(has ? TvUi.TEXT : restName);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (items.getChildCount() > 0) lp.leftMargin = ui.cq(GAP);
            items.addView(cell, lp);
            row.tiles.add(card);
        }
        return row.tiles.isEmpty() ? null : row;
    }

    /** The focus ring and lift of the approved page, in place of the old home's ring. */
    private void ringOnFocus(View card) {
        if (!(card instanceof FrameLayout)) return;
        FrameLayout f = (FrameLayout) card;
        // The app being moved keeps its outline (drawn grown) in TvUi.DAY; any other card drops the old ring.
        boolean beingMoved = host.movingApp() && card.getScaleX() > 1f;
        if (beingMoved) {
            GradientDrawable moveRing = new GradientDrawable();
            moveRing.setStroke(ui.cq(0.35f), TvUi.DAY);
            moveRing.setCornerRadius(ui.cq(TvUi.CORNER));
            f.setForeground(moveRing);
        } else {
            f.setForeground(null);
        }
        // The ring sits just outside the banner, its corners following the banner's (the page's outer box-shadow
        // ring). Drawn inside the card it crossed the banner's corners (seen on the TV).
        int stroke = ui.cq(0.26f);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(TvUi.CORNER) + stroke);
        d.setColor(Color.TRANSPARENT);
        d.setStroke(stroke, TvUi.ringColor());
        View ring = new View(f.getContext());
        ring.setBackground(d);
        ring.setAlpha(0f);
        f.setClipChildren(false);
        f.setClipToOutline(false);
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        rp.setMargins(-stroke, -stroke, -stroke, -stroke);
        f.addView(ring, rp);
        f.setOnFocusChangeListener((v, has) -> TvMotion.focusAppTile(v, ring, has, ui));
    }

    /** The row a view is in, or -1. */
    int rowOf(View v) {
        for (View p = v; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) {
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).view == p) return i;
        }
        return -1;
    }

    /** Focus moved into row {@code i} at {@code tile}: remember it, and slide the rows if the row changed. */
    void onFocus(int i, View tile) {
        if (i < 0 || i >= rows.size()) return;
        Row r = rows.get(i);
        int at = r.tiles.indexOf(tile);
        if (at >= 0) r.remembered = at;
        if (i == focused) return;
        focused = i;
        place(true);
    }

    /** Puts the focus on row {@code i}'s remembered tile ({@code first}: its first tile). False if there is no such row. */
    boolean focus(int i, boolean first) {
        if (i < 0 || i >= rows.size()) return false;
        Row r = rows.get(i);
        if (first) r.remembered = 0;
        View t = r.tiles.get(Math.max(0, Math.min(r.remembered, r.tiles.size() - 1)));
        return t.requestFocus();
    }

    /** Remembered tile index in row {@code i}, or 0. */
    int remembered(int i) {
        return i >= 0 && i < rows.size() ? rows.get(i).remembered : 0;
    }

    /** Moves every row to where it belongs for the focused row, fading the peek row and hiding the others. */
    void place(boolean animate) {
        float left = ui.cq(FamilyLayout.rowsLeft());
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            float y = ui.cq(FamilyLayout.rowTop(i, focused));
            FamilyLayout.RowState state = FamilyLayout.rowState(i, focused);
            float alpha = state == FamilyLayout.RowState.FULL ? 1f : state == FamilyLayout.RowState.PEEK ? PEEK_ALPHA : 0f;
            r.view.setFade(state == FamilyLayout.RowState.PEEK);
            if (r.title != null) r.title.animate().alpha(state == FamilyLayout.RowState.PEEK ? 0f : 1f)
                    .setDuration(animate && !TvMotion.reduced ? SLIDE_MS : 0L).start();
            r.view.setX(left);
            if (animate && !TvMotion.reduced) {
                r.view.animate().cancel();
                r.view.animate().y(y).alpha(alpha).setDuration(SLIDE_MS).setInterpolator(TvMotion.EASE).start();
            } else {
                r.view.animate().cancel();
                r.view.setY(y);
                r.view.setAlpha(alpha);
            }
        }
    }

    /** A row frame that can fade out its lower part, like the page's peek mask (solid to 20%, gone by 40%). */
    static final class Fade extends FrameLayout {
        private final Paint mask = new Paint();
        private boolean fade;

        Fade(Context c) {
            super(c);
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            setWillNotDraw(false);
        }

        void setFade(boolean on) {
            if (on == fade) return;
            fade = on;
            invalidate();
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            if (!fade || getHeight() == 0) {
                super.dispatchDraw(canvas);
                return;
            }
            int save = canvas.saveLayer(0, 0, getWidth(), getHeight(), null);
            super.dispatchDraw(canvas);
            float h = getHeight();
            mask.setShader(new LinearGradient(0, 0, 0, h, new int[]{Color.BLACK, Color.BLACK, Color.TRANSPARENT},
                    new float[]{0f, 0.2f, 0.4f}, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, getWidth(), h, mask);
            canvas.restoreToCount(save);
        }
    }
}
