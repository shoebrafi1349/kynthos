package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The shared building blocks of the phone app, taken from the approved prototype (round-57-phone-prototype.html).
 * Every size is a cqw: 1% of the phone's width, so 9.6cqw is 103 px on the 1080 px Note. Screens build from these
 * (page background, header, round icon buttons, section headings, rows, switches, segments, sheets, toasts) and
 * never repeat a size of their own.
 */
final class KynthosBlocks {
    private KynthosBlocks() {}

    /** The glass fill of the prototype's --glass, rgba(24,19,31,.78). */
    static final int OLD_GLASS = Color.argb(199, 24, 19, 31);
    /** What a card is filled with now (PhoneTheme sets it). */
    static int GLASS = OLD_GLASS;
    /** --line, rgba(255,255,255,.09). */
    static final int OLD_LINE = Color.argb(23, 255, 255, 255);
    static int LINE = OLD_LINE;
    /** Switch off track, rgba(255,255,255,.14). */
    private static final int TRACK = Color.argb(36, 255, 255, 255);
    static final int OLD_SHEET = Color.parseColor("#16121C");
    static int SHEET = OLD_SHEET;

    private static final int MAX_BASE_DP = 440;

    /** cqw as pixels. */
    static int cqw(Context c, float v) {
        android.util.DisplayMetrics m = c.getResources().getDisplayMetrics();
        int width = m.widthPixels;
        // Sideways or on a tablet the pieces keep a phone's size; the page gets more room instead.
        if (!app.kynthos.stream.BuildConfig.IS_TV) width = Math.min(Math.min(width, m.heightPixels), Math.round(MAX_BASE_DP * m.density));
        return Math.round(v * width / 100f);
    }

    /** A label sized in cqw (not scaled by the font setting: the prototype's sizes are ratios of the width). */
    static TextView text(Context c, String s, float sizeCqw, int color, KynthosUi.Weight w) {
        TextView t = KynthosUi.text(c, s, 12, color, w, 0);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, cqw(c, sizeCqw));
        return t;
    }

    static GradientDrawable shape(int fill, int stroke, float radiusCqw, Context c) {
        boolean look = PhoneTheme.look();
        if (look && fill == GLASS && radiusCqw >= 5.5f) {
            // Pills and round buttons were made of card glass; on a solid card they need a step of their own.
            fill = KynthosUi.CONTROL;
            if (stroke == LINE) stroke = 0;
            radiusCqw = 3.2f;
        } else if (look && fill == GLASS) {
            // Round 131: a card is one solid step up from the page, with no hairline around it.
            if (stroke == LINE) stroke = 0;
            GradientDrawable card = KynthosUi.cardShape(fill, cqw(c, radiusCqw >= 6 ? 3.4f : Math.max(radiusCqw, 3.4f)));
            if (stroke != 0) card.setStroke(Math.max(1, KynthosUi.dp(c, 1.5f)), stroke);
            return card;
        }
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != 0) d.setStroke(Math.max(1, KynthosUi.dp(c, 1) / 2 + 1), stroke);
        d.setCornerRadius(cqw(c, radiusCqw));
        return d;
    }

    // ---------------------------------------------------------------- page background

    /** The page: --page with the lamp, two soft radial glows (top right, left middle). */
    static final class Lamp extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int page;
        /** Round 131: where the landscape behind the title ends, in pixels; 0 for a page that starts with a picture. */
        private int sceneBottom;
        private KynthosScene.Time time = KynthosScene.Time.DUSK;

        Lamp(int page) {
            this.page = page;
        }

        private int inset;

        void scene(int bottom, int top, KynthosScene.Time when) {
            if (bottom == sceneBottom && top == inset && when == time) return;
            sceneBottom = bottom;
            inset = top;
            time = when;
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            canvas.drawColor(page);
            if (PhoneTheme.look()) {
                KynthosScene.draw(canvas, w, sceneBottom, inset, PhoneTheme.current(), time);
                return;
            }
            glow(canvas, w, h, 0.85f, 0f, 0.80f, 0.50f, Color.argb(107, 150, 40, 110));
            glow(canvas, w, h, 0f, 0.60f, 0.70f, 0.45f, Color.argb(82, 60, 30, 120));
        }

        /** An ellipse radial-gradient: centre at (cx, cy) of the box, the given radii as fractions, fading out at 70%. */
        private void glow(Canvas canvas, int w, int h, float cx, float cy, float rx, float ry, int color) {
            canvas.save();
            float px = cx * w;
            float py = cy * h;
            // closest-side ellipse of the CSS "80% 50%": radii are the given share of the box.
            float radiusX = rx * w;
            float radiusY = ry * h;
            canvas.translate(px, py);
            canvas.scale(1f, radiusY / radiusX);
            paint.setShader(new RadialGradient(0, 0, radiusX, new int[]{color, Color.TRANSPARENT},
                    new float[]{0f, 0.7f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(0, 0, radiusX, paint);
            paint.setShader(null);
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(ColorFilter colorFilter) {}

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }

    /** Puts the page background (the lamp) behind a screen. */
    static void page(View root) {
        root.setBackground(new Lamp(KynthosUi.PAGE));
    }

    /** Draws the landscape behind {@code header} (a child of {@code root}), up to the top edge of the screen. */
    static void scene(View root, View header, KynthosScene.Time time) {
        if (!(root.getBackground() instanceof Lamp)) return;
        Lamp lamp = (Lamp) root.getBackground();
        Runnable place = () -> lamp.scene(header.getVisibility() == View.VISIBLE ? header.getBottom() : 0, header.getTop(), time);
        header.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> place.run());
        // A header that is hidden gets no layout of its own, so the landscape would stay behind the list.
        root.getViewTreeObserver().addOnGlobalLayoutListener(place::run);
        place.run();
    }

    /** Room above a title for the landscape, less when the screen is short. */
    static int sceneTop(Context c) {
        if (!PhoneTheme.look()) return cqw(c, 1);
        android.util.DisplayMetrics m = c.getResources().getDisplayMetrics();
        return cqw(c, m.heightPixels / m.density <= 480 ? 1.5f : 13);
    }

    // ---------------------------------------------------------------- header

    /** .ic: a 9.6cqw round glass button holding a glyph, or any drawn view. */
    static FrameLayout iconButton(Context c, View glyph, String description, View.OnClickListener onClick) {
        FrameLayout f = new FrameLayout(c);
        f.setBackground(PhoneTheme.look() ? shape(KynthosUi.ON_ART, 0, 3, c) : shape(GLASS, LINE, 50, c));
        int s = cqw(c, 9.6f);
        f.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        f.addView(glyph, gp);
        f.setContentDescription(description);
        KynthosViews.focusable(f);
        if (onClick != null) f.setOnClickListener(v -> {
            pressed(v);
            onClick.onClick(v);
        });
        return f;
    }

    /** A glyph label at the prototype's .ic size, 4.2cqw. */
    static TextView glyph(Context c, String g) {
        TextView t = text(c, g, 4.2f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** A drawn glyph: the magnifier, the gear, the power key and the back chevron, with no font behind them. */
    static View icon(Context c, Icon kind, float sizeCqw, int color) {
        return new IconView(c, kind, cqw(c, sizeCqw), color);
    }

    /** Tag for a header view that keeps its own width (the round 62 "Feel: Light" chip) instead of a round button's. */
    static final String CHIP_TAG = "head-chip";

    /** .head: the big title on the left (7cqw, or 5.6cqw on a sub page), round icon buttons on the right. */
    static LinearLayout header(Context c, String title, boolean sub, View... buttons) {
        LinearLayout h = KynthosUi.row(c);
        h.setPadding(cqw(c, 5), sceneTop(c), cqw(c, 5), cqw(c, 3));
        TextView t = text(c, title, sub ? 5.6f : 7f, KynthosUi.TEXT, PhoneTheme.look() ? KynthosUi.Weight.BOLD : KynthosUi.Weight.SEMIBOLD);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setLetterSpacing(-0.01f);
        h.addView(t, KynthosUi.grow());
        for (int i = 0; i < buttons.length; i++) {
            boolean chip = CHIP_TAG.equals(buttons[i].getTag());
            LinearLayout.LayoutParams lp = chip
                    ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    : new LinearLayout.LayoutParams(cqw(c, 9.6f), cqw(c, 9.6f));
            if (i > 0) lp.setMarginStart(cqw(c, 3));
            h.addView(buttons[i], lp);
        }
        return h;
    }

    private static void pressed(View v) {
        v.animate().cancel();
        v.setScaleX(0.97f);
        v.setScaleY(0.97f);
        v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
    }

    // ---------------------------------------------------------------- buttons

    static float buttonRadius() {
        return PhoneTheme.look() ? 3.2f : 6f;
    }

    /** .btn: 11cqw tall pill, glass and a hairline; .btn.p: the accent gradient. */
    static TextView button(Context c, String label, boolean primary) {
        boolean look = PhoneTheme.look();
        TextView t = text(c, label, 3.8f, primary ? (look ? KynthosUi.DAY_INK : Color.WHITE) : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setMinHeight(cqw(c, 11));
        t.setPadding(cqw(c, 4.4f), 0, cqw(c, 4.4f), 0);
        if (look) {
            t.setBackground(shape(primary ? KynthosUi.DAY : KynthosUi.CONTROL, 0, buttonRadius(), c));
        } else if (primary) {
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{KynthosUi.ACCENT, KynthosUi.ACCENT_DEEP});
            g.setCornerRadius(cqw(c, 6));
            t.setBackground(g);
        } else {
            t.setBackground(shape(GLASS, LINE, 6, c));
        }
        KynthosViews.focusable(t);
        return t;
    }

    // ---------------------------------------------------------------- sections and rows

    /** .sec: a plain 4.6cqw semibold title, an optional muted link at the right, 5cqw above and 2.6cqw below. */
    static LinearLayout section(Context c, String title, String link, View.OnClickListener onLink) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.BOTTOM);
        l.setPadding(0, cqw(c, 5), 0, cqw(c, 2.6f));
        boolean v79 = PhoneTheme.isV79(c);
        l.addView(text(c, title, v79 ? 4.6f : 4.6f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), KynthosUi.grow());
        if (link != null) {
            boolean label = v79 && onLink == null;
            TextView a = text(c, link, label ? 3.1f : 3.4f, label ? KynthosUi.MUTED : v79 ? KynthosUi.ACCENT : KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            KynthosViews.focusable(a);
            if (onLink != null) a.setOnClickListener(onLink);
            l.addView(a, KynthosUi.wrap());
        }
        return l;
    }

    /** .rows: the container; each .row sits on a hairline, the first under a top hairline. */
    static LinearLayout rows(Context c) {
        if (PhoneTheme.look()) return new Rows(c);
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        View top = new View(c);
        top.setBackgroundColor(LINE);
        l.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return l;
    }

    /** Round 131: the rows of a page stand on one card. Inside a sheet or another card they stand on that instead. */
    static final class Rows extends LinearLayout {
        private int count;

        Rows(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setBackground(KynthosUi.cardShape(KynthosUi.SURFACE, cqw(c, 4.4f)));
            setPadding(cqw(c, 4), cqw(c, 1), cqw(c, 4), cqw(c, 1));
        }

        /** The card's own heading, above its rows. */
        void heading(String title) {
            TextView t = text(getContext(), title, 4.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
            t.setPadding(0, cqw(getContext(), 3), 0, cqw(getContext(), 0.6f));
            addView(t, 0, KynthosUi.matchWidth());
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            for (android.view.ViewParent p = getParent(); p instanceof View; p = p.getParent()) {
                if (((View) p).getBackground() instanceof KynthosUi.Ground) {
                    setBackground(null);
                    setPadding(0, 0, 0, 0);
                    return;
                }
            }
        }

        @Override
        public void removeAllViews() {
            super.removeAllViews();
            count = 0;
        }
    }

    /**
     * .row: label (3.8cqw) with an optional muted second line (3.1cqw), a value or control at the right, padded 3.6cqw
     * top and bottom, a hairline underneath. Returns the row so a click can be attached.
     */
    static LinearLayout row(Context c, LinearLayout rows, String label, String small, View right) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, cqw(c, 3.6f), 0, cqw(c, 3.6f));
        LinearLayout left = new LinearLayout(c);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(text(c, label, 3.8f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR));
        if (small != null) left.addView(text(c, small, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        r.addView(left, KynthosUi.grow());
        if (right != null) {
            LinearLayout.LayoutParams lp = KynthosUi.wrap();
            // Keep a size the control asked for (a switch is 10 x 6 cqw); wrapping it squeezed the track to the knob.
            ViewGroup.LayoutParams own = right.getLayoutParams();
            if (own != null && own.width > 0) lp.width = own.width;
            if (own != null && own.height > 0) lp.height = own.height;
            lp.gravity = Gravity.CENTER_VERTICAL;
            lp.setMarginStart(cqw(c, 3));
            r.addView(right, lp);
        }
        KynthosViews.focusable(r);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(LINE);
        if (!(rows instanceof Rows)) {
            box.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        } else if (((Rows) rows).count++ > 0) {
            box.addView(line, 0, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, KynthosUi.dp(c, 1)));
        }
        rows.addView(box, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    /** .row .v: the muted value at a row's right (3.4cqw). */
    static TextView value(Context c, String s) {
        return text(c, s, 3.4f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
    }

    // ---------------------------------------------------------------- switch and segments

    /** .sw: a 10 x 6cqw switch, rgba white track, the accent when on. Tapping flips it. */
    static View toggle(Context c, boolean initial, KynthosUi.OnToggle onToggle) {
        FrameLayout f = new FrameLayout(c);
        View thumb = new View(c);
        boolean[] on = {initial};
        Runnable paint = () -> {
            f.setBackground(shape(on[0] ? switchOn() : TRACK, 0, 3, c));
            GradientDrawable t = new GradientDrawable();
            t.setShape(GradientDrawable.OVAL);
            t.setColor(on[0] ? Color.WHITE : Color.parseColor("#CFC9D8"));
            thumb.setBackground(t);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(cqw(c, 4.4f), cqw(c, 4.4f));
            lp.gravity = Gravity.CENTER_VERTICAL | (on[0] ? Gravity.END : Gravity.START);
            lp.setMargins(cqw(c, 0.8f), 0, cqw(c, 0.8f), 0);
            thumb.setLayoutParams(lp);
        };
        f.addView(thumb);
        paint.run();
        // setToggle() redraws it from outside (a value read from the TV) without calling onToggle.
        f.setTag(new java.util.function.Consumer<Boolean>() {
            @Override
            public void accept(Boolean v) {
                on[0] = v;
                paint.run();
            }
        });
        f.setLayoutParams(new LinearLayout.LayoutParams(cqw(c, 10), cqw(c, 6)));
        KynthosViews.focusable(f);
        f.setOnClickListener(v -> {
            on[0] = !on[0];
            if (onToggle != null) onToggle.toggled(on[0]);
            KynthosMotion.tick(v);
            if (!KynthosMotion.enabledFor(v) || f.getWidth() == 0) {
                paint.run();
                return;
            }
            // The knob slides across while the track fades to its new colour; the final state is then laid out.
            int margin = cqw(c, 0.8f);
            // Measured from where the knob is laid out now, so a second tap mid-slide turns it around cleanly.
            float span = f.getWidth() - thumb.getWidth() - 2 * margin;
            boolean laidAtEnd = (((FrameLayout.LayoutParams) thumb.getLayoutParams()).gravity & Gravity.END) == Gravity.END;
            float travel = on[0] ? (laidAtEnd ? 0f : span) : (laidAtEnd ? -span : 0f);
            GradientDrawable track = shape(on[0] ? TRACK : switchOn(), 0, 3, c);
            f.setBackground(track);
            android.animation.ValueAnimator fade = android.animation.ValueAnimator.ofArgb(on[0] ? TRACK : switchOn(), on[0] ? switchOn() : TRACK);
            fade.setDuration(KynthosMotion.KNOB_MS);
            fade.addUpdateListener(an -> track.setColor((int) an.getAnimatedValue()));
            fade.start();
            thumb.animate().cancel();
            KynthosMotion.slideKnob(thumb, travel, () -> {
                thumb.setTranslationX(0f);
                paint.run();
            });
        });
        return f;
    }

    private static int switchOn() {
        return PhoneTheme.look() ? KynthosUi.ACCENT_DEEP : KynthosUi.ACCENT;
    }

    /** Puts a switch made by {@link #toggle} on or off without telling its listener. */
    @SuppressWarnings("unchecked")
    static void setToggle(View toggle, boolean on) {
        Object tag = toggle.getTag();
        if (tag instanceof java.util.function.Consumer) ((java.util.function.Consumer<Boolean>) tag).accept(on);
    }

    /** .seg: mono 3cqw segments on a faint track, the chosen one filled with the accent. */
    static LinearLayout seg(Context c, String[] labels, int selected, KynthosUi.OnPick onPick) {
        LinearLayout l = KynthosUi.row(c);
        l.setBackground(PhoneTheme.isV79(c) ? shape(Color.argb(18, 255, 255, 255), 0, 3.2f, c)
                : shape(Color.argb(15, 255, 255, 255), 0, 4, c));
        int p = cqw(c, 0.8f);
        l.setPadding(p, p, p, p);
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            boolean on = i == selected;
            boolean v79 = PhoneTheme.isV79(c);
            // Round 79: words in the app's own type (not monospace); the chosen one sits on a soft light chip.
            TextView t = text(c, labels[i], v79 ? 3.2f : 3f, on ? (v79 ? KynthosUi.ON_ACCENT : Color.WHITE) : KynthosUi.MUTED, v79 ? (on ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.MEDIUM) : KynthosUi.Weight.MONO);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setPadding(cqw(c, 2.8f), cqw(c, 1.4f), cqw(c, 2.8f), cqw(c, 1.4f));
            if (on) t.setBackground(v79 ? shape(KynthosUi.ACCENT, 0, 2.6f, c) : shape(KynthosUi.ACCENT, 0, 3, c));
            KynthosViews.focusable(t);
            t.setOnClickListener(v -> onPick.pick(index));
            l.addView(t, KynthosUi.wrap());
        }
        return l;
    }

    // ---------------------------------------------------------------- sheet and toast

    /**
     * The prototype's sheet: #16121c, 6cqw top corners, a 12 x 1.2cqw grab, padding 3 / 5 / 8cqw, over a dimmed page.
     * Returns the dialog; fill {@code body} before or after showing.
     */
    static com.google.android.material.bottomsheet.BottomSheetDialog sheet(Activity a, LinearLayout body) {
        com.google.android.material.bottomsheet.BottomSheetDialog d = new com.google.android.material.bottomsheet.BottomSheetDialog(a);
        float r = cqw(a, 6);
        GradientDrawable bg = new KynthosUi.CardShape();
        bg.setColor(SHEET);
        if (!PhoneTheme.look()) bg.setStroke(1, LINE);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackground(bg);
        body.setPadding(cqw(a, 5), cqw(a, 3), cqw(a, 5), cqw(a, 8));
        View grab = new View(a);
        grab.setBackground(shape(Color.argb(51, 255, 255, 255), 0, 1, a));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(cqw(a, 12), cqw(a, 1.2f));
        gp.gravity = Gravity.CENTER_HORIZONTAL;
        gp.bottomMargin = cqw(a, 4);
        body.addView(grab, gp);
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        scroll.addView(body);
        d.setContentView(scroll);
        d.setOnShowListener(x -> {
            View container = d.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (container != null) container.setBackgroundColor(Color.TRANSPARENT);
            KynthosUi.openFully(d);
        });
        if (d.getWindow() != null) d.getWindow().setDimAmount(0.62f);
        return d;
    }

    /** The prototype's confirm: a sheet with a 5cqw title, text, and a split row of two buttons (the second primary). */
    static com.google.android.material.bottomsheet.BottomSheetDialog confirm(Activity a, String title, String message,
                                                                            String no, String yes, Runnable onYes) {
        LinearLayout body = new LinearLayout(a);
        com.google.android.material.bottomsheet.BottomSheetDialog d = sheet(a, body);
        body.addView(text(a, title, 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        if (message != null) {
            TextView m = text(a, message, 3.6f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            m.setLineSpacing(0, 1.2f);
            LinearLayout.LayoutParams mp = KynthosUi.matchWidth();
            mp.topMargin = cqw(a, 1.5f);
            body.addView(m, mp);
        }
        TextView b1 = button(a, no, false);
        TextView b2 = button(a, yes, true);
        b1.setOnClickListener(v -> d.dismiss());
        b2.setOnClickListener(v -> {
            d.dismiss();
            if (onYes != null) onYes.run();
        });
        LinearLayout split = KynthosUi.row(a);
        split.addView(b1, KynthosUi.grow());
        LinearLayout.LayoutParams p2 = KynthosUi.grow();
        p2.setMarginStart(cqw(a, 2));
        split.addView(b2, p2);
        LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
        sp.topMargin = cqw(a, 4);
        body.addView(split, sp);
        return d;
    }

    /**
     * The notice bar (round 67): a fixed-size bar at the bottom centre, 3 seconds. The TV keeps its system toast.
     * Same signature as the old toast, so every caller works unchanged.
     */
    static void toast(Context c, String message) {
        toast(c, message, NoticeLogic.Kind.OK, null, null);
    }

    /** The notice bar with a status dot and one optional action ({@code actionLabel} runs {@code action}); 6 s then. */
    static void toast(Context c, String message, NoticeLogic.Kind kind, String actionLabel, Runnable action) {
        if (ToastSize.useSystemToast(app.kynthos.stream.BuildConfig.IS_TV)) {
            Toast.makeText(c.getApplicationContext(), message, Toast.LENGTH_LONG).show();
            return;
        }
        KynthosNotice.show(c, message, kind, actionLabel, action);
    }

    // ---------------------------------------------------------------- drawn icons

    enum Icon { PLAY, GET, TV, HOME, SEARCH, GEAR, POWER, BACK, SPEAKER, SPEAKER_MUTED, MONITOR, MOON, MOUSE, SOFA, LAPTOP, STOP, TV_PLAY, CHEVRON_DOWN, BULB, STACK, SAVE }

    /** Icons drawn with paths, so they never depend on a font having the glyph. */
    static final class IconView extends View {
        private final Icon kind;
        private final int size;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        IconView(Context c, Icon kind, int size, int color) {
            super(c);
            this.kind = kind;
            this.size = size;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setStrokeWidth(size * 0.065f);
            fill.setStyle(Paint.Style.FILL);
            setColor(color);
            setLayoutParams(new ViewGroup.LayoutParams(size, size));
        }

        void setColor(int color) {
            stroke.setColor(color);
            fill.setColor(color);
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(size, size);
        }

        @Override
        protected void onDraw(Canvas c) {
            float s = size;
            path.reset();
            switch (kind) {
                case PLAY:
                    path.moveTo(s * .22f, s * .12f);
                    path.lineTo(s * .88f, s * .5f);
                    path.lineTo(s * .22f, s * .88f);
                    path.close();
                    c.drawPath(path, fill);
                    break;
                case GET:
                    // a hollow down arrow: stem, head, and the tray line under it
                    path.moveTo(s * .5f, s * .1f);
                    path.lineTo(s * .5f, s * .66f);
                    path.moveTo(s * .27f, s * .46f);
                    path.lineTo(s * .5f, s * .69f);
                    path.lineTo(s * .73f, s * .46f);
                    path.moveTo(s * .2f, s * .9f);
                    path.lineTo(s * .8f, s * .9f);
                    c.drawPath(path, stroke);
                    break;
                case TV:
                    c.drawRoundRect(s * .06f, s * .22f, s * .94f, s * .78f, s * .05f, s * .05f, stroke);
                    break;
                case HOME:
                    path.moveTo(s * .1f, s * .48f);
                    path.lineTo(s * .5f, s * .12f);
                    path.lineTo(s * .9f, s * .48f);
                    path.moveTo(s * .2f, s * .4f);
                    path.lineTo(s * .2f, s * .88f);
                    path.lineTo(s * .8f, s * .88f);
                    path.lineTo(s * .8f, s * .4f);
                    c.drawPath(path, stroke);
                    break;
                case SEARCH:
                    c.drawCircle(s * .45f, s * .45f, s * .27f, stroke);
                    c.drawLine(s * .65f, s * .65f, s * .86f, s * .86f, stroke);
                    break;
                case GEAR:
                    drawGear(c, s);
                    break;
                case BULB:
                    c.drawArc(s * .22f, s * .1f, s * .78f, s * .66f, 140, 260, false, stroke);
                    c.drawLine(s * .36f, s * .56f, s * .4f, s * .74f, stroke);
                    c.drawLine(s * .64f, s * .56f, s * .6f, s * .74f, stroke);
                    c.drawLine(s * .4f, s * .74f, s * .6f, s * .74f, stroke);
                    c.drawLine(s * .42f, s * .88f, s * .58f, s * .88f, stroke);
                    break;
                case POWER:
                    c.drawArc(s * .2f, s * .22f, s * .8f, s * .82f, -60, 300, false, stroke);
                    c.drawLine(s * .5f, s * .08f, s * .5f, s * .5f, stroke);
                    break;
                case BACK:
                    path.moveTo(s * .62f, s * .18f);
                    path.lineTo(s * .3f, s * .5f);
                    path.lineTo(s * .62f, s * .82f);
                    c.drawPath(path, stroke);
                    break;
                case SPEAKER:
                case SPEAKER_MUTED:
                    drawSpeaker(c, s, kind == Icon.SPEAKER_MUTED);
                    break;
                case MONITOR:
                    // a screen on a short stand
                    c.drawRoundRect(s * .1f, s * .16f, s * .9f, s * .66f, s * .06f, s * .06f, stroke);
                    c.drawLine(s * .5f, s * .66f, s * .5f, s * .82f, stroke);
                    c.drawLine(s * .32f, s * .84f, s * .68f, s * .84f, stroke);
                    break;
                case MOON:
                    // a crescent: the outer circle with a bite taken out of its top right
                    path.addCircle(s * .5f, s * .52f, s * .34f, Path.Direction.CW);
                    Path bite = new Path();
                    bite.addCircle(s * .68f, s * .36f, s * .28f, Path.Direction.CW);
                    path.op(bite, Path.Op.DIFFERENCE);
                    c.drawPath(path, stroke);
                    break;
                case MOUSE:
                    // a rounded body with the button split and the wheel
                    c.drawRoundRect(s * .26f, s * .1f, s * .74f, s * .9f, s * .24f, s * .24f, stroke);
                    c.drawLine(s * .5f, s * .1f, s * .5f, s * .38f, stroke);
                    c.drawLine(s * .26f, s * .38f, s * .74f, s * .38f, stroke);
                    break;
                case SOFA:
                    // a back, a seat and two arms
                    c.drawRoundRect(s * .22f, s * .2f, s * .78f, s * .5f, s * .1f, s * .1f, stroke);
                    c.drawRoundRect(s * .08f, s * .42f, s * .92f, s * .72f, s * .1f, s * .1f, stroke);
                    c.drawLine(s * .22f, s * .72f, s * .22f, s * .84f, stroke);
                    c.drawLine(s * .78f, s * .72f, s * .78f, s * .84f, stroke);
                    break;
                case STACK:
                    // two screens, one behind the other: "every PC"
                    c.drawRoundRect(s * .28f, s * .14f, s * .92f, s * .56f, s * .08f, s * .08f, stroke);
                    c.drawRoundRect(s * .08f, s * .36f, s * .72f, s * .78f, s * .08f, s * .08f, stroke);
                    break;
                case LAPTOP:
                    // a screen over a flat base
                    c.drawRoundRect(s * .18f, s * .2f, s * .82f, s * .62f, s * .05f, s * .05f, stroke);
                    c.drawLine(s * .08f, s * .78f, s * .92f, s * .78f, stroke);
                    break;
                case SAVE:
                    // a disk: the cut corner, the label below and the shutter above
                    path.moveTo(s * .12f, s * .12f);
                    path.lineTo(s * .68f, s * .12f);
                    path.lineTo(s * .88f, s * .32f);
                    path.lineTo(s * .88f, s * .88f);
                    path.lineTo(s * .12f, s * .88f);
                    path.close();
                    path.moveTo(s * .3f, s * .88f);
                    path.lineTo(s * .3f, s * .55f);
                    path.lineTo(s * .7f, s * .55f);
                    path.lineTo(s * .7f, s * .88f);
                    path.moveTo(s * .3f, s * .12f);
                    path.lineTo(s * .3f, s * .33f);
                    path.lineTo(s * .62f, s * .33f);
                    c.drawPath(path, stroke);
                    break;
                case STOP:
                    c.drawRoundRect(s * .26f, s * .26f, s * .74f, s * .74f, s * .08f, s * .08f, fill);
                    break;
                case TV_PLAY:
                    // a screen with a small stand and a play mark inside it
                    c.drawRoundRect(s * .06f, s * .16f, s * .94f, s * .7f, s * .06f, s * .06f, stroke);
                    c.drawLine(s * .34f, s * .84f, s * .66f, s * .84f, stroke);
                    path.moveTo(s * .44f, s * .3f);
                    path.lineTo(s * .62f, s * .43f);
                    path.lineTo(s * .44f, s * .56f);
                    path.close();
                    c.drawPath(path, fill);
                    break;
                case CHEVRON_DOWN:
                    path.moveTo(s * .22f, s * .36f);
                    path.lineTo(s * .5f, s * .64f);
                    path.lineTo(s * .78f, s * .36f);
                    c.drawPath(path, stroke);
                    break;
                default:
                    break;
            }
        }

        /** A small box and cone, then two sound waves; muted swaps the waves for a cross. */
        private void drawSpeaker(Canvas c, float s, boolean muted) {
            path.reset();
            path.moveTo(s * .14f, s * .38f);
            path.lineTo(s * .32f, s * .38f);
            path.lineTo(s * .52f, s * .2f);
            path.lineTo(s * .52f, s * .8f);
            path.lineTo(s * .32f, s * .62f);
            path.lineTo(s * .14f, s * .62f);
            path.close();
            c.drawPath(path, fill);
            if (muted) {
                c.drawLine(s * .66f, s * .4f, s * .88f, s * .62f, stroke);
                c.drawLine(s * .88f, s * .4f, s * .66f, s * .62f, stroke);
                return;
            }
            c.drawArc(s * .5f, s * .34f, s * .78f, s * .66f, -50, 100, false, stroke);
            c.drawArc(s * .5f, s * .2f, s * .92f, s * .8f, -50, 100, false, stroke);
        }

        private void drawGear(Canvas c, float s) {
            // eight teeth around a ring and a hole in the middle
            for (int i = 0; i < 8; i++) {
                double a = Math.PI / 4 * i;
                float x1 = (float) (s * .5f + Math.cos(a) * s * .3f);
                float y1 = (float) (s * .5f + Math.sin(a) * s * .3f);
                float x2 = (float) (s * .5f + Math.cos(a) * s * .42f);
                float y2 = (float) (s * .5f + Math.sin(a) * s * .42f);
                c.drawLine(x1, y1, x2, y2, stroke);
            }
            c.drawCircle(s * .5f, s * .5f, s * .3f, stroke);
            c.drawCircle(s * .5f, s * .5f, s * .12f, stroke);
        }
    }
}
