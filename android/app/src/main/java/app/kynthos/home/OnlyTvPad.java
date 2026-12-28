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
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * The remote pad of the round 57 / round 62 prototype: a 70cqw rounded square with a soft accent glow at the top,
 * a dotted grid fading out from the middle, four chevrons, a square OK key and the hint "swipe, tap for OK".
 * Pure drawing and layout; {@link OnlyTvRemoteScreen} binds the touch handling.
 */
final class OnlyTvPad {
    private static final int PAD_BASE = Color.parseColor("#100C15");
    private static final int PAD_GLOW = Color.parseColor("#1E1727");
    private static final int OK_CENTER = Color.parseColor("#33283F");
    private static final int OK_EDGE = Color.parseColor("#1B1522");

    private OnlyTvPad() {}

    enum Dir { UP, DOWN, LEFT, RIGHT }

    /** .pad background: radial-gradient(120% 90% at 50% 0%, accent 16% over #1e1727, #100c15 70%) and a hairline. */
    private static final class Background extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float radius;

        Background(float radius, float stroke) {
            this.radius = radius;
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(stroke);
            line.setColor(Color.argb(15, 255, 255, 255));
        }

        @Override
        public void draw(Canvas c) {
            RectF r = new RectF(getBounds());
            if (PhoneTheme.look()) {
                base.setColor(KynthosUi.SURFACE);
                c.drawRoundRect(r, radius, radius, base);
                return;
            }
            int accent = KynthosUi.ACCENT;
            int glow = Color.rgb(
                    Math.round(Color.red(PAD_GLOW) * 0.84f + Color.red(accent) * 0.16f),
                    Math.round(Color.green(PAD_GLOW) * 0.84f + Color.green(accent) * 0.16f),
                    Math.round(Color.blue(PAD_GLOW) * 0.84f + Color.blue(accent) * 0.16f));
            base.setColor(PAD_BASE);
            c.drawRoundRect(r, radius, radius, base);
            // the CSS ellipse is 120% x 90% of the box, centred on the top edge: a circle squashed to fit
            fill.setShader(new RadialGradient(r.centerX(), r.top, r.width() * 1.2f, new int[]{glow, PAD_BASE},
                    new float[]{0f, 0.7f}, Shader.TileMode.CLAMP));
            Path clip = new Path();
            clip.addRoundRect(r, radius, radius, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            c.scale(1f, 0.9f / 1.2f, r.centerX(), r.top);
            c.drawRect(r.left, r.top, r.right, r.top + r.height() * 1.2f / 0.9f, fill);
            c.restore();
            float half = line.getStrokeWidth() / 2f;
            c.drawRoundRect(new RectF(r.left + half, r.top + half, r.right - half, r.bottom - half), radius, radius, line);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** .pad .grid: dots every 4.4cqw, strongest in the middle, gone by 75% of the way to a corner. */
    private static final class Dots extends View {
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float step;
        private final float r;

        Dots(Context c) {
            super(c);
            step = KynthosBlocks.cqw(c, 4.4f);
            r = Math.max(1f, c.getResources().getDisplayMetrics().density * 0.7f);
            dot.setColor(Color.WHITE);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float cx = w / 2f;
            float cy = h / 2f;
            float far = (float) Math.hypot(cx, cy);
            for (float y = step / 2f; y < h; y += step) {
                for (float x = step / 2f; x < w; x += step) {
                    float d = (float) Math.hypot(x - cx, y - cy) / far;
                    float a = d <= 0.3f ? 1f : d >= 0.75f ? 0f : (0.75f - d) / 0.45f;
                    if (a <= 0f) continue;
                    dot.setAlpha(Math.round(a * 0.09f * 255));
                    c.drawCircle(x, y, r, dot);
                }
            }
        }
    }

    /** A chevron drawn with a stroke, so it never depends on the font. */
    private static final class Chevron extends View {
        private final Dir dir;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Chevron(Context c, Dir dir) {
            super(c);
            this.dir = dir;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(Math.max(2f, KynthosBlocks.cqw(c, 0.55f)));
            p.setColor(KynthosUi.MUTED);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float a = Math.min(w, h) * 0.13f;
            float cx = w / 2f;
            float cy = h / 2f;
            path.reset();
            switch (dir) {
                case UP:
                    path.moveTo(cx - a * 1.4f, cy + a * 0.7f);
                    path.lineTo(cx, cy - a * 0.7f);
                    path.lineTo(cx + a * 1.4f, cy + a * 0.7f);
                    break;
                case DOWN:
                    path.moveTo(cx - a * 1.4f, cy - a * 0.7f);
                    path.lineTo(cx, cy + a * 0.7f);
                    path.lineTo(cx + a * 1.4f, cy - a * 0.7f);
                    break;
                case LEFT:
                    path.moveTo(cx + a * 0.7f, cy - a * 1.4f);
                    path.lineTo(cx - a * 0.7f, cy);
                    path.lineTo(cx + a * 0.7f, cy + a * 1.4f);
                    break;
                default:
                    path.moveTo(cx - a * 0.7f, cy - a * 1.4f);
                    path.lineTo(cx + a * 0.7f, cy);
                    path.lineTo(cx - a * 0.7f, cy + a * 1.4f);
                    break;
            }
            c.drawPath(path, p);
        }
    }

    /** The empty pad frame with the grid, the chevrons, the OK key and the hint. Returns the frame; the keys are out params. */
    static FrameLayout build(Activity a, View[] arrows, TextView[] okOut) {
        int size = KynthosBlocks.cqw(a, 70);
        FrameLayout pad = new FrameLayout(a);
        pad.setBackground(new Background(KynthosBlocks.cqw(a, 9), Math.max(1, a.getResources().getDisplayMetrics().density)));
        pad.setClipToOutline(true);
        pad.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), KynthosBlocks.cqw(a, 9));
            }
        });
        pad.addView(new Dots(a), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int box = KynthosBlocks.cqw(a, 15);
        int edge = KynthosBlocks.cqw(a, 3);
        Dir[] dirs = {Dir.UP, Dir.DOWN, Dir.LEFT, Dir.RIGHT};
        int[] gravity = {Gravity.TOP | Gravity.CENTER_HORIZONTAL, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL,
                Gravity.START | Gravity.CENTER_VERTICAL, Gravity.END | Gravity.CENTER_VERTICAL};
        for (int i = 0; i < dirs.length; i++) {
            View v = new Chevron(a, dirs[i]);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(box, box, gravity[i]);
            lp.setMargins(edge, edge, edge, edge);
            pad.addView(v, lp);
            arrows[i] = v;
        }

        TextView ok = KynthosBlocks.text(a, "OK", 4.2f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        ok.setGravity(Gravity.CENTER);
        boolean look = PhoneTheme.look();
        GradientDrawable okBg = new GradientDrawable();
        if (look) okBg.setColor(KynthosUi.CONTROL);
        else {
        okBg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        okBg.setGradientCenter(0.5f, 0.35f);
        okBg.setGradientRadius(KynthosBlocks.cqw(a, 27) * 0.75f);
        okBg.setColors(new int[]{OK_CENTER, OK_EDGE});
        }
        okBg.setCornerRadius(KynthosBlocks.cqw(a, 5));
        if (!look) okBg.setStroke(Math.max(1, Math.round(a.getResources().getDisplayMetrics().density)), Color.argb(31, 255, 255, 255));
        ok.setBackground(okBg);
        ok.setFocusable(false);
        pad.addView(ok, new FrameLayout.LayoutParams(KynthosBlocks.cqw(a, 27), KynthosBlocks.cqw(a, 27), Gravity.CENTER));
        okOut[0] = ok;

        TextView hint = KynthosBlocks.text(a, "swipe · tap for OK", 2.4f, Color.argb(77, 255, 255, 255), KynthosUi.Weight.MONO);
        hint.setGravity(Gravity.CENTER);
        hint.setLetterSpacing(0.04f);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        hp.bottomMargin = KynthosBlocks.cqw(a, 2.4f);
        pad.addView(hint, hp);
        pad.setLayoutParams(new android.widget.LinearLayout.LayoutParams(size, size));
        return pad;
    }
}
