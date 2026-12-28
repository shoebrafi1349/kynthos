package app.kynthos.home;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The Family home's top bar (round 53): a glass capsule with two drawn icons (quick panel, settings; the bell left in round 54).
 * The focused button turns into a white pill with its name. Sizes are the page's, in cq at
 * scale 1; the home scales the whole bar.
 */
final class FamilyBar {
    static final String TAG_PREFIX = "family:bar:";
    static final float HEIGHT = 6.2f;
    private static final float BUTTON = 4.8f;
    private static final float ICON = 2.6f;

    private FamilyBar() {}

    static LinearLayout build(TvUi ui, Runnable wifi, Runnable settings) {
        LinearLayout cap = new LinearLayout(ui.a());
        cap.setOrientation(LinearLayout.HORIZONTAL);
        cap.setGravity(Gravity.CENTER_VERTICAL);
        cap.setPadding(ui.cq(1f), 0, ui.cq(1f), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor((TvUi.SHEET & 0x00FFFFFF) | (153 << 24));
        bg.setCornerRadius(ui.cq(6f));
        bg.setStroke(Math.max(1, ui.cq(0.1f)), Color.argb(41, 255, 255, 255));
        cap.setBackground(bg);
        cap.setElevation(ui.cq(0.8f));
        cap.addView(button(ui, FamilyIcon.Kind.WIFI, "Quick panel", false, wifi), lp(ui, false));
        cap.addView(button(ui, FamilyIcon.Kind.GEAR, "Settings", false, settings), lp(ui, true));
        return cap;
    }

    private static LinearLayout.LayoutParams lp(TvUi ui, boolean gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.cq(BUTTON));
        if (gap) p.leftMargin = ui.cq(0.7f);
        return p;
    }

    private static View button(TvUi ui, FamilyIcon.Kind kind, String name, boolean dot, Runnable click) {
        FrameLayout f = new FrameLayout(ui.a());
        f.setTag(TAG_PREFIX + name);
        f.setFocusable(true);
        f.setClickable(true);
        f.setMinimumWidth(ui.cq(BUTTON));
        LinearLayout in = new LinearLayout(ui.a());
        in.setGravity(Gravity.CENTER);
        in.setOrientation(LinearLayout.HORIZONTAL);
        FamilyIcon icon = new FamilyIcon(ui.a(), kind);
        in.addView(icon, new LinearLayout.LayoutParams(ui.cq(ICON), ui.cq(ICON)));
        TextView label = ui.text(name, 1.46f, TvUi.DARK_TEXT, KynthosUi.Weight.MEDIUM, 1);
        label.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = ui.cq(0.9f);
        in.addView(label, lp);
        f.addView(in, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        int side = ui.cq(1f);
        f.setPadding(side, 0, side, 0);
        View mark = null;
        if (dot) {
            mark = new View(ui.a());
            FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(ui.cq(1f), ui.cq(1f), Gravity.TOP | Gravity.END);
            dp.topMargin = ui.cq(0.9f);
            dp.rightMargin = ui.cq(0.2f);
            f.addView(mark, dp);
        }
        final View notice = mark;
        Runnable paint = () -> {
            boolean on = f.isFocused();
            GradientDrawable b = new GradientDrawable();
            b.setCornerRadius(ui.cq(BUTTON));
            b.setColor(on ? TvUi.TEXT : Color.TRANSPARENT);
            f.setBackground(b);
            icon.setColor(on ? TvUi.DARK_TEXT : TvUi.TEXT);
            label.setVisibility(on ? View.VISIBLE : View.GONE);
            int l = on ? ui.cq(1.3f) : side;
            int r = on ? ui.cq(1.6f) : side;
            f.setPadding(l, 0, r, 0);
            if (notice != null) {
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(TvUi.ACCENT);
                d.setStroke(ui.cq(0.2f), on ? TvUi.TEXT : (TvUi.SHEET & 0x00FFFFFF) | (230 << 24));
                notice.setBackground(d);
            }
        };
        paint.run();
        f.setOnFocusChangeListener((v, has) -> paint.run());
        f.setOnClickListener(v -> {
            if (click != null) click.run();
        });
        return f;
    }
}
