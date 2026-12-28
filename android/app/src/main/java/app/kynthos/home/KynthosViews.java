package app.kynthos.home;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.shape.ShapeAppearanceModel;

/**
 * The Kynthos screens' older helpers, in the phone's theme (PhoneTheme):
 * near-black surfaces, one accent, rounded covers.
 */
final class KynthosViews {
    // The same tokens as KynthosUi; PhoneTheme sets both.
    static int BG = KynthosUi.PAGE;
    static int SURFACE = KynthosUi.SURFACE;
    static int BORDER = KynthosUi.BORDER;
    static int ACCENT = KynthosUi.ACCENT;
    static final int TEXT = KynthosUi.TEXT;
    static final int MUTED = KynthosUi.MUTED;
    static final int WARN = Color.parseColor("#F2A65A");
    static final int DANGER = Color.parseColor("#E5484D");

    /** Covers are 3:4, like a repack's and SteamGridDB's. */
    static final float COVER_RATIO = 4f / 3f;

    private KynthosViews() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static ShapeableImageView roundedImage(Context c, int widthPx, int heightPx) {
        ShapeableImageView image = new ShapeableImageView(c);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackgroundColor(SURFACE);
        image.setShapeAppearanceModel(ShapeAppearanceModel.builder().setAllCornerSizes(dp(c, 10)).build());
        image.setLayoutParams(new LinearLayout.LayoutParams(widthPx, heightPx));
        return image;
    }

    static TextView text(Context c, float sp, int color, boolean bold, int maxLines) {
        TextView t = new TextView(c);
        t.setTextSize(sp);
        t.setTextColor(color);
        // The mock-up's type everywhere: Bai Jamjuree, semibold for emphasis.
        t.setTypeface(KynthosUi.font(c, bold ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR));
        if (maxLines > 0) {
            t.setMaxLines(maxLines);
            t.setEllipsize(TextUtils.TruncateAt.END);
        }
        return t;
    }

    /** A section title with the accent bar the PC app uses. */
    static TextView header(Context c, String label) {
        TextView t = text(c, 18, TEXT, true, 1);
        t.setText(label);
        GradientDrawable bar = new GradientDrawable();
        bar.setColor(ACCENT);
        bar.setCornerRadius(dp(c, 2));
        bar.setSize(dp(c, 4), dp(c, 20));
        t.setCompoundDrawablesRelativeWithIntrinsicBounds(bar, null, null, null);
        t.setCompoundDrawablePadding(dp(c, 10));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(c, 16), dp(c, 20), dp(c, 16), dp(c, 10));
        return t;
    }

    static TextView chip(Context c, String label) {
        TextView t = KynthosUi.chip(c, label, KynthosUi.Kind.NORMAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(c, 6));
        t.setLayoutParams(lp);
        return t;
    }

    /** A rounded panel for list rows. */
    static GradientDrawable panel(Context c) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(SURFACE);
        bg.setStroke(dp(c, 1), BORDER);
        bg.setCornerRadius(dp(c, 14));
        return bg;
    }

    /**
     * A cover card: rounded 3:4 image, title, and a muted second line.
     * Children: 0 = image, 1 = title, 2 = subtitle.
     */
    static LinearLayout coverCard(Context c, int widthPx) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setLayoutParams(new ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(roundedImage(c, widthPx, Math.round(widthPx * COVER_RATIO)));
        TextView title = text(c, 13, TEXT, true, 2);
        title.setPadding(0, dp(c, 6), 0, 0);
        card.addView(title);
        card.addView(text(c, 11, MUTED, false, 1));
        focusable(card);
        return card;
    }

    /**
     * Makes a view reachable with a controller's D-pad and shows a cyan ring
     * when it has focus, so the screens work without touching the phone.
     */
    static void focusable(android.view.View v) {
        v.setFocusable(true);
        v.setClickable(true);
        v.setOnFocusChangeListener((view, has) -> {
            view.animate().scaleX(has ? 1.03f : 1f).scaleY(has ? 1.03f : 1f).setDuration(120).start();
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                if (has) {
                    GradientDrawable ring = new GradientDrawable();
                    ring.setStroke(dp(view.getContext(), 2), ACCENT);
                    ring.setCornerRadius(dp(view.getContext(), 12));
                    view.setForeground(ring);
                } else {
                    view.setForeground(null);
                }
            }
        });
    }

    /** A pill button: filled accent, or outlined when `filled` is false. */
    static android.widget.Button button(Context c, String label, boolean filled) {
        android.widget.Button b = new android.widget.Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(filled ? BG : ACCENT);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(c, 20));
        if (filled) {
            bg.setColor(ACCENT);
        } else {
            bg.setStroke(dp(c, 1), ACCENT);
        }
        b.setBackground(bg);
        b.setMinHeight(dp(c, 40));
        b.setMinimumHeight(dp(c, 40));
        b.setPadding(dp(c, 18), 0, dp(c, 18), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(c, 10), dp(c, 8), 0);
        b.setLayoutParams(lp);
        return b;
    }

    static ColorStateList accentList() {
        return ColorStateList.valueOf(ACCENT);
    }
}
