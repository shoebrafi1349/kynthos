package app.kynthos.home;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.view.DisplayCutoutCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.List;

/**
 * Round 88, "Top island": a small black pill in the status bar that says how the laptop is. It wraps the camera hole
 * when the phone has one (the laptop icon and dot on its left, the words on its right). View only:
 * the status bar takes taps in this strip, so the fix rides on the hero's Play button instead. Shown on the Play tab only.
 */
final class LaptopIsland {
    private static final String PREFS = "kynthos_phone";
    private static final String KEY_STYLE = "play_status_style";
    private static final String STYLE_ISLAND = "island";
    private static final String STYLE_RING = "ring";
    private static final int PILL_DP = 26;
    private static final int HOLE_PAD_DP = 6;
    private static final long BLINK_MS = 1000;
    private static final float BLINK_LOW = 0.25f;

    private final Activity a;
    private final FrameLayout overlay;
    private int statusTop;
    private Rect hole;
    private LaptopStatus.Info info;
    private boolean shown;

    private LinearLayout pill;
    private View pillDot;
    private ObjectAnimator blink;

    LaptopIsland(Activity a, FrameLayout overlay) {
        this.a = a;
        this.overlay = overlay;
        ViewCompat.setOnApplyWindowInsetsListener(overlay, (v, insets) -> {
            statusTop = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top;
            DisplayCutoutCompat cut = insets.getDisplayCutout();
            hole = topHole(cut == null ? null : cut.getBoundingRects(), a.getResources().getDisplayMetrics().widthPixels);
            if (pill != null) place();
            return insets;
        });
        ViewCompat.requestApplyInsets(overlay);
    }

    /** Settings > Look "Laptop status on Play": true for the top island (the default), false for the ring. */
    static boolean useIsland(android.content.Context c) {
        return !STYLE_RING.equals(c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getString(KEY_STYLE, STYLE_ISLAND));
    }

    static void setUseIsland(android.content.Context c, boolean island) {
        c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
                .putString(KEY_STYLE, island ? STYLE_ISLAND : STYLE_RING).apply();
    }

    /** The camera hole that sits in the top edge near the middle, or null (no cutout, or one at the side). */
    static Rect topHole(List<Rect> rects, int screenWidth) {
        if (rects == null) return null;
        for (Rect r : rects) {
            int centre = r.centerX();
            if (r.top <= 2 && Math.abs(centre - screenWidth / 2) <= screenWidth / 6) return r;
        }
        return null;
    }

    static int toneColor(LaptopStatus.Tone t) {
        switch (t) {
            case OK: return KynthosUi.OK;
            case WARN: return KynthosUi.WARN;
            default: return KynthosUi.DANGER;
        }
    }

    /** Draws the pill for this state, or takes it away. */
    void update(LaptopStatus.Info next, boolean visible) {
        info = next;
        shown = visible;
        if (!visible) {
            remove();
            return;
        }
        if (pill == null) build();
        paint();
        pill.setVisibility(View.VISIBLE);
        place();
    }

    private void remove() {
        stopBlink();
        if (pill != null) overlay.removeView(pill);
        pill = null;
    }

    // ---------------------------------------------------------------- the pill

    private void build() {
        pill = new LinearLayout(a);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        // View only: Android's status bar takes every tap in this strip (checked on the Note 20, 2026-11-30).
        pill.setClickable(false);
        pill.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        overlay.addView(pill, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, KynthosUi.dp(a, PILL_DP)));
    }

    private void paint() {
        int tone = toneColor(info.tone);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.BLACK);
        bg.setCornerRadius(KynthosUi.dp(a, PILL_DP));
        boolean calm = info.tone == LaptopStatus.Tone.OK;
        bg.setStroke(KynthosUi.dp(a, 1), calm ? Color.argb(46, 255, 255, 255) : tone);
        pill.setBackground(bg);
        pill.setContentDescription("PC status: " + info.title);
        pill.removeAllViews();

        LinearLayout left = new LinearLayout(a);
        left.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        left.setPadding(KynthosUi.dp(a, 10), 0, 0, 0);
        left.addView(KynthosBlocks.icon(a, PcWord.kindIcon(a), 4f, KynthosUi.TEXT));
        pillDot = dot(tone, 7);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 7), KynthosUi.dp(a, 7));
        dp.setMarginStart(KynthosUi.dp(a, 6));
        left.addView(pillDot, dp);

        // The pill shares the status bar with the clock and the system icons, so its words split around the camera:
        // "Wi-Fi" on the left, "1080p 60" on the right. One word alone goes on the right.
        String[] parts = info.island.split(" · ", 2);
        String rightWords = parts.length == 2 ? parts[1] : parts[0];
        if (parts.length == 2) {
            TextView first = KynthosUi.text(a, parts[0], 11, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
            LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fp.setMarginStart(KynthosUi.dp(a, 5));
            left.addView(first, fp);
        }
        TextView label = KynthosUi.text(a, rightWords, 11, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        LinearLayout right = new LinearLayout(a);
        right.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        right.setPadding(0, 0, KynthosUi.dp(a, 12), 0);
        right.addView(label);

        View gap = new View(a);
        pill.addView(left, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pill.addView(gap, new LinearLayout.LayoutParams(0, 1));
        pill.addView(right, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (info.state == LaptopStatus.State.WAKING) startBlink();
        else stopBlink();
    }

    private View dot(int color, int sizeDp) {
        View v = new View(a);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        v.setBackground(d);
        v.setLayoutParams(new LinearLayout.LayoutParams(KynthosUi.dp(a, sizeDp), KynthosUi.dp(a, sizeDp)));
        return v;
    }

    private void startBlink() {
        stopBlink();
        if (KynthosMotion.reduced(a) || pillDot == null) return;
        blink = ObjectAnimator.ofFloat(pillDot, View.ALPHA, 1f, BLINK_LOW);
        blink.setDuration(BLINK_MS);
        blink.setRepeatMode(ObjectAnimator.REVERSE);
        blink.setRepeatCount(ObjectAnimator.INFINITE);
        blink.start();
    }

    private void stopBlink() {
        if (blink != null) blink.cancel();
        blink = null;
        if (pillDot != null) pillDot.setAlpha(1f);
    }

    /**
     * Puts the pill on the camera hole: both halves get the same width, so the pill is as wide on one side of the hole
     * as on the other. No hole: the pill is centred under the top edge of the status bar.
     */
    /**
     * The insets listener is set after the window already sent its insets, so on the first draw the camera hole is
     * unknown. Read it straight from the window then.
     */
    private void readInsetsIfMissed() {
        if (statusTop > 0 && hole != null) return;
        WindowInsetsCompat w = ViewCompat.getRootWindowInsets(a.getWindow().getDecorView());
        if (w == null) return;
        if (statusTop <= 0) statusTop = w.getInsets(WindowInsetsCompat.Type.statusBars()).top;
        DisplayCutoutCompat cut = w.getDisplayCutout();
        if (hole == null && cut != null) hole = topHole(cut.getBoundingRects(), a.getResources().getDisplayMetrics().widthPixels);
    }

    private void place() {
        if (pill == null || pill.getChildCount() < 3) return;
        readInsetsIfMissed();
        View left = pill.getChildAt(0);
        View gap = pill.getChildAt(1);
        View right = pill.getChildAt(2);
        int unspec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        left.measure(unspec, unspec);
        right.measure(unspec, unspec);
        // Each side is only as wide as its own words, and the gap sits exactly on the camera hole.
        int leftW = left.getMeasuredWidth();
        int rightW = right.getMeasuredWidth();
        int pad = KynthosUi.dp(a, HOLE_PAD_DP);
        int gapW = hole == null ? KynthosUi.dp(a, 6) : hole.width() + 2 * pad;
        gap.getLayoutParams().width = gapW;
        int width = leftW + gapW + rightW;
        int screen = a.getResources().getDisplayMetrics().widthPixels;
        int start = hole == null ? screen / 2 - width / 2 : hole.left - pad - leftW;
        int pillH = KynthosUi.dp(a, PILL_DP);
        int top = hole == null ? Math.max(KynthosUi.dp(a, 4), (statusTop - pillH) / 2) : Math.max(0, hole.centerY() - pillH / 2);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, pillH);
        lp.leftMargin = Math.max(0, Math.min(screen - width, start));
        lp.topMargin = top;
        pill.setLayoutParams(lp);
        pill.requestLayout();
    }

    boolean isShown() {
        return shown;
    }
}
