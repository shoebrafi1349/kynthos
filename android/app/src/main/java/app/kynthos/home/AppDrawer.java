package app.kynthos.home;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * App Drawer for TV (round 30, frame D; round 46 motion):
 * Displays every visible app in a 7-column grid over the colour wash.
 * Favourites first, then alphabetical.
 * Arrows move focus, OK opens the app, Back closes the drawer.
 */
final class AppDrawer {
    private static final int COLS = 7;
    private static final float CARD_ASPECT = 10f / 16f; // 16:10 aspect ratio
    private static final float ROW_GAP_CQ = 2.4f;
    private static final float COL_GAP_CQ = 2.0f;
    private static final float TOTAL_WIDTH_CQ = 84f; // 100 - 8 - 8
    private static final float GROW_ROOM_CQ = 1.2f;
    private static final float ITEM_W_CQ = (TOTAL_WIDTH_CQ - (COLS - 1) * COL_GAP_CQ) / COLS;

    private final Activity activity;
    private final TvUi ui;
    private final Supplier<LauncherStore> storeSource;
    private final Consumer<LauncherStore> adoptStore;
    private final FrameLayout host;
    private final Runnable onClose;

    private FrameLayout root;
    private LinearLayout content;
    private ScrollView scroll;
    private View firstFocusable;
    private final List<View> appCells = new ArrayList<>();

    /**
     * {@code storeSource} gives the launcher's current store (the launcher swaps it when the app list changes);
     * {@code adoptStore} hands a fresher one back when opening the drawer finds apps installed, removed or renamed.
     */
    AppDrawer(Activity activity, TvUi ui, Supplier<LauncherStore> storeSource,
                 Consumer<LauncherStore> adoptStore, FrameLayout host, Runnable onClose) {
        this.activity = activity;
        this.ui = ui;
        this.storeSource = storeSource;
        this.adoptStore = adoptStore;
        this.host = host;
        this.onClose = onClose;
    }

    boolean isShowing() {
        return root != null && root.getVisibility() == View.VISIBLE;
    }

    void show() {
        if (root == null) {
            buildView();
        }
        populateApps();
        root.setVisibility(View.VISIBLE);
        KynthosLayers.of(host).block(root); // N5: the arrows stay in the drawer
        if (firstFocusable != null) {
            firstFocusable.requestFocus();
        }
        animateOpen();
        refreshAppList();
    }

    private LauncherStore store() {
        return storeSource.get();
    }

    /** N6: every open asks the system for the apps again, off the main thread, and redraws only if something changed. */
    private void refreshAppList() {
        KynthosTasks.runQuiet(activity, () -> LauncherStore.load(activity, true), fresh -> {
            if (!isShowing() || fresh.signature().equals(store().signature())) return;
            adoptStore.accept(fresh);
            populateApps();
            if (firstFocusable != null) firstFocusable.requestFocus();
        }, null);
    }

    void hide() {
        if (root == null || root.getVisibility() != View.VISIBLE) return;
        KynthosLayers.of(host).release(root);
        if (TvMotion.reduced || content == null) {
            root.setVisibility(View.GONE);
            if (onClose != null) onClose.run();
            return;
        }

        content.animate().cancel();
        for (View c : appCells) c.animate().cancel();

        content.animate()
                .translationY(ui.cq(5f))
                .scaleX(0.97f)
                .scaleY(0.97f)
                .alpha(0f)
                .setDuration(350)
                .setInterpolator(TvMotion.EASE)
                .withLayer()
                .withEndAction(() -> {
                    root.setVisibility(View.GONE);
                    content.setTranslationY(0f);
                    content.setScaleX(1f);
                    content.setScaleY(1f);
                    content.setAlpha(1f);
                    if (onClose != null) onClose.run();
                })
                .start();
    }

    private void animateOpen() {
        if (content == null) return;
        content.animate().cancel();
        for (View c : appCells) c.animate().cancel();

        if (TvMotion.reduced) {
            content.setTranslationY(0f);
            content.setScaleX(1f);
            content.setScaleY(1f);
            content.setAlpha(1f);
            for (View c : appCells) {
                c.setTranslationY(0f);
                c.setScaleX(1f);
                c.setScaleY(1f);
                c.setAlpha(1f);
            }
            return;
        }

        content.setTranslationY(ui.cq(5f));
        content.setScaleX(0.97f);
        content.setScaleY(0.97f);
        content.setAlpha(0f);

        content.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(700)
                .setInterpolator(TvMotion.EASE)
                .withLayer()
                .start();

        ValueAnimator panelAlpha = ValueAnimator.ofFloat(0f, 1f);
        panelAlpha.setDuration(500);
        panelAlpha.setInterpolator(TvMotion.EASE);
        panelAlpha.addUpdateListener(a -> content.setAlpha((float) a.getAnimatedValue()));
        panelAlpha.start();

        for (int i = 0; i < appCells.size(); i++) {
            View cell = appCells.get(i);
            cell.setTranslationY(ui.cq(3f));
            cell.setScaleX(0.92f);
            cell.setScaleY(0.92f);
            cell.setAlpha(0f);

            long delay = 120L + (long) Math.min(i, TvMotion.STAGGER_CELLS) * 32L;
            cell.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(TvMotion.ENTER_MS)
                .setInterpolator(TvMotion.SPRING)
                .setStartDelay(delay)
                .withLayer()
                .start();

            ValueAnimator cellAlpha = ValueAnimator.ofFloat(0f, 1f);
            cellAlpha.setDuration(500);
            cellAlpha.setInterpolator(TvMotion.EASE);
            cellAlpha.setStartDelay(delay);
            cellAlpha.addUpdateListener(a -> cell.setAlpha((float) a.getAnimatedValue()));
            cellAlpha.start();
        }
    }

    private void buildView() {
        root = new FrameLayout(activity);
        root.setFocusable(false);
        root.setBackgroundColor(TvUi.page(242)); // translucent dark scrim over wash

        // Title and grid container
        content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(ui.cq(TOTAL_WIDTH_CQ + 2 * GROW_ROOM_CQ),
                ViewGroup.LayoutParams.MATCH_PARENT);
        cp.leftMargin = ui.cq(8f - GROW_ROOM_CQ);
        cp.topMargin = ui.cq(11f);
        cp.bottomMargin = ui.cq(5f);

        // Header: "All apps" and subtitle
        TextView title = ui.text("All apps", 2.8f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
        content.addView(title);

        TextView sub = ui.text("", 1.4f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        sub.setTag("drawer:sub");
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = ui.cq(0.3f);
        sp.bottomMargin = ui.cq(2.4f);
        content.addView(sub, sp);

        // Scrollable Grid
        scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFocusable(false);
        LinearLayout grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setTag("drawer:grid");
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        // The focused tile grows 8 percent: room around the grid so the first tile and its label are not clipped.
        grid.setPadding(ui.cq(GROW_ROOM_CQ), ui.cq(GROW_ROOM_CQ), ui.cq(GROW_ROOM_CQ), ui.cq(GROW_ROOM_CQ));
        scroll.addView(grid, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        content.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(content, cp);

        // Bottom right hint: OK open · Back close
        root.addView(buildHint(), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END));

        host.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private View buildHint() {
        LinearLayout hint = new LinearLayout(activity);
        hint.setGravity(Gravity.CENTER_VERTICAL);
        int padH = ui.cq(5f);
        int padB = ui.cq(1.4f);
        hint.setPadding(0, 0, padH, padB);

        hint.addView(hintChip("OK", "open"));
        hint.addView(hintChip("Back", "close"));
        return hint;
    }

    private View hintChip(String key, String what) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView k = ui.info(key, 1.15f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        k.setPadding(ui.cq(0.7f), ui.cq(0.2f), ui.cq(0.7f), ui.cq(0.2f));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(25, 255, 255, 255));
        bg.setStroke(Math.max(1, ui.cq(0.08f)), Color.argb(46, 255, 255, 255));
        bg.setCornerRadius(ui.cq(0.5f));
        k.setBackground(bg);
        row.addView(k);

        TextView w = ui.info(what, 1.25f, (TvUi.TEXT & 0x00FFFFFF) | (153 << 24), KynthosUi.Weight.REGULAR, 1);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        wp.leftMargin = ui.cq(0.5f);
        wp.rightMargin = ui.cq(2.0f);
        row.addView(w, wp);
        return row;
    }

    private void populateApps() {
        LinearLayout grid = root.findViewWithTag("drawer:grid");
        TextView sub = root.findViewWithTag("drawer:sub");
        if (grid == null) return;
        grid.removeAllViews();
        firstFocusable = null;
        appCells.clear();

        LauncherStore store = store();
        List<String> allPkgs = new ArrayList<>(store.apps.keySet());
        List<String> favs = store.placed.get(LauncherStore.FAVORITES_ID);
        List<String> sorted = AppDrawerLogic.sortApps(allPkgs, favs, store.hidden, store.labels);
        sorted = AppDrawerLogic.dropHelpers(sorted, store.labels, pkg -> {
            try {
                return !activity.getPackageManager().getApplicationInfo(pkg, 0).enabled;
            } catch (android.content.pm.PackageManager.NameNotFoundException gone) {
                return true;
            }
        });

        if (sub != null) {
            sub.setText(AppDrawerLogic.subtitle(sorted.size()));
        }

        LinearLayout currentRow = null;
        int itemW = ui.cq(ITEM_W_CQ);
        int itemH = Math.round(itemW * CARD_ASPECT);
        int colGap = ui.cq(COL_GAP_CQ);
        int rowGap = ui.cq(ROW_GAP_CQ);

        for (int i = 0; i < sorted.size(); i++) {
            if (i % COLS == 0) {
                currentRow = new LinearLayout(activity);
                currentRow.setOrientation(LinearLayout.HORIZONTAL);
                currentRow.setClipChildren(false); // or the row cuts the grown tile and its label
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rp.topMargin = rowGap;
                grid.addView(currentRow, rp);
            }
            String pkg = sorted.get(i);
            View cell = buildAppCell(pkg, itemW, itemH);
            appCells.add(cell);
            if (firstFocusable == null) firstFocusable = cell;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(itemW, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i % COLS > 0) lp.leftMargin = colGap;
            currentRow.addView(cell, lp);
        }
    }

    private View buildAppCell(String pkg, int cardW, int cardH) {
        LinearLayout cell = new LinearLayout(activity);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setFocusable(true);
        cell.setClickable(true);

        // 16:10 card box
        FrameLayout card = new FrameLayout(activity);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(ui.cq(1.4f));
        cardBg.setColor(Color.argb(20, 255, 255, 255));
        cardBg.setStroke(Math.max(1, ui.cq(0.08f)), Color.argb(25, 255, 255, 255));
        card.setBackground(cardBg);

        ImageView iconView = new ImageView(activity);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = ui.cq(0.8f);
        iconView.setPadding(pad, pad, pad, pad);
        AppArt.Art art = AppArt.cached(pkg);
        if (art != null && art.banner != null) {
            iconView.setImageBitmap(art.banner);
        } else if (art != null && art.icon != null) {
            iconView.setImageBitmap(art.icon);
        } else {
            AppArt.load(activity, store(), pkg, loaded -> {
                if (loaded != null) {
                    iconView.setImageBitmap(loaded.banner != null ? loaded.banner : loaded.icon);
                }
            });
        }
        card.addView(iconView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Focus ring view overlay
        GradientDrawable focusRing = new GradientDrawable();
        focusRing.setCornerRadius(ui.cq(1.4f));
        focusRing.setColor(Color.argb(0, 0, 0, 0));
        focusRing.setStroke(ui.cq(0.26f), TvUi.ringColor()); // Focus ring

        View ring = new View(activity);
        ring.setBackground(focusRing);
        ring.setAlpha(0f);
        card.addView(ring, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        cell.addView(card, new LinearLayout.LayoutParams(cardW, cardH));

        // Label below card
        String label = store().label(pkg);
        TextView name = ui.text(label, 1.35f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = ui.cq(0.7f);
        cell.addView(name, np);

        cell.setOnFocusChangeListener((v, hasFocus) -> {
            cell.setTranslationY(0f); // a move during the opening stops its slide halfway
            TvMotion.focusAppTile(cell, ring, hasFocus, ui);
        });

        cell.setOnClickListener(v -> {
            Intent intent = store().launchIntent(pkg);
            if (intent != null) {
                hide();
                try {
                    activity.startActivity(intent);
                } catch (Exception e) {
                    KynthosTasks.toast(activity, label + " could not be opened");
                }
            }
        });

        return cell;
    }
}
