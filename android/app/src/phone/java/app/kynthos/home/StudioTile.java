package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * One picture tile of the Wall Studio's pickers (prototype .th): a rounded picture in a fixed shape (4:3 for photos
 * and sketches, 2:3 for game covers), a caption along the bottom, a ring and a tick when it is the chosen one, or a
 * dashed "+ add" tile. The picture arrives later (thumbnails load in the background): {@link #setBitmap}.
 */
final class StudioTile extends FrameLayout {
    static final float PHOTO = 4f / 3f;
    static final float COVER = 2f / 3f;
    private static final int RING_DP = 2;

    private final float aspect;
    private final ImageView image;
    private TextView fallback;

    StudioTile(Context c, float aspect, String caption, boolean on, boolean add) {
        super(c);
        this.aspect = aspect;
        image = new ImageView(c);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(KynthosUi.dp(c, 9));
        bg.setColor(Color.parseColor("#1B1822"));
        bg.setStroke(KynthosUi.dp(c, add ? 1.5f : RING_DP), on ? KynthosUi.ACCENT : add ? 0x4DFFFFFF : Color.TRANSPARENT);
        setBackground(bg);
        setClipToOutline(true);
        setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), KynthosUi.dp(c, 9));
            }
        });
        if (!add) addView(image, new LayoutParams(-1, -1));
        if (caption != null && !caption.isEmpty()) {
            // An add tile wraps the whole label ("+", then up to three lines); a picture tile keeps two lines.
            TextView t = KynthosUi.text(c, caption, add ? 10 : 10, add ? 0xFFDDDDDD : KynthosUi.TEXT, KynthosUi.Weight.REGULAR, add ? 0 : 2);
            t.setGravity(add ? Gravity.CENTER : Gravity.START);
            t.setPadding(KynthosUi.dp(c, 5), KynthosUi.dp(c, 2), KynthosUi.dp(c, 5), KynthosUi.dp(c, 2));
            if (!add) t.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xCC000000}));
            addView(t, new LayoutParams(-1, add ? -1 : -2, add ? Gravity.CENTER : Gravity.BOTTOM));
        }
        if (on) {
            TextView tick = KynthosUi.text(c, "✓", 11, Color.WHITE, KynthosUi.Weight.BOLD, 1);
            tick.setGravity(Gravity.CENTER);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(KynthosUi.ACCENT);
            tick.setBackground(d);
            LayoutParams lp = new LayoutParams(KynthosUi.dp(c, 18), KynthosUi.dp(c, 18), Gravity.TOP | Gravity.END);
            lp.setMargins(0, KynthosUi.dp(c, 3), KynthosUi.dp(c, 4), 0);
            addView(tick, lp);
        }
    }

    /** Manage mode (round 68): a round X mark with an accent ring in the corner, and the whole tile stops being a pick. */
    void markForDelete(Runnable delete, String description) {
        setOnClickListener(null);
        setClickable(false);
        TextView x = KynthosUi.text(getContext(), "✕", 12, Color.WHITE, KynthosUi.Weight.BOLD, 1);
        x.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(0xD90A080C);
        d.setStroke(KynthosUi.dp(getContext(), 1.5f), KynthosUi.ACCENT);
        x.setBackground(d);
        x.setContentDescription(description);
        x.setOnClickListener(v -> delete.run());
        LayoutParams lp = new LayoutParams(KynthosUi.dp(getContext(), 26), KynthosUi.dp(getContext(), 26), Gravity.TOP | Gravity.END);
        lp.setMargins(0, KynthosUi.dp(getContext(), 3), KynthosUi.dp(getContext(), 3), 0);
        addView(x, lp);
    }

    void setBitmap(Bitmap b) {
        if (b == null) return;
        image.setImageBitmap(b);
        if (fallback != null) fallback.setVisibility(View.GONE);
    }

    /** Words shown in the middle while the picture is missing (the thumbnail was never made or could not be read). */
    void setFallback(String words) {
        if (fallback == null) {
            fallback = KynthosUi.text(getContext(), words, 11, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 3);
            fallback.setGravity(Gravity.CENTER);
            fallback.setPadding(KynthosUi.dp(getContext(), 8), 0, KynthosUi.dp(getContext(), 8), 0);
            addView(fallback, 1, new LayoutParams(-1, -1, Gravity.CENTER));
        } else {
            fallback.setText(words);
        }
        fallback.setVisibility(image.getDrawable() == null ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = Math.round(w / aspect);
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
    }
}
