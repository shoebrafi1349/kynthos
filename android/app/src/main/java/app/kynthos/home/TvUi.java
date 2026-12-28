package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.shape.ShapeAppearanceModel;

/**
 * The TV design kit, from the "Kynthos on the TV" part of
 * pc/doc/mockups/widgets-and-tv.html. The mock-up measures in
 * percent of the screen's width (cqw), so everything here does too:
 * {@link #cq} turns those numbers into pixels on any TV.
 */
final class TvUi {
    // The theme's colours (KynthosLook); Gold and ice until a screen applies the saved one.
    static int PAGE = Color.parseColor("#070609");
    static int SURFACE = Color.parseColor("#131116");
    static final int TEXT = Color.parseColor("#F4F4F7");
    static final int MUTED = Color.parseColor("#B3B2C0");
    static int ACCENT = Color.parseColor("#FF2D55");
    static int ACCENT_DEEP = Color.parseColor("#D11A35");
    static final int SOFT_TEXT = Color.parseColor("#D9D8E2");
    static final int DARK_TEXT = Color.parseColor("#15151A");
    /** The mock-ups' --warn amber: a problem that needs you. */
    static final int WARN = Color.parseColor("#F2B84B");
    /** Good news: a switch that is on, a finished step, a PC that is awake. */
    static final int OK = 0xFF7FE0A8;
    static final int OK_FILL = 0xFF123A2D;
    /** What cannot be undone, or failed. */
    static final int DANGER = 0xFFFF8197;
    /** The pair (round 131): day is what you press, night what is chosen. */
    static KynthosPalettes.Palette PAIR = KynthosPalettes.PALETTES[0];
    static int DAY = PAIR.day[1];
    static int DAY_INK = PAIR.dayInk;
    /** The fill of a chosen thing, with ACCENT words on it. */
    static int CHOSEN = PAIR.night[3];
    static int SHEET = PAIR.sheet;
    private static final int GLASS = Color.argb(26, 255, 255, 255);
    private static final int GLASS_SOFT = Color.argb(15, 255, 255, 255);
    private static final int RING = TEXT;
    private static int PANEL = (PAIR.sheet & 0x00FFFFFF) | (242 << 24);
    /** Card corners and focus ring, from KynthosLook. */
    static float CORNER = 0.9f;
    static String FOCUS = "double";

    /** Makes every TV screen follow the saved look. */
    static void applyLook(KynthosLook look) {
        KynthosLook.Theme t = look.theme();
        PAGE = t.page;
        SURFACE = t.surface;
        ACCENT = t.accent;
        ACCENT_DEEP = t.accentDeep;
        PAIR = t.palette;
        DAY = PAIR.day[1];
        DAY_INK = PAIR.dayInk;
        CHOSEN = PAIR.night[3];
        SHEET = PAIR.sheet;
        // Nearly solid: without a backdrop blur, rows behind a lighter panel read through it.
        PANEL = (PAIR.sheet & 0x00FFFFFF) | (242 << 24);
        CORNER = look.cornerCq();
        FOCUS = look.ring;
    }
    private static final int PANEL_LINE = Color.argb(30, 255, 255, 255);
    private static final int MENU_VALUE_FOCUSED = Color.parseColor("#5D5363");

    private final Activity a;
    private final float unit;
    final int screenW;
    final int screenH;

    TvUi(Activity a) {
        this.a = a;
        applyLook(KynthosLook.load(a));
        if (KynthosTv.isTv(a)) PhoneTheme.ensure(a);
        // The clock text follows the TV's own 12 or 24 hour setting (design system section 9).
        KynthosClock.follow(a);
        // The whole window, notch and bars included: the mock-ups measure the full screen.
        int w, h;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.graphics.Rect b = a.getWindowManager().getCurrentWindowMetrics().getBounds();
            w = b.width();
            h = b.height();
        } else {
            android.util.DisplayMetrics m = a.getResources().getDisplayMetrics();
            w = m.widthPixels;
            h = m.heightPixels;
        }
        screenW = Math.max(w, h);
        screenH = Math.min(w, h);
        unit = screenW / 100f;
    }

    Activity a() {
        return a;
    }

    /** Percent of the screen's width, in pixels (the mock-up's cqw). */
    int cq(float percent) {
        return Math.round(percent * unit);
    }

    TextView text(String s, float sizeCq, int color, KynthosUi.Weight weight, int maxLines) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeCq * unit);
        t.setTextColor(color);
        t.setTypeface(KynthosUi.font(a, weight));
        t.setIncludeFontPadding(false);
        if (maxLines > 0) {
            t.setMaxLines(maxLines);
            t.setEllipsize(TextUtils.TruncateAt.END);
        }
        return t;
    }

    /** Text that carries information: never under 24 px at 1080p (design system section 3). */
    TextView info(String s, float sizeCq, int color, KynthosUi.Weight weight, int maxLines) {
        return text(s, TvTokens.info(sizeCq), color, weight, maxLines);
    }

    /** The name, in one colour as on the TV banner. */
    TextView wordmark() {
        return text("Kynthos", 1.6f, TEXT, KynthosUi.Weight.BOLD, 1);
    }

    private GradientDrawable round(int fill, float radiusCq) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(cq(radiusCq));
        return d;
    }

    /**
     * A top-bar tab: plain text, the open one underlined in the night colour. With the
     * remote's focus on it, it gets a soft glass pill.
     */
    TextView tab(String label, boolean open) {
        TextView t = text(label, 1.25f, open ? TEXT : MUTED, open ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.MEDIUM, 1);
        t.setPadding(cq(0.9f), cq(0.5f), cq(0.9f), cq(0.5f));
        Drawable underline = open ? underline() : null;
        t.setBackground(underline);
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnFocusChangeListener((v, has) -> {
            t.setTextColor(has || open ? TEXT : MUTED);
            if (has) {
                LayerDrawable both = underline == null ? null : new LayerDrawable(new Drawable[]{round(GLASS, 0.6f), underline()});
                t.setBackground(both != null ? both : round(GLASS, 0.6f));
            } else {
                t.setBackground(underline);
            }
        });
        return t;
    }

    private Drawable underline() {
        GradientDrawable line = new GradientDrawable();
        line.setColor(ACCENT);
        LayerDrawable d = new LayerDrawable(new Drawable[]{line});
        d.setLayerGravity(0, Gravity.BOTTOM | Gravity.FILL_HORIZONTAL);
        d.setLayerHeight(0, cq(0.25f));
        d.setLayerInset(0, cq(0.9f), 0, cq(0.9f), 0);
        return d;
    }

    /** .tv-btn: glass pill; focused, it turns white and grows. */
    TextView button(String label) {
        TextView b = text(label, 1.25f, TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        b.setPadding(cq(1.8f), cq(0.9f), cq(1.8f), cq(0.9f));
        b.setGravity(Gravity.CENTER);
        b.setBackground(round(GLASS, 0.9f));
        b.setFocusable(true);
        b.setClickable(true);
        b.setOnFocusChangeListener((v, has) -> {
            if (has) {
                GradientDrawable on = round(TEXT, 0.9f);
                on.setStroke(cq(0.3f), RING);
                b.setBackground(on);
                b.setTextColor(DARK_TEXT);
            } else {
                b.setBackground(round(GLASS, 0.9f));
                b.setTextColor(TEXT);
            }
            grow(v, has, 1.06f);
        });
        return b;
    }

    /** .tv-menu row: label left, a muted value right; focused, white with dark text. */
    LinearLayout menuItem(String label, String value) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(cq(1.3f), cq(0.9f), cq(1.3f), cq(0.9f));
        row.setBackground(round(GLASS_SOFT, 0.8f));
        TextView l = text(label, 1.3f, TEXT, KynthosUi.Weight.MEDIUM, 1);
        TextView r = text(value == null ? "" : value, 1.3f, MUTED, KynthosUi.Weight.REGULAR, 1);
        row.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(r);
        row.setFocusable(true);
        row.setClickable(true);
        row.setOnFocusChangeListener((v, has) -> {
            row.setBackground(round(has ? TEXT : GLASS_SOFT, 0.8f));
            l.setTextColor(has ? DARK_TEXT : TEXT);
            l.setTypeface(KynthosUi.font(a, has ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.MEDIUM));
            r.setTextColor(has ? MENU_VALUE_FOCUSED : MUTED);
        });
        return row;
    }

    /** A pill in the night colour (.tv-meta span). */
    TextView meta(String label) {
        TextView t = text(label, 1.05f, ACCENT, KynthosUi.Weight.MEDIUM, 1);
        t.setPadding(cq(0.9f), cq(0.35f), cq(0.9f), cq(0.35f));
        GradientDrawable d = new GradientDrawable();
        d.setColor((ACCENT & 0x00FFFFFF) | (38 << 24));
        d.setCornerRadius(cq(5));
        t.setBackground(d);
        return t;
    }

    /** The glass status panel (.tv-status). */
    LinearLayout panel() {
        LinearLayout p = new LinearLayout(a);
        p.setOrientation(LinearLayout.VERTICAL);
        int pad = cq(1.4f);
        p.setPadding(pad, pad, pad, pad);
        GradientDrawable d = round(PANEL, 1.2f);
        d.setStroke(Math.max(1, cq(0.06f)), PANEL_LINE);
        p.setBackground(d);
        return p;
    }

    /** A thin progress bar (.bar), 0-1. */
    View bar(double fraction) {
        FrameLayout track = new FrameLayout(a);
        track.setBackground(round(Color.argb(36, 255, 255, 255), 0.3f));
        View fill = new View(a);
        fill.setBackground(round(ACCENT, 0.3f));
        track.addView(fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        track.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = (int) Math.round((r - l) * Math.max(0, Math.min(1, fraction)));
            if (fill.getLayoutParams().width != w) {
                fill.getLayoutParams().width = w;
                fill.post(fill::requestLayout);
            }
        });
        track.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cq(0.45f)));
        return track;
    }

    /** A rounded picture, cropped to fill. */
    ShapeableImageView image(float radiusCq) {
        ShapeableImageView image = new ShapeableImageView(a);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackgroundColor(SURFACE);
        if (radiusCq > 0) {
            image.setShapeAppearanceModel(ShapeAppearanceModel.builder().setAllCornerSizes(cq(radiusCq)).build());
        }
        return image;
    }

    /** A poster tile (.tv-tile): picture, a scrim, the title inside. */
    static final class Tile {
        final FrameLayout view;
        final ImageView image;
        final TextView label;

        Tile(FrameLayout view, ImageView image, TextView label) {
            this.view = view;
            this.image = image;
            this.label = label;
        }
    }

    Tile tile(int widthPx, int heightPx, String title) {
        FrameLayout f = new FrameLayout(a);
        ShapeableImageView img = image(CORNER);
        f.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View scrim = new View(a);
        GradientDrawable fade = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{Color.argb(200, 0, 0, 0), Color.argb(0, 0, 0, 0)});
        fade.setCornerRadii(new float[]{0, 0, 0, 0, cq(CORNER), cq(CORNER), cq(CORNER), cq(CORNER)});
        scrim.setBackground(fade);
        f.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx / 2, Gravity.BOTTOM));
        TextView label = text(title == null ? "" : title, 1.05f, Color.argb(217, 255, 255, 255), KynthosUi.Weight.BOLD, 2);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.setMargins(cq(0.8f), 0, cq(0.8f), cq(0.7f));
        f.addView(label, lp);
        f.setLayoutParams(new ViewGroup.MarginLayoutParams(widthPx, heightPx));
        f.setFocusable(true);
        f.setClickable(true);
        // A rounded outline, so the shadow follows the card.
        final int radius = cq(CORNER);
        f.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        f.setOnFocusChangeListener((v, has) -> {
            if (has) {
                v.setForeground(focusRing());
                v.setElevation(cq(1.2f));
            } else {
                v.setForeground(null);
                v.setElevation(0);
            }
            grow(v, has, 1.12f);
        });
        return new Tile(f, img, label);
    }

    /**
     * The focus ring by the Look: Double border (white, with a dark line that keeps it off bright art), Colour (one
     * line in the day colour), or Grow only (no ring). Crisp lines, no glow (round 131).
     */
    Drawable focusRing() {
        if ("grow".equals(FOCUS)) return null;
        GradientDrawable line = new GradientDrawable();
        line.setStroke(cq(0.26f), ringColor());
        line.setCornerRadius(cq(CORNER));
        if ("glow".equals(FOCUS)) return line;
        GradientDrawable gap = new GradientDrawable();
        gap.setStroke(Math.max(1, cq(0.12f)), (PAGE & 0x00FFFFFF) | (190 << 24));
        gap.setCornerRadius(Math.max(0, cq(CORNER) - cq(0.2f)));
        LayerDrawable ring = new LayerDrawable(new Drawable[]{line, gap});
        ring.setLayerInset(1, cq(0.26f), cq(0.26f), cq(0.26f), cq(0.26f));
        return ring;
    }

    /** The focus line's colour: white, or the day colour when the Look says Colour. */
    static int ringColor() {
        return "glow".equals(FOCUS) ? DAY : TEXT;
    }

    /** Remote hints (.tv-hint): pairs of key and what it does. */
    LinearLayout hints(String... keyThenAction) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i + 1 < keyThenAction.length; i += 2) {
            TextView key = text(keyThenAction[i], 1f, TEXT, KynthosUi.Weight.MEDIUM, 1);
            key.setPadding(cq(0.5f), cq(0.1f), cq(0.5f), cq(0.1f));
            GradientDrawable box = new GradientDrawable();
            box.setColor(GLASS);
            box.setCornerRadius(cq(0.4f));
            key.setBackground(box);
            LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) kp.setMarginStart(cq(2));
            row.addView(key, kp);
            TextView what = text(keyThenAction[i + 1], 1f, MUTED, KynthosUi.Weight.REGULAR, 1);
            LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wp.setMarginStart(cq(0.4f));
            row.addView(what, wp);
        }
        return row;
    }

    /** The fade over hero art: dark on the left and into the page at the bottom. */
    View heroShade() {
        View v = new View(a);
        GradientDrawable left = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{page(235), page(120), page(0)});
        GradientDrawable bottom = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{page(0), page(0), PAGE});
        v.setBackground(new LayerDrawable(new Drawable[]{left, bottom}));
        return v;
    }

    /** The game page's fade: almost solid on the left, clear from three quarters across. */
    View detailShade() {
        View v = new View(a);
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{page(247), page(191), page(0)});
        v.setBackground(d);
        return v;
    }

    /** The theme's page colour at the given opacity (0 to 255). */
    static int page(int alpha) {
        return (PAGE & 0x00FFFFFF) | (alpha << 24);
    }

    static void grow(View v, boolean on, float scale) {
        TvMotion.grow(v, on, scale);
    }

    /** Absolute placement inside a FrameLayout, from the top-left. */
    static FrameLayout.LayoutParams at(int left, int top, int width, int height) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, height);
        lp.leftMargin = left;
        lp.topMargin = top;
        return lp;
    }

    /** Absolute placement from the top-right. */
    static FrameLayout.LayoutParams atRight(int right, int top, int width, int height) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, height, Gravity.TOP | Gravity.END);
        lp.rightMargin = right;
        lp.topMargin = top;
        return lp;
    }
}
