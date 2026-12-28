package app.kynthos.home;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Round 84: the amber "Connection lost" banner at the top of the stream, with Reconnect now and End. It replaces the
 * little "Reconnecting (n of 3)" toast and the final dialog. The words are in {@link Reconnect}.
 */
public final class ConnectionBanner {
    private static final int FILL = 0xE6281C0A;
    private static final int LINE = 0xFF6B4A1C;
    private static final int TEXT = 0xFFF6EBDD;
    private static final int MAX_WIDTH_DP = 520;

    private final Activity activity;
    private View view;

    public ConnectionBanner(Activity activity) {
        this.activity = activity;
    }

    public boolean isShowing() {
        return view != null;
    }

    /**
     * Shows (or replaces) the banner. {@code onReconnect} may be null (a start is already under way: only End shows).
     */
    public void show(String message, Runnable onReconnect, Runnable onEnd) {
        hide();
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(FILL);
        bg.setStroke(KynthosUi.dp(activity, 1), LINE);
        bg.setCornerRadius(KynthosUi.dp(activity, 18));
        box.setBackground(bg);
        int pad = KynthosUi.dp(activity, 14);
        box.setPadding(pad, pad - KynthosUi.dp(activity, 2), pad, pad);

        TextView text = KynthosUi.text(activity, Reconnect.TITLE + ". " + message, 13, TEXT, KynthosUi.Weight.REGULAR, 4);
        box.addView(text, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        if (onReconnect != null) {
            row.addView(button(Reconnect.RECONNECT_NOW, onReconnect), grow(false));
        }
        row.addView(button(Reconnect.END, onEnd), grow(onReconnect != null));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = KynthosUi.dp(activity, 10);
        box.addView(row, rp);

        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int margin = KynthosUi.dp(activity, 14);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Math.min(screenW - 2 * margin, KynthosUi.dp(activity, MAX_WIDTH_DP)), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = margin;
        content.addView(box, lp);
        box.setElevation(PlayLoading.ABOVE_STREAM_TOOLS + 1000f); // above the stream and the loading overlay
        view = box;
    }

    public void hide() {
        if (view != null && view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        view = null;
    }

    private LinearLayout.LayoutParams grow(boolean gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (gap) lp.setMarginStart(KynthosUi.dp(activity, 10));
        return lp;
    }

    private TextView button(String label, Runnable onClick) {
        TextView t = KynthosUi.text(activity, label, 13, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        t.setGravity(Gravity.CENTER);
        t.setBackground(KynthosUi.rounded(KynthosUi.SURFACE_2, KynthosUi.BORDER, 99, activity));
        t.setPadding(0, KynthosUi.dp(activity, 9), 0, KynthosUi.dp(activity, 9));
        KynthosViews.focusable(t);
        t.setOnClickListener(v -> onClick.run());
        return t;
    }
}
