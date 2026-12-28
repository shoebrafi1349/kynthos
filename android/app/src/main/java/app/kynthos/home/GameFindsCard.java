package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Play tab discovery card(s) in the TvCard glass style:
 * "Found <title>. Add to Kynthos?" with cover, store name, "+N more", Add / Not now / Never ask
 * (or "Set it up" when host_ready is false), live add steps ("host" -> "art"),
 * and "Ready to play" with "Play now".
 */
final class GameFindsCard {
    private static final float COVER_WIDTH_CQW = 15f;

    interface Actions {
        void onAdd(GameFinds.Find find);
        void onNotNow(GameFinds.Find find);
        void onNeverAsk(GameFinds.Find find);
        void onSetupHost();
        void onPlayReady(GameFinds.AddProgress progress);
        void onRetryFailed(GameFinds.AddProgress progress);
        void onDismissAdd(String id);
    }

    private GameFindsCard() {}

    static boolean hasContent(GameFinds.FoundState state, Set<String> dismissedAddIds) {
        if (state == null) return false;
        if (!GameFinds.validFinds(state).isEmpty()) return true;
        for (GameFinds.AddProgress p : GameFinds.validAdding(state)) {
            if (GameFinds.isAddingInFlight(p) || dismissedAddIds == null || !dismissedAddIds.contains(p.id)) {
                return true;
            }
        }
        return false;
    }

    /** What the card says now: the same key means the same news, so a sheet the person closed stays closed. */
    static String newsKey(GameFinds.FoundState state, Set<String> dismissedAddIds) {
        StringBuilder key = new StringBuilder();
        for (GameFinds.AddProgress p : GameFinds.validAdding(state)) {
            boolean flying = GameFinds.isAddingInFlight(p);
            if (!flying && dismissedAddIds != null && dismissedAddIds.contains(p.id)) continue;
            key.append(p.id).append(flying ? ":adding;" : GameFinds.isReady(p) ? ":ready;" : ":failed;");
        }
        List<GameFinds.Find> finds = GameFinds.validFinds(state);
        if (!finds.isEmpty()) key.append(finds.get(0).id);
        return key.toString();
    }

    /** Closing the sheet by hand: "Not now" for a found game, and a finished add is put away. */
    static void putAway(GameFinds.FoundState state, Set<String> dismissedAddIds, Actions actions) {
        for (GameFinds.AddProgress p : GameFinds.validAdding(state)) {
            if (!GameFinds.isAddingInFlight(p) && !dismissedAddIds.contains(p.id)) actions.onDismissAdd(p.id);
        }
        List<GameFinds.Find> finds = GameFinds.validFinds(state);
        if (!finds.isEmpty()) actions.onNotNow(finds.get(0));
    }

    /** Round 131: on the sheet the pieces stand on the sheet itself, not on cards of their own. */
    private static void ground(Activity a, View card) {
        card.setBackground(PhoneTheme.look() ? null : KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4f, a));
    }

    static View build(Activity a, KynthosApi api, GameFinds.FoundState state, Set<String> dismissedAddIds, Actions actions) {
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        if (state == null) return col;

        for (GameFinds.AddProgress p : GameFinds.validAdding(state)) {
            if (!GameFinds.isAddingInFlight(p) && dismissedAddIds != null && dismissedAddIds.contains(p.id)) {
                continue;
            }
            addCard(a, col, addingCard(a, p, actions));
        }

        List<GameFinds.Find> finds = GameFinds.validFinds(state);
        if (!finds.isEmpty()) {
            GameFinds.Find first = finds.get(0);
            String more = GameFinds.moreFindsText(finds.size() - 1);
            addCard(a, col, findCard(a, api, first, more, state.host_ready, actions));
        }

        KynthosMotion.pressAll(col);
        return col;
    }

    private static void addCard(Activity a, LinearLayout col, View card) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        if (col.getChildCount() > 0) lp.topMargin = KynthosBlocks.cqw(a, 2.4f);
        col.addView(card, lp);
    }

    private static View findCard(Activity a, KynthosApi api, GameFinds.Find find, String moreText,
                                 boolean hostReady, Actions actions) {
        FrameLayout card = new FrameLayout(a);
        ground(a, card);

        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        int p = KynthosBlocks.cqw(a, 3.6f);
        row.setPadding(p, p, p, p);

        row.addView(coverBox(a, api, find));

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        String cleanTitle = KynthosText.cleanTitle(find.title);
        if (cleanTitle.isEmpty()) cleanTitle = "this game";

        TextView headline = KynthosBlocks.text(a, "Found " + cleanTitle + ". Add to Kynthos?", 4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        headline.setMaxLines(2);
        headline.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(headline, KynthosUi.matchWidth());

        LinearLayout meta = KynthosUi.row(a);
        String storeName = GameFinds.storeDisplayName(find.store);
        if (!storeName.isEmpty()) {
            meta.addView(KynthosBlocks.text(a, storeName, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR), KynthosUi.wrap());
        }
        if (!moreText.isEmpty()) {
            TextView more = KynthosBlocks.text(a, moreText, 3.0f, KynthosUi.SHINE, KynthosUi.Weight.MEDIUM);
            LinearLayout.LayoutParams mlp = KynthosUi.wrap();
            if (!storeName.isEmpty()) mlp.setMarginStart(KynthosBlocks.cqw(a, 2.4f));
            meta.addView(more, mlp);
        }
        if (meta.getChildCount() > 0) {
            LinearLayout.LayoutParams mp = KynthosUi.matchWidth();
            mp.topMargin = KynthosBlocks.cqw(a, 0.8f);
            words.addView(meta, mp);
        }

        if (!hostReady) {
            TextView note = KynthosBlocks.text(a, "Streaming host is not ready on this PC.", 3.1f, KynthosUi.WARN, KynthosUi.Weight.REGULAR);
            LinearLayout.LayoutParams np = KynthosUi.matchWidth();
            np.topMargin = KynthosBlocks.cqw(a, 1.4f);
            words.addView(note, np);
        }

        LinearLayout btns = KynthosUi.row(a);
        TextView primary = hostReady
                ? compactButton(a, "Add", true, v -> actions.onAdd(find))
                : compactButton(a, "Set it up", true, v -> actions.onSetupHost());
        TextView notNow = compactButton(a, "Not now", false, v -> actions.onNotNow(find));
        btns.addView(primary, KynthosUi.wrap());
        LinearLayout.LayoutParams nlp = KynthosUi.wrap();
        nlp.setMarginStart(KynthosBlocks.cqw(a, 2f));
        btns.addView(notNow, nlp);

        LinearLayout.LayoutParams bp = KynthosUi.matchWidth();
        bp.topMargin = KynthosBlocks.cqw(a, 2.6f);
        words.addView(btns, bp);

        TextView neverAsk = KynthosBlocks.text(a, "Never ask", 3.1f, KynthosUi.MUTED, KynthosUi.Weight.MEDIUM);
        neverAsk.setPadding(0, KynthosBlocks.cqw(a, 2f), KynthosBlocks.cqw(a, 3f), KynthosBlocks.cqw(a, 0.6f));
        KynthosViews.focusable(neverAsk);
        neverAsk.setOnClickListener(v -> actions.onNeverAsk(find));
        words.addView(neverAsk, KynthosUi.wrap());

        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wp.setMarginStart(KynthosBlocks.cqw(a, 3.4f));
        row.addView(words, wp);

        card.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private static View coverBox(Activity a, KynthosApi api, GameFinds.Find find) {
        int w = KynthosBlocks.cqw(a, COVER_WIDTH_CQW);
        int h = Math.round(w * 1.5f);
        FrameLayout box = new FrameLayout(a);
        box.setBackgroundColor(KynthosUi.SURFACE_2);
        PlayTiles.roundPx(box, KynthosBlocks.cqw(a, 2.2f));
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            box.setForeground(KynthosUi.rounded(Color.TRANSPARENT, KynthosBlocks.LINE, 8, a));
        }

        if (GameFinds.isValidFoundCoverUrl(find.cover)) {
            ImageView img = new ImageView(a);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            KynthosImages.load(a, api, find.cover, img, w);
        } else {
            String initial = GameFinds.isBlank(find.title) ? "?" : find.title.trim().substring(0, 1).toUpperCase(Locale.US);
            TextView letter = KynthosBlocks.text(a, initial, 5.2f, KynthosUi.MUTED, KynthosUi.Weight.BOLD);
            letter.setGravity(Gravity.CENTER);
            box.addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        box.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        return box;
    }

    private static View addingCard(Activity a, GameFinds.AddProgress p, Actions actions) {
        FrameLayout card = new FrameLayout(a);
        ground(a, card);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = KynthosBlocks.cqw(a, 3.6f);
        boolean showClose = !GameFinds.isAddingInFlight(p);
        col.setPadding(pad, pad, showClose ? KynthosBlocks.cqw(a, 9f) : pad, pad);

        String cleanTitle = KynthosText.cleanTitle(p.title);
        if (cleanTitle.isEmpty()) cleanTitle = "Game";

        if (GameFinds.isReady(p)) {
            col.addView(KynthosBlocks.text(a, "Ready to play", 3.2f, KynthosUi.OK, KynthosUi.Weight.SEMIBOLD));
            TextView title = KynthosBlocks.text(a, cleanTitle, 4.1f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
            LinearLayout.LayoutParams tlp = KynthosUi.matchWidth();
            tlp.topMargin = KynthosBlocks.cqw(a, 0.8f);
            col.addView(title, tlp);
            TextView playNow = compactButton(a, "Play now", true, v -> actions.onPlayReady(p));
            LinearLayout.LayoutParams blp = KynthosUi.wrap();
            blp.topMargin = KynthosBlocks.cqw(a, 2.4f);
            col.addView(playNow, blp);
        } else if (GameFinds.isFailed(p)) {
            col.addView(KynthosBlocks.text(a, "Could not add " + cleanTitle, 3.9f, KynthosUi.DANGER, KynthosUi.Weight.SEMIBOLD));
            TextView msg = KynthosBlocks.text(a, GameFinds.stepStatusText(p), 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            LinearLayout.LayoutParams mlp = KynthosUi.matchWidth();
            mlp.topMargin = KynthosBlocks.cqw(a, 1f);
            col.addView(msg, mlp);
            TextView retry = compactButton(a, "Try again", false, v -> actions.onRetryFailed(p));
            LinearLayout.LayoutParams blp = KynthosUi.wrap();
            blp.topMargin = KynthosBlocks.cqw(a, 2.4f);
            col.addView(retry, blp);
        } else {
            col.addView(KynthosBlocks.text(a, "Adding " + cleanTitle, 3.9f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
            int idx = GameFinds.stepIndex(p.step);
            col.addView(stepLine(a, "Adding to streaming host", idx > 0, idx == 0), SubPage.top(a, 1.8f));
            col.addView(stepLine(a, "Getting cover and art", idx > 1, idx == 1), SubPage.top(a, 1.0f));
            String msgText = GameFinds.stepStatusText(p);
            if (!msgText.isEmpty()) {
                TextView status = KynthosBlocks.text(a, msgText, 3.0f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
                col.addView(status, SubPage.top(a, 1.4f));
            }
        }

        card.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (showClose) {
            TextView x = KynthosBlocks.text(a, "✕", 3.6f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            x.setGravity(Gravity.CENTER);
            x.setContentDescription("Dismiss");
            KynthosViews.focusable(x);
            x.setOnClickListener(v -> actions.onDismissAdd(p.id));
            int s = KynthosBlocks.cqw(a, 10f);
            card.addView(x, new FrameLayout.LayoutParams(s, s, Gravity.TOP | Gravity.END));
        }
        return card;
    }

    private static View stepLine(Activity a, String label, boolean done, boolean active) {
        LinearLayout row = KynthosUi.row(a);
        View dot = new View(a);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(done ? KynthosUi.OK : active ? KynthosUi.ACCENT : Color.argb(70, 255, 255, 255));
        dot.setBackground(d);
        int size = KynthosBlocks.cqw(a, 2.0f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(size, size);
        dlp.setMarginEnd(KynthosBlocks.cqw(a, 2.2f));
        row.addView(dot, dlp);

        TextView text = KynthosBlocks.text(a, label, 3.2f, active || done ? KynthosUi.TEXT : KynthosUi.MUTED,
                active ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR);
        row.addView(text, KynthosUi.wrap());
        return row;
    }

    private static TextView compactButton(Activity a, String label, boolean primary, View.OnClickListener onClick) {
        TextView b = KynthosBlocks.button(a, label, primary);
        b.setMinHeight(KynthosBlocks.cqw(a, 9.5f));
        b.setOnClickListener(onClick);
        return b;
    }
}
