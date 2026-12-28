package app.kynthos.home;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The bottom bar: three icons (Play, TV, Home; no labels), the chosen one in the neon, no glow, a 1dp
 * border on top. It runs to the screen edge; the icons sit just above the
 * home-gesture line, which falls in the empty strip below them. Reachable
 * with a controller's D-pad.
 */
final class NavBar extends LinearLayout {
    interface OnSelect {
        void select(int index);
    }

    /** Round 56: Play, TV, Home. Icons only; the names are for screen readers and long press. */
    static final String[] LABELS = {"Play", "TV", "Home"};
    /** The page each bar slot shows (KynthosActivity's tab ids: play/library, TV, home). */
    static final int[] SLOT_TAB = {0, 1, 2};

    /** The bar slot that owns a page. */
    static int slotOfTab(int tab) {
        switch (tab) {
            case 0: return 0;
            case 1: return 1;
            default: return 2;
        }
    }

    private static final KynthosBlocks.Icon[] KINDS = {KynthosBlocks.Icon.PLAY,
            KynthosBlocks.Icon.TV, KynthosBlocks.Icon.HOME};

    private final LinearLayout[] items = new LinearLayout[LABELS.length];
    private int insetBottom;

    NavBar(Context c, OnSelect onSelect) {
        super(c);
        if (!PhoneTheme.look()) {
            setOrientation(HORIZONTAL);
            setPadding(0, cqw(3.4f), 0, 0);
            setMinimumHeight(cqw(17));
            // The gesture line goes below the icons: pad by the system's inset.
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this, (v, insets) -> {
                int bottom = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom;
                v.setPadding(0, cqw(3.4f), 0, Math.max(cqw(4), bottom));
                return insets;
            });
            // .tabs: rgba(7,6,10,.94) with a hairline on top.
            GradientDrawable line = new GradientDrawable();
            line.setColor(KynthosBlocks.LINE);
            GradientDrawable fill = new GradientDrawable();
            fill.setColor(Color.argb(240, 7, 6, 10));
            LayerDrawable bg = new LayerDrawable(new android.graphics.drawable.Drawable[]{line, fill});
            bg.setLayerInset(1, 0, 1, 0, 0);
            setBackground(bg);

            for (int i = 0; i < LABELS.length; i++) {
                int index = i;
                LinearLayout item = new LinearLayout(c);
                item.setOrientation(VERTICAL);
                item.setGravity(Gravity.CENTER_HORIZONTAL);
                // The glyph box is the prototype's 5.6cqw; the dot under the chosen tab is 1.4cqw, 1.2cqw below.
                item.addView(KynthosBlocks.icon(c, KINDS[i], 5.0f, KynthosUi.MUTED));
                View dot = new View(c);
                LayoutParams dp = new LayoutParams(cqw(1.4f), cqw(1.4f));
                dp.topMargin = cqw(1.2f);
                item.addView(dot, dp);
                item.setContentDescription(LABELS[i]);
                if (android.os.Build.VERSION.SDK_INT >= 26) item.setTooltipText(LABELS[i]);
                KynthosViews.focusable(item);
                item.setOnClickListener(v -> onSelect.select(index));
                items[i] = item;
                addView(item, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            }
            return;
        }

        // Round 131: one solid bar along the foot, or a rail down the side on a wide screen.
        setBackground(new BarShape());
        for (int i = 0; i < LABELS.length; i++) {
            int index = i;
            LinearLayout item = new LinearLayout(c);
            item.setOrientation(VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, dp(7), 0, dp(7));
            item.addView(KynthosBlocks.icon(c, KINDS[i], 5.2f, KynthosUi.MUTED));
            // Round 79/86: a small name under each icon, so a new person knows what each tab is.
            TextView name = KynthosUi.text(c, LABELS[i], 12, KynthosUi.MUTED, KynthosUi.Weight.SEMIBOLD, 1);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            np.topMargin = dp(2);
            item.addView(name, np);
            item.setContentDescription(LABELS[i]);
            if (Build.VERSION.SDK_INT >= 26) item.setTooltipText(LABELS[i]);
            KynthosViews.focusable(item);
            item.setOnClickListener(v -> onSelect.select(index));
            KynthosMotion.press(item);
            items[i] = item;
            addView(item);
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this, (v, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars());
            insetTop = bars.top;
            insetBottom = bars.bottom;
            pad();
            return insets;
        });
        arrange();
    }

    /** The rail's width on a wide screen. */
    static final int RAIL_DP = 84;
    private static final int WIDE_DP = 700;

    /** True when the tabs stand down the side: a tablet, or a phone held sideways. */
    static boolean isRail(Context c) {
        return PhoneTheme.look() && c.getResources().getConfiguration().screenWidthDp >= WIDE_DP;
    }

    private boolean rail;
    /** Only the main screen has a side for the rail; the other pages keep the bar along the foot. */
    private boolean canRail;

    void allowRail() {
        canRail = true;
        arrange();
    }

    private int insetTop;

    /** Lays the tabs along the foot or down the side, for the screen as it is now. */
    void arrange() {
        if (!PhoneTheme.look()) return;
        rail = canRail && isRail(getContext());
        setOrientation(rail ? VERTICAL : HORIZONTAL);
        setGravity(Gravity.CENTER);
        for (LinearLayout item : items) {
            LayoutParams lp = rail ? new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    : new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            if (rail) lp.setMargins(0, dp(5), 0, dp(5));
            item.setLayoutParams(lp);
        }
        pad();
        invalidate();
    }

    private void pad() {
        if (rail) setPadding(dp(8), insetTop, dp(8), insetBottom);
        else setPadding(dp(10), dp(5), dp(10), Math.max(dp(8), insetBottom));
    }

    /** The bar's solid ground with one thin line on the side of the page. */
    private final class BarShape extends KynthosScene.PaintDrawable {
        @Override
        public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect b = getBounds();
            canvas.drawColor(KynthosUi.SURFACE);
            paint.setColor(KynthosUi.BORDER);
            int line = dp(1);
            if (rail) canvas.drawRect(b.right - line, b.top, b.right, b.bottom, paint);
            else canvas.drawRect(b.left, b.top, b.right, b.top + line, paint);
        }
    }

    /** Round 90: the TV item is left out while no TV is paired (Play and Home only). */
    private boolean tvVisible = true;

    void setTvVisible(boolean visible) {
        if (tvVisible == visible) return;
        tvVisible = visible;
        items[1].setVisibility(visible ? VISIBLE : GONE);
        if (visible && getWidth() > 0) {
            // The TV tab pops in when a TV has just been paired (round 90).
            items[1].setScaleX(0.6f);
            items[1].setScaleY(0.6f);
            items[1].setAlpha(0f);
            items[1].animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(400).start();
        }
    }

    private int dp(float v) {
        return KynthosUi.dp(getContext(), v);
    }

    private int cqw(float v) {
        return KynthosBlocks.cqw(getContext(), v);
    }

    void setSelected(int index) {
        if (!PhoneTheme.look()) {
            for (int i = 0; i < items.length; i++) {
                boolean on = i == index;
                int color = on ? KynthosUi.ACCENT : KynthosUi.MUTED;
                ((KynthosBlocks.IconView) items[i].getChildAt(0)).setColor(color);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(on ? KynthosUi.ACCENT : Color.TRANSPARENT);
                items[i].getChildAt(1).setBackground(d);
                items[i].setSelected(on);
            }
            return;
        }

        for (int i = 0; i < items.length; i++) {
            boolean on = i == index;
            int color = on ? KynthosUi.ACCENT : KynthosUi.MUTED;
            ((KynthosBlocks.IconView) items[i].getChildAt(0)).setColor(color);
            ((TextView) items[i].getChildAt(1)).setTextColor(color);
            items[i].setSelected(on);
        }
    }
}
