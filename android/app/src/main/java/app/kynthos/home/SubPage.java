package app.kynthos.home;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The frame of a TV sub page in the round 57 prototype (.head.sub + .scroll + the tabs): the lamp page, a round back
 * button with the title at 5.6cqw, a scrolling body padded 5cqw at the sides, and the four tabs at the bottom with
 * TV lit. Screens put their content in a vertical {@link LinearLayout} from {@link #body} and hand it to {@link #wrap}.
 */
final class SubPage {
    /** The TV slot of the tab bar. */
    static final int TV_SLOT = 2;

    private SubPage() {}

    /** The empty vertical body: 5cqw at the sides, 6cqw below. */
    static LinearLayout body(Activity a) {
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(KynthosBlocks.cqw(a, 5), 0, KynthosBlocks.cqw(a, 5), KynthosBlocks.cqw(a, 6));
        return body;
    }

    /** .head.sub: the round back button on the left, then the title. */
    static View header(Activity a, String title) {
        LinearLayout h = KynthosUi.row(a);
        h.setPadding(KynthosBlocks.cqw(a, 5), KynthosBlocks.sceneTop(a), KynthosBlocks.cqw(a, 5), KynthosBlocks.cqw(a, 3));
        View back = KynthosBlocks.iconButton(a, KynthosBlocks.icon(a, KynthosBlocks.Icon.BACK, 4.6f, KynthosUi.TEXT), "Back", v -> a.finish());
        if (PhoneTheme.look()) back.setBackground(null);
        h.addView(back, new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 9.6f), KynthosBlocks.cqw(a, 9.6f)));
        TextView t = KynthosBlocks.text(a, title, 5.6f, KynthosUi.TEXT, PhoneTheme.look() ? KynthosUi.Weight.BOLD : KynthosUi.Weight.SEMIBOLD);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setLetterSpacing(-0.01f);
        LinearLayout.LayoutParams tp = KynthosUi.grow();
        tp.setMarginStart(KynthosBlocks.cqw(a, PhoneTheme.look() ? 1 : 3));
        h.addView(t, tp);
        return h;
    }

    /** The whole page: lamp, header, the scrolling body, and the tab bar. Sets it as the activity's content. */
    static LinearLayout wrap(Activity a, String title, View body, boolean tabs) {
        return wrap(a, title, body, tabs ? TV_SLOT : -1);
    }

    /** The same with the tab bar lit at {@code slot} (0 Play, 1 Get, 2 TV, 3 PC), or no bar for -1. */
    static LinearLayout wrap(Activity a, String title, View body, int slot) {
        LinearLayout root = KynthosScreens.page(a);
        View header = header(a, title);
        root.addView(header, KynthosUi.matchWidth());
        KynthosBlocks.scene(root, header, KynthosScene.Time.DUSK);
        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        if (slot < 0) {
            // No tab bar: the page runs to the screen's bottom edge, so the last row scrolls clear of the
            // system buttons instead of ending under them.
            scroll.setClipToPadding(false);
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scroll, (v, insets) -> {
                int bottom = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom;
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), bottom + KynthosUi.dp(a, 16));
                return insets;
            });
        }
        if (slot >= 0) root.addView(KynthosScreens.navBar(a, slot), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return root;
    }

    /** .para: muted 3.4cqw help text, line height 1.5. */
    static TextView para(Activity a, String text) {
        TextView t = KynthosBlocks.text(a, text, 3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
        t.setLineSpacing(0, 1.4f);
        return t;
    }

    /** Layout params that match the width with a top margin in cqw. */
    static LinearLayout.LayoutParams top(Activity a, float cqw) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosBlocks.cqw(a, cqw);
        return lp;
    }

    /** .split: two buttons side by side, 2cqw apart. */
    static LinearLayout split(Activity a, View left, View right) {
        LinearLayout row = KynthosUi.row(a);
        row.addView(left, KynthosUi.grow());
        LinearLayout.LayoutParams rp = KynthosUi.grow();
        rp.setMarginStart(KynthosBlocks.cqw(a, 2));
        row.addView(right, rp);
        return row;
    }
}
