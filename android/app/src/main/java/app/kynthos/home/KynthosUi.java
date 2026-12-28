package app.kynthos.home;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.res.ResourcesCompat;

import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.shape.ShapeAppearanceModel;
import app.kynthos.stream.R;

/**
 * The look of pc/doc/mockups/phone-ui.html, as Android views: its
 * colour tokens, Bai Jamjuree type, and its card, chip, button, bar and
 * section-header components. Sizes are the mock-up's CSS px, used as dp/sp.
 */
final class KynthosUi {
    // :root tokens of round-3-phone.html, E1 Neon crimson until PhoneTheme applies the phone's theme.
    static int PAGE = Color.parseColor("#070609");
    static int SURFACE = Color.parseColor("#131116");
    static int SURFACE_2 = Color.parseColor("#1B181F");
    static int BORDER = Color.parseColor("#2A2530");
    /** The neon (the icon's eye): highlights, the chosen tab, live eyebrows. */
    static int ACCENT = Color.parseColor("#FF2D55");
    /** The deep accent (the icon's sun): primary buttons. */
    static int ACCENT_DEEP = Color.parseColor("#D11A35");
    static int ACCENT_DIM = Color.argb(41, 209, 26, 53);
    /** Chip text: the neon, lighter. */
    static int SHINE = Color.parseColor("#FF6B7A");
    static int ON_ACCENT = Color.WHITE;
    /** The button you press, and the words on it (round 131: the day colour; the old look: the accent). */
    static int DAY = ACCENT;
    static int DAY_INK = Color.WHITE;
    /** A second button or a chip on a page, and one that sits on a picture. */
    static int CONTROL = Color.argb(31, 255, 255, 255);
    static final int ON_ART = Color.argb(184, 11, 12, 20);
    static int HERO_FROM = Color.parseColor("#1D1820");
    static int HERO_TO = Color.parseColor("#120F14");
    static int HERO_BORDER = Color.parseColor("#3A2A33");
    static int TEXT = Color.parseColor("#F3F1F6");
    static int MUTED = Color.parseColor("#A29EAE");
    static final int WARN = Color.parseColor("#F2B84B");
    static final int WARN_DIM = Color.argb(36, 242, 184, 75);
    static final int DANGER = Color.parseColor("#EF6B6B");
    static final int DANGER_DIM = Color.argb(36, 239, 107, 107);
    static final int OK = Color.parseColor("#4CD6A0");
    static final int OK_DIM = Color.argb(36, 76, 214, 160);
    static final int RADIUS = 14;
    static int RADIUS_OUTER = 26;
    static int RADIUS_INNER = 18;

    enum Weight { REGULAR, MEDIUM, SEMIBOLD, BOLD, MONO }

    enum Kind { NORMAL, PRIMARY, DANGER, OUTLINE, GHOST, WARN, OK }

    private KynthosUi() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static Typeface font(Context c, Weight w) {
        // No typewriter labels since rounds 131 (TV) and 132 (phone).
        if (w == Weight.MONO) w = Weight.MEDIUM;
        Typeface follow = Fonts.tvOverride(c, w == Weight.MONO, w == Weight.SEMIBOLD || w == Weight.BOLD);
        if (follow != null) return follow;
        return fontResource(c, w);
    }

    /** Bai Jamjuree or JetBrains Mono from the app's font resources (never the TV's chosen pair). */
    static Typeface fontResource(Context c, Weight w) {
        int id;
        switch (w) {
            case MEDIUM: id = R.font.bai_jamjuree_medium; break;
            case SEMIBOLD: id = R.font.bai_jamjuree_semibold; break;
            case BOLD: id = R.font.bai_jamjuree_bold; break;
            case MONO: id = R.font.jetbrains_mono; break;
            default: id = R.font.bai_jamjuree_regular; break;
        }
        try {
            Typeface t = ResourcesCompat.getFont(c, id);
            return t != null ? t : Typeface.DEFAULT;
        } catch (Exception e) {
            return Typeface.DEFAULT;
        }
    }

    /** A single-line (or `maxLines`) label in the mock-up's type. 0 = no limit. */
    static TextView text(Context c, String s, float sp, int color, Weight w, int maxLines) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(font(c, w));
        t.setIncludeFontPadding(false);
        t.setLineSpacing(0, 1.15f);
        if (maxLines > 0) {
            t.setMaxLines(maxLines);
            t.setEllipsize(TextUtils.TruncateAt.END);
        }
        return t;
    }

    static GradientDrawable rounded(int fill, int stroke, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != 0) {
            d.setStroke(dp(c, 1), stroke);
        }
        // Round 131: chips and small buttons are rounded blocks, not pills (a low bar still ends round).
        d.setCornerRadius(dp(c, PhoneTheme.look() && radiusDp >= 99 ? PILL_DP : radiusDp));
        return d;
    }

    /** What a chip's "pill" corner becomes in the Kynthos look. */
    private static final float PILL_DP = 13;

    /** Marks a background as a card or a sheet: rows inside one need no card of their own. */
    interface Ground {}

    static final class CardShape extends GradientDrawable implements Ground {}

    private static final class CardLayer extends LayerDrawable implements Ground {
        CardLayer(Drawable[] d) {
            super(d);
        }
    }

    /** A card or a sheet: one solid fill, no line. */
    static CardShape cardShape(int fill, float radiusPx) {
        CardShape d = new CardShape();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        return d;
    }

    /**
     * Glass surface with a subtle 1px highlight at the top edge.
     */
    static LayerDrawable glass(int fill, int stroke, float radiusDp, Context c) {
        if (PhoneTheme.look()) {
            // Round 131: solid cards with no lit edge; a line only when it says something (chosen, in use).
            boolean chip = radiusDp >= 20 && (fill == SURFACE || fill == KynthosBlocks.GLASS);
            GradientDrawable flat = rounded(chip ? CONTROL : fill, stroke == BORDER || stroke == KynthosBlocks.LINE ? 0 : stroke, chip ? 99 : radiusDp, c);
            return new CardLayer(new Drawable[]{flat});
        }
        GradientDrawable base = rounded(fill, stroke, radiusDp, c);
        // The lit top edge: a soft line that fades out toward both corners (round 79), never a hard bar.
        GradientDrawable highlight = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.TRANSPARENT, Color.argb(64, 255, 255, 255), Color.TRANSPARENT});
        float r = dp(c, radiusDp);
        highlight.setCornerRadius(r);
        int strokePx = stroke != 0 ? dp(c, 1) : 0;
        int insetX = Math.round(r * 0.8f);
        int h = Math.max(1, dp(c, 1f));
        LayerDrawable ld = new LayerDrawable(new Drawable[]{base, highlight}) {
            @Override
            protected void onBoundsChange(android.graphics.Rect bounds) {
                int bottomInset = Math.max(0, bounds.height() - strokePx - h);
                setLayerInset(1, insetX, strokePx, insetX, bottomInset);
                super.onBoundsChange(bounds);
            }
        };
        ld.setLayerInset(1, insetX, strokePx, insetX, 0);
        return ld;
    }

    /** .card: surface, 1px border, radius 14, padding 14. Under v79: glass, RADIUS_OUTER, 14dp padding. */
    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        if (PhoneTheme.isV79(c)) {
            l.setBackground(glass(SURFACE, BORDER, RADIUS_OUTER, c));
        } else {
            l.setBackground(rounded(SURFACE, BORDER, RADIUS, c));
        }
        int p = dp(c, 14);
        l.setPadding(p, p, p, p);
        return l;
    }

    /** Round 57 .group: a flat section with no card behind it; its rows sit on hairlines. */
    static LinearLayout group(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    /** Round 57 .group h4: a small muted heading, an optional hint or control on the right. */
    static LinearLayout groupTitle(Context c, String title, View right) {
        LinearLayout r = row(c);
        r.addView(text(c, title, 12, MUTED, Weight.MEDIUM, 1), grow());
        if (right != null) r.addView(right);
        return r;
    }

    /** Round 57 .ic: a round glass button (the back arrow, the gear). */
    static TextView roundButton(Context c, String glyph, int sizeDp) {
        if (app.kynthos.stream.BuildConfig.IS_TV) {
            TextView tv = text(c, glyph, 18, TEXT, Weight.REGULAR, 1);
            tv.setGravity(Gravity.CENTER);
            tv.setBackground(rounded(SURFACE, BORDER, sizeDp / 2f, c));
            tv.setMinWidth(dp(c, sizeDp));
            tv.setMinHeight(dp(c, sizeDp));
            KynthosViews.focusable(tv);
            return tv;
        }
        TextView t = KynthosBlocks.glyph(c, glyph);
        t.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 50, c));
        t.setMinWidth(dp(c, sizeDp));
        t.setMinHeight(dp(c, sizeDp));
        KynthosViews.focusable(t);
        return t;
    }

    /** .card.hero: the theme's gradient card at the top of Home. */
    static LinearLayout heroCard(Context c) {
        LinearLayout l = card(c);
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{HERO_FROM, HERO_TO, HERO_TO});
        d.setStroke(dp(c, 1), HERO_BORDER);
        d.setCornerRadius(dp(c, RADIUS));
        l.setBackground(d);
        return l;
    }

    /** .row: horizontal, centred vertically. */
    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    /** Takes the remaining width in a row (.grow). */
    static LinearLayout.LayoutParams grow() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams matchWidth() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static void marginTop(View v, Context c, int dpTop) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        LinearLayout.LayoutParams l = lp instanceof LinearLayout.LayoutParams ? (LinearLayout.LayoutParams) lp : matchWidth();
        l.topMargin = dp(c, dpTop);
        v.setLayoutParams(l);
    }

    /** .dot: accent (or warn) dot with a soft ring. */
    static View dot(Context c, boolean warn) {
        View v = new View(c);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(warn ? WARN : ACCENT);
        d.setStroke(dp(c, 4), warn ? WARN_DIM : ACCENT_DIM);
        v.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, 16), dp(c, 16));
        lp.setMarginEnd(dp(c, 6));
        v.setLayoutParams(lp);
        return v;
    }

    /** .chip, .chip.ghost, .chip.warn: 11sp pill. */
    static TextView chip(Context c, String s, Kind kind) {
        int fg = kind == Kind.GHOST ? MUTED : kind == Kind.WARN ? WARN : kind == Kind.OK ? OK : SHINE;
        TextView t = text(c, s, 11, fg, Weight.MEDIUM, 1);
        int bg = kind == Kind.GHOST ? Color.TRANSPARENT : kind == Kind.WARN ? WARN_DIM : kind == Kind.OK ? OK_DIM : ACCENT_DIM;
        t.setBackground(rounded(bg, kind == Kind.GHOST ? BORDER : 0, 999, c));
        t.setPadding(dp(c, 9), dp(c, 4), dp(c, 9), dp(c, 4));
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** .btn (.primary, .danger, .outline): 13sp semibold, radius 12, padding 10/12. */
    static TextView button(Context c, String s, Kind kind) {
        if (app.kynthos.stream.BuildConfig.IS_TV) return legacyButton(c, s, kind);
        if (kind == Kind.PRIMARY) return KynthosBlocks.button(c, s, true);
        TextView t = KynthosBlocks.button(c, s, false);
        if (kind == Kind.DANGER) {
            t.setTextColor(DANGER);
            t.setBackground(KynthosBlocks.shape(DANGER_DIM, 0, KynthosBlocks.buttonRadius(), c));
        } else if (kind == Kind.OUTLINE || kind == Kind.GHOST) {
            t.setBackground(KynthosBlocks.shape(Color.TRANSPARENT, KynthosBlocks.LINE, KynthosBlocks.buttonRadius(), c));
        }
        return t;
    }

    /** .btns: equal-width buttons with 8dp gaps. */
    static LinearLayout buttons(Context c, View... items) {
        LinearLayout l = row(c);
        for (int i = 0; i < items.length; i++) {
            LinearLayout.LayoutParams lp = grow();
            if (i > 0) lp.setMarginStart(dp(c, 8));
            l.addView(items[i], lp);
        }
        return l;
    }

    /** .bar: 6dp track with an accent (or warn) fill, 0-1000. */
    static android.widget.ProgressBar bar(Context c, int permille, boolean warn) {
        android.widget.ProgressBar b = new android.widget.ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        b.setMax(1000);
        b.setProgress(Math.max(0, Math.min(1000, permille)));
        b.setProgressTintList(ColorStateList.valueOf(warn ? WARN : PhoneTheme.look() ? ACCENT_DEEP : ACCENT));
        b.setProgressBackgroundTintList(ColorStateList.valueOf(PhoneTheme.look() ? CONTROL : SURFACE_2));
        b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 6)));
        return b;
    }

    /** .section-h: 4x16 accent bar, 15sp semibold title, optional accent "more" link on the right. */
    static LinearLayout sectionHeader(Context c, String title, String more, View.OnClickListener onMore) {
        if (!app.kynthos.stream.BuildConfig.IS_TV) return KynthosBlocks.section(c, title, more, onMore);
        LinearLayout l = row(c);
        View bar = new View(c);
        bar.setBackground(rounded(ACCENT, 0, 2, c));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(c, 4), dp(c, 16));
        bp.setMarginEnd(dp(c, 8));
        l.addView(bar, bp);
        l.addView(text(c, title, 15, TEXT, Weight.SEMIBOLD, 1), grow());
        if (more != null) {
            TextView m = text(c, more, 12, ACCENT, Weight.MEDIUM, 1);
            m.setPadding(dp(c, 8), dp(c, 4), 0, dp(c, 4));
            m.setOnClickListener(onMore);
            KynthosViews.focusable(m);
            l.addView(m, wrap());
        }
        return l;
    }

    /** The TV's button, as before the phone blocks (dp sizes, not a share of the screen width). */
    private static TextView legacyButton(Context c, String s, Kind kind) {
        int fg = kind == Kind.PRIMARY ? ON_ACCENT : kind == Kind.DANGER ? DANGER : TEXT;
        TextView t = text(c, s, 13, fg, Weight.SEMIBOLD, 1);
        int bg = kind == Kind.DANGER ? DANGER_DIM : kind == Kind.OUTLINE ? Color.TRANSPARENT : SURFACE_2;
        if (kind == Kind.PRIMARY) {
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{PhoneTheme.mix(ACCENT_DEEP, Color.WHITE, 0.08f), PhoneTheme.mix(ACCENT_DEEP, Color.BLACK, 0.2f)});
            g.setCornerRadius(dp(c, 12));
            t.setBackground(g);
        } else {
            t.setBackground(rounded(bg, kind == Kind.OUTLINE ? BORDER : 0, 12, c));
        }
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        KynthosViews.focusable(t);
        return t;
    }

    /** .cover: radius 10 image, gradient placeholder until the art loads. */
    static ImageView cover(Context c, int wDp, int hDp) {
        ShapeableImageView image = new ShapeableImageView(c);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{PhoneTheme.mix(SURFACE_2, Color.WHITE, 0.08f), SURFACE}));
        image.setShapeAppearanceModel(ShapeAppearanceModel.builder().setAllCornerSizes(dp(c, 10)).build());
        image.setLayoutParams(new LinearLayout.LayoutParams(dp(c, wDp), dp(c, hDp)));
        KynthosViews.focusable(image);
        return image;
    }

    /** .onair (round-4-phone.html): "● LIVE" in white on the neon, for the game that is streaming. */
    static TextView liveBadge(Context c) {
        TextView t = text(c, "● LIVE", 9, Color.WHITE, Weight.MONO, 1);
        t.setLetterSpacing(0.08f);
        t.setPadding(dp(c, 6), dp(c, 3), dp(c, 6), dp(c, 3));
        t.setBackground(rounded(ACCENT, 0, 6, c));
        return t;
    }

    /** .art.on-air: a 2dp neon ring over a poster while its game streams (null clears it). */
    static void onAir(View poster, boolean live) {
        if (android.os.Build.VERSION.SDK_INT < 23) return; // no foregrounds before Android 6
        if (!live) {
            poster.setForeground(null);
            return;
        }
        GradientDrawable ring = rounded(Color.TRANSPARENT, 0, 10, poster.getContext());
        ring.setStroke(dp(poster.getContext(), 2), ACCENT);
        poster.setForeground(ring);
    }

    /** .strip: a sideways row of views with 10dp gaps. */
    static android.widget.HorizontalScrollView strip(Context c, View... items) {
        LinearLayout l = row(c);
        for (int i = 0; i < items.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    items[i].getLayoutParams() != null ? items[i].getLayoutParams().width : ViewGroup.LayoutParams.WRAP_CONTENT,
                    items[i].getLayoutParams() != null ? items[i].getLayoutParams().height : ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.setMarginStart(dp(c, 10));
            l.addView(items[i], lp);
        }
        android.widget.HorizontalScrollView s = new android.widget.HorizontalScrollView(c);
        s.setHorizontalScrollBarEnabled(false);
        s.setClipToPadding(false);
        s.addView(l);
        return s;
    }

    // ---------------------------------------------------------------- Controls

    interface OnPick {
        void pick(int index);
    }

    /** .seg: segmented control; the chosen segment is filled with the accent. */
    static LinearLayout seg(Context c, String[] labels, int selected, OnPick onPick) {
        if (!app.kynthos.stream.BuildConfig.IS_TV) return KynthosBlocks.seg(c, labels, selected, onPick);
        LinearLayout l = row(c);
        l.setBackground(rounded(SURFACE_2, 0, 12, c));
        int p = dp(c, 3);
        l.setPadding(p, p, p, p);
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            boolean on = i == selected;
            TextView t = text(c, labels[i], 12, on ? ON_ACCENT : MUTED, on ? Weight.SEMIBOLD : Weight.REGULAR, 1);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(c, 4), dp(c, 7), dp(c, 4), dp(c, 7));
            if (on) t.setBackground(rounded(ACCENT_DEEP, 0, 9, c));
            KynthosViews.focusable(t);
            t.setOnClickListener(v -> onPick.pick(index));
            LinearLayout.LayoutParams lp = grow();
            if (i > 0) lp.setMarginStart(p);
            l.addView(t, lp);
        }
        return l;
    }

    interface OnToggle {
        void toggled(boolean on);
    }

    /** .toggle: 38x22 switch, accent when on. Tapping flips it and reports the new state. */
    static View toggle(Context c, boolean initial, OnToggle onToggle) {
        if (!app.kynthos.stream.BuildConfig.IS_TV) return KynthosBlocks.toggle(c, initial, onToggle);
        android.widget.FrameLayout f = new android.widget.FrameLayout(c);
        View thumb = new View(c);
        boolean[] on = {initial};
        Runnable paint = () -> {
            f.setBackground(rounded(on[0] ? ACCENT_DEEP : SURFACE_2, on[0] ? ACCENT_DEEP : BORDER, 11, c));
            GradientDrawable t = new GradientDrawable();
            t.setShape(GradientDrawable.OVAL);
            t.setColor(on[0] ? ON_ACCENT : MUTED);
            thumb.setBackground(t);
            android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(dp(c, 16), dp(c, 16));
            lp.gravity = Gravity.CENTER_VERTICAL | (on[0] ? Gravity.END : Gravity.START);
            lp.setMargins(dp(c, 2), 0, dp(c, 2), 0);
            thumb.setLayoutParams(lp);
        };
        f.addView(thumb);
        paint.run();
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 38), dp(c, 22)));
        KynthosViews.focusable(f);
        f.setOnClickListener(v -> {
            on[0] = !on[0];
            paint.run();
            onToggle.toggled(on[0]);
        });
        return f;
    }

    /** .check: 18dp box, accent with a tick when on. */
    static TextView check(Context c, boolean on) {
        TextView t = text(c, on ? "✓" : "", 12, ON_ACCENT, Weight.BOLD, 1);
        t.setGravity(Gravity.CENTER);
        t.setBackground(rounded(on ? ACCENT : Color.TRANSPARENT, on ? ACCENT : BORDER, 5, c));
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 18), dp(c, 18)));
        return t;
    }

    /** .banner.warn / .banner.info: tinted box with a leading mark. */
    static LinearLayout banner(Context c, boolean warn) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        int fill = warn ? Color.argb(26, 242, 184, 75) : ACCENT_DIM;
        int edge = warn ? Color.argb(77, 242, 184, 75) : (ACCENT_DEEP & 0x00FFFFFF) | (77 << 24);
        l.setBackground(rounded(fill, edge, 12, c));
        int p = dp(c, 12);
        l.setPadding(p, p, p, p);
        return l;
    }

    /**
     * .list: rows separated by 1dp border lines, 11dp vertical padding.
     * Each row is a label that grows and an optional control on the right.
     */
    static LinearLayout list(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout listRow(Context c, LinearLayout list, String label, View control) {
        if (list.getChildCount() > 0) {
            View line = new View(c);
            line.setBackgroundColor(BORDER);
            list.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 1)));
        }
        LinearLayout r = row(c);
        r.setPadding(0, dp(c, 12), 0, dp(c, 12));
        if (label != null) {
            r.addView(text(c, label, 14, TEXT, Weight.REGULAR, 2), grow());
        }
        if (control != null) {
            r.addView(control);
        }
        list.addView(r, matchWidth());
        return r;
    }

    /** Opens a sheet all the way: on a phone held sideways the half-open state shows only the title, no buttons. */
    static void openFully(com.google.android.material.bottomsheet.BottomSheetDialog d) {
        d.getBehavior().setSkipCollapsed(true);
        // Content that loads after opening makes the sheet grow; a full-height resting place lets it follow.
        d.getBehavior().setPeekHeight(d.getContext().getResources().getDisplayMetrics().heightPixels);
        d.getBehavior().setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
    }

    /**
     * .sheet: a bottom sheet over a dimmed screen, surface colour, 26dp top
     * corners, a grab handle, 12dp between blocks. Returns the dialog; add
     * blocks with {@link #sheetAdd}.
     */
    static com.google.android.material.bottomsheet.BottomSheetDialog sheet(android.app.Activity a, LinearLayout body) {
        if (!app.kynthos.stream.BuildConfig.IS_TV) return KynthosBlocks.sheet(a, body);
        com.google.android.material.bottomsheet.BottomSheetDialog d = new com.google.android.material.bottomsheet.BottomSheetDialog(a);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(SURFACE);
        bg.setStroke(dp(a, 1), BORDER);
        float r = dp(a, 26);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackground(bg);
        body.setPadding(dp(a, 16), dp(a, 10), dp(a, 16), dp(a, 22));
        View grab = new View(a);
        grab.setBackground(rounded(BORDER, 0, 3, a));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(dp(a, 40), dp(a, 5));
        gp.gravity = Gravity.CENTER_HORIZONTAL;
        gp.bottomMargin = dp(a, 2);
        body.addView(grab, gp);
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        scroll.addView(body);
        d.setContentView(scroll);
        d.setOnShowListener(x -> {
            View container = d.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (container != null) container.setBackgroundColor(Color.TRANSPARENT);
            openFully(d);
        });
        if (d.getWindow() != null) {
            d.getWindow().setDimAmount(0.62f);
        }
        return d;
    }

    static void sheetAdd(Context c, LinearLayout body, View v) {
        LinearLayout.LayoutParams lp = matchWidth();
        lp.topMargin = dp(c, 12);
        body.addView(v, lp);
    }

    /** A page title row: big text on the left, optional chip on the right (.row.between .big). */
    static LinearLayout pageTitle(Context c, String title, View right) {
        LinearLayout r = row(c);
        r.addView(text(c, title, 22, TEXT, Weight.BOLD, 1), grow());
        if (right != null) r.addView(right);
        return r;
    }

    /** A card title row: 15sp semibold on the left, tiny muted text or a view on the right. */
    static LinearLayout cardTitle(Context c, String title, View right) {
        LinearLayout r = row(c);
        r.addView(text(c, title, 15, TEXT, Weight.SEMIBOLD, 1), grow());
        if (right != null) r.addView(right);
        return r;
    }

    interface OnArt {
        void pick(KynthosApi.ArtCandidate c);
    }

    /**
     * SteamGridDB choices in two columns that always fit the dialog, for
     * every shape: each image takes half the row and keeps its own ratio.
     */
    static android.widget.ScrollView artGrid(android.app.Activity a, KynthosApi api, java.util.List<KynthosApi.ArtCandidate> list, OnArt onPick) {
        LinearLayout rows = new LinearLayout(a);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(a, 16), dp(a, 8), dp(a, 16), dp(a, 8));
        // A dialog is narrower than the screen; size from a safe estimate of its width.
        int cell = (a.getResources().getDisplayMetrics().widthPixels - dp(a, 120)) / 2;
        for (int i = 0; i < list.size(); i += 2) {
            LinearLayout row = row(a);
            for (int j = i; j < Math.min(i + 2, list.size()); j++) {
                KynthosApi.ArtCandidate c = list.get(j);
                float ratio = c.width > 0 && c.height > 0 ? (float) c.height / c.width : 1.5f;
                ImageView image = cover(a, 10, 10);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                KynthosImages.load(a, api, c.thumb, image, cell);
                image.setOnClickListener(v -> onPick.pick(c));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Math.round(cell * Math.min(ratio, 2f)), 1f);
                lp.setMargins(dp(a, 4), dp(a, 4), dp(a, 4), dp(a, 4));
                row.addView(image, lp);
            }
            if (row.getChildCount() == 1) {
                // Keep a lone last image half wide, like the others.
                row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
            }
            rows.addView(row, matchWidth());
        }
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        scroll.addView(rows);
        return scroll;
    }

    static TextView tiny(Context c, String s) {
        return text(c, s, 11, MUTED, Weight.REGULAR, 0);
    }

    static TextView small(Context c, String s, int color) {
        return text(c, s, 13, color, Weight.REGULAR, 0);
    }
}
