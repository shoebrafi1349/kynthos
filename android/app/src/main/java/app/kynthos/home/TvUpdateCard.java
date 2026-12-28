package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.shape.ShapeAppearanceModel;


/**
 * round-6-tv.html screen D: while Kynthos downloads its own update, a small glass
 * card sits bottom right on the TV home with the Kynthos icon, "Updating Kynthos",
 * "20.2.6 · 18 of 41 MB · about 20 s" and a bar. It goes when Android's install
 * prompt opens, or a few seconds after a failure, which it says in amber.
 */
final class TvUpdateCard {
    private static final long FAILED_SHOWS_MS = 6000;

    private final Activity a;
    private final LinearLayout card;
    private final TextView title;
    private final TextView line;
    private final View fill;
    private final FrameLayout track;
    private double fraction;
    /** Kept here: KynthosUpdate holds listeners weakly. */
    private final KynthosUpdate.Listener listener = this::show;
    private final Runnable hide;

    TvUpdateCard(Activity a, TvUi ui, FrameLayout root) {
        this.a = a;
        card = new LinearLayout(a);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(ui.cq(1.3f), ui.cq(1.1f), ui.cq(1.3f), ui.cq(1.1f));
        GradientDrawable glass = new GradientDrawable();
        glass.setColor((TvUi.SURFACE & 0x00FFFFFF) | (230 << 24));
        glass.setCornerRadius(ui.cq(1.1f));
        glass.setStroke(Math.max(1, ui.cq(0.06f)), Color.argb(20, 255, 255, 255));
        card.setBackground(glass);
        card.setElevation(ui.cq(1f));
        card.setVisibility(View.GONE);
        hide = () -> card.setVisibility(View.GONE);

        ShapeableImageView icon = new ShapeableImageView(a);
        icon.setImageResource(KynthosLook.tvIcon(a));
        icon.setShapeAppearanceModel(ShapeAppearanceModel.builder().setAllCornerSizes(ui.cq(3.4f) * 0.3f).build());
        card.addView(icon, new LinearLayout.LayoutParams(ui.cq(3.4f), ui.cq(3.4f)));

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        title = ui.text("Updating Kynthos", 1.1f, TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
        col.addView(title);
        line = ui.text("", 1.05f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 2);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.cq(0.25f);
        col.addView(line, lp);

        // .prog: a faint track, the fill in the accent.
        track = new FrameLayout(a);
        GradientDrawable t = new GradientDrawable();
        t.setColor(Color.argb(26, 255, 255, 255));
        t.setCornerRadius(ui.cq(0.3f));
        track.setBackground(t);
        track.setClipToOutline(true);
        fill = new View(a);
        GradientDrawable f = new GradientDrawable();
        f.setColor(TvUi.ACCENT);
        f.setCornerRadius(ui.cq(0.3f));
        fill.setBackground(f);
        track.addView(fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        track.addOnLayoutChangeListener((v, l, tp, r, b, ol, ot, or, ob) -> sizeFill());
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.cq(0.55f));
        bp.topMargin = ui.cq(0.8f);
        col.addView(track, bp);

        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cp.setMarginStart(ui.cq(1f));
        card.addView(col, cp);

        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(ui.cq(30), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        at.rightMargin = ui.cq(3);
        at.bottomMargin = ui.cq(2.6f);
        root.addView(card, at);

        KynthosUpdate.listen(listener);
        KynthosUpdate.Progress now = KynthosUpdate.current();
        if (now != null) show(now);
    }

    /** Back on the home screen: the download may have moved on (or ended) while it was away. */
    void refresh() {
        KynthosUpdate.Progress now = KynthosUpdate.current();
        if (now != null) show(now);
        else if (track.getTag() == null) card.setVisibility(View.GONE);
    }

    private boolean show(KynthosUpdate.Progress p) {
        card.removeCallbacks(hide);
        if (p.state == KynthosUpdate.Progress.DONE) {
            // Android's install prompt opens now.
            card.setVisibility(View.GONE);
            return true;
        }
        if (p.state == KynthosUpdate.Progress.FAILED) {
            title.setText("Kynthos did not update");
            line.setText(p.failed == null ? "The download stopped." : p.failed);
            line.setTextColor(TvUi.WARN);
            track.setVisibility(View.GONE);
            card.setVisibility(View.VISIBLE);
            track.setTag("failed");
            card.postDelayed(() -> {
                track.setTag(null);
                hide.run();
            }, FAILED_SHOWS_MS);
            return a.hasWindowFocus();
        }
        track.setTag(null);
        title.setText("Updating Kynthos");
        line.setTextColor(TvUi.MUTED);
        line.setText(p.version + " · " + p.line());
        track.setVisibility(View.VISIBLE);
        fraction = p.fraction();
        sizeFill();
        card.setVisibility(View.VISIBLE);
        return a.hasWindowFocus();
    }

    private void sizeFill() {
        int w = (int) Math.round(track.getWidth() * Math.max(0, Math.min(1, fraction)));
        ViewGroup.LayoutParams lp = fill.getLayoutParams();
        if (lp.width != w) {
            lp.width = w;
            fill.post(fill::requestLayout);
        }
    }
}
