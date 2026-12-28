package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The phone's notice bar (round 67, prototype round-67-studio-pickers-notices.html), which replaces the old toast:
 * a fixed-size bar (in dp, not a share of the screen), bottom centre, a status dot (ok, waiting, error), one line of
 * words and at most one action (Undo, Retry, Preview, Back to Kynthos). It goes after 3 s, or 6 s when it has an
 * action, and announces its text to screen readers. It needs an Activity to sit on; from any other context it falls
 * back to a plain system toast without the action.
 */
final class KynthosNotice {
    private static final int HEIGHT_DP = 44;
    private static final int MAX_WIDTH_DP = 360;
    private static final int MIN_WIDTH_DP = 180;
    private static final int BOTTOM_DP = 18;
    private static final int PADDING_END_DP = 8;
    private static final int PADDING_START_DP = 14;
    private static final int TEXT_SP = 13;
    private static final int BAR_FILL = Color.parseColor("#1D1922");
    private static final int BAR_LINE = Color.argb(36, 255, 255, 255);
    private static final int ACTION_FILL = Color.argb(41, 255, 45, 85);
    private static final int ACTION_TEXT = Color.parseColor("#FF8AA3");
    private static final String TAG = "kynthos-notice";
    private static final int FADE_MS = 200;

    private KynthosNotice() {}

    /** Shows the notice; {@code action} (may be null) runs when the action label is tapped. */
    static void show(Context c, String message, NoticeLogic.Kind kind, String actionLabel, Runnable action) {
        String text = NoticeLogic.clean(message);
        if (text.isEmpty()) return;
        Activity a = activityOf(c);
        if (a == null || a.isFinishing()) {
            Toast.makeText(c.getApplicationContext(), text, Toast.LENGTH_SHORT).show();
            return;
        }
        a.runOnUiThread(() -> place(a, text, kind == null ? NoticeLogic.Kind.OK : kind, actionLabel, action));
    }

    static Activity activityOf(Context c) {
        Context x = c;
        while (x instanceof ContextWrapper) {
            if (x instanceof Activity) return (Activity) x;
            x = ((ContextWrapper) x).getBaseContext();
        }
        return null;
    }

    private static int dp(Context c, float v) {
        return KynthosUi.dp(c, v);
    }

    private static void place(Activity a, String text, NoticeLogic.Kind kind, String actionLabel, Runnable action) {
        ViewGroup host = a.findViewById(android.R.id.content);
        if (host == null) return;
        View old = host.findViewWithTag(TAG);
        if (old != null) host.removeView(old);
        boolean hasAction = actionLabel != null && action != null;
        LinearLayout bar = build(a, text, kind, hasAction ? actionLabel : null, action, host);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(a, HEIGHT_DP), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(a, BOTTOM_DP);
        bar.setTag(TAG);
        bar.setAlpha(0f);
        bar.setTranslationY(dp(a, 12));
        bar.setElevation(dp(a, 8));
        host.addView(bar, lp);
        bar.animate().alpha(1f).translationY(0).setDuration(FADE_MS).start();
        bar.announceForAccessibility(text);
        bar.postDelayed(() -> dismiss(host, bar), NoticeLogic.hideDelayMs(hasAction));
    }

    private static LinearLayout build(Activity a, String text, NoticeLogic.Kind kind, String actionLabel,
                                      Runnable action, ViewGroup host) {
        boolean tv = KynthosTv.isTv(a);
        if (tv) TvUi.applyLook(KynthosLook.load(a));
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumWidth(dp(a, MIN_WIDTH_DP));
        bar.setPadding(dp(a, PADDING_START_DP), 0, dp(a, PADDING_END_DP), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(tv ? TvUi.SHEET : BAR_FILL);
        bg.setStroke(Math.max(1, dp(a, 1)), BAR_LINE);
        bg.setCornerRadius(dp(a, 14));
        bar.setBackground(bg);
        bar.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bar.setContentDescription(text);

        View dot = new View(a);
        GradientDrawable dd = new GradientDrawable();
        dd.setShape(GradientDrawable.OVAL);
        dd.setColor(tv ? tvDotColor(kind) : dotColor(kind));
        dot.setBackground(dd);
        bar.addView(dot, new LinearLayout.LayoutParams(dp(a, 8), dp(a, 8)));

        TextView t = KynthosUi.text(a, text, TEXT_SP, tv ? TvUi.TEXT : KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.setMarginStart(dp(a, 10));
        tp.setMarginEnd(dp(a, 10));
        bar.addView(t, tp);

        if (actionLabel != null) {
            TextView b = KynthosUi.text(a, actionLabel, TEXT_SP, tv ? TvUi.ACCENT : ACTION_TEXT, KynthosUi.Weight.SEMIBOLD, 1);
            b.setGravity(Gravity.CENTER);
            // A real tap target: at least 48 dp wide and as tall as the bar, not just the words.
            b.setPadding(dp(a, 12), dp(a, 7), dp(a, 12), dp(a, 7));
            b.setMinWidth(dp(a, 48));
            b.setMinHeight(dp(a, HEIGHT_DP - 4));
            b.setClickable(true);
            GradientDrawable ab = new GradientDrawable();
            ab.setColor(tv ? TvUi.CHOSEN : ACTION_FILL);
            ab.setCornerRadius(dp(a, 9));
            b.setBackground(ab);
            b.setContentDescription(actionLabel);
            b.setOnClickListener(v -> {
                // Run the action first (it is what the person asked for); a failing action must not leave the bar up.
                try {
                    action.run();
                } finally {
                    dismiss(host, bar);
                }
            });
            bar.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        // A fixed cap: the text column shrinks, the bar never grows past MAX_WIDTH_DP.
        t.setMaxWidth(dp(a, MAX_WIDTH_DP) - dp(a, PADDING_START_DP + PADDING_END_DP + 28) - (actionLabel == null ? 0 : dp(a, 76)));
        return bar;
    }

    private static int dotColor(NoticeLogic.Kind kind) {
        switch (kind) {
            case ERROR: return KynthosUi.ACCENT;
            case WAITING: return KynthosUi.WARN;
            default: return KynthosUi.OK;
        }
    }

    private static int tvDotColor(NoticeLogic.Kind kind) {
        switch (kind) {
            case ERROR: return TvUi.DANGER;
            case WAITING: return TvUi.WARN;
            default: return TvUi.OK;
        }
    }

    private static void dismiss(ViewGroup host, View bar) {
        if (bar.getParent() != host) return;
        bar.animate().alpha(0f).setDuration(FADE_MS).withEndAction(() -> host.removeView(bar)).start();
    }
}
