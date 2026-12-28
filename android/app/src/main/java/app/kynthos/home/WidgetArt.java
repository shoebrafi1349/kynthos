package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.TextPaint;
import android.text.TextUtils;

import app.kynthos.stream.R;

import java.util.List;

/**
 * Draws the round 102 widgets' pictures. Every coordinate is in dp, as in
 * round-102-widgets.html; `scale` is the bitmap's pixels per dp.
 */
final class WidgetArt {
    /** A game's art and logo; the name stands in for a missing logo. */
    static final class Game {
        Bitmap art;
        Bitmap logo;
        String name = "";
    }

    /** The words along the bottom of a Game widget. */
    static final class Words {
        String name = "";
        String title;
        Bitmap logo;
        final List<String> info = new java.util.ArrayList<>();
        boolean roomForButton;
    }

    private static final int BASE = 0xFF0B0D12;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int SOFT = 0xFFE6EAF0;

    private WidgetArt() {}

    // ---------------------------------------------------------------- Dashboard

    static Bitmap dashboard(float w, float h, float scale, boolean round, boolean tall, Bitmap art, int signal) {
        Bitmap out = blank(w, h, scale);
        Canvas k = canvas(out, scale);
        k.drawColor(BASE);
        if (art != null) cover(k, art, new RectF(0, 0, w, h), 0.5f, null);
        if (tall) {
            shade(k, w, 0, h, new int[]{0x8506070A, 0x5706070A, 0xE606070A, 0xFF07080B}, new float[]{0, .3f, .74f, 1});
        } else {
            fill(k, 0, 0, w, h, 0xBD06070A);
        }
        if (signal != 0) fill(k, 0, h - 60, w, h, signal);
        return rounded(out, (round ? 26 : 6) * scale);
    }

    /** A recent game's cover; asleep greys it, a running one gets a ring and where it runs. */
    static Bitmap coverTile(Context c, Bitmap art, String name, float w, float h, float scale, boolean asleep,
                            boolean live, int badge, int accent, int ink) {
        Bitmap flat = blank(w, h, scale);
        Canvas k = canvas(flat, scale);
        k.drawColor(0xFF1A1D25);
        if (art != null) {
            Paint p = null;
            if (asleep) {
                ColorMatrix m = new ColorMatrix();
                m.setSaturation(0.35f);
                ColorMatrix dim = new ColorMatrix();
                dim.setScale(0.75f, 0.75f, 0.75f, 1);
                m.postConcat(dim);
                p = picturePaint();
                p.setColorFilter(new ColorMatrixColorFilter(m));
            }
            cover(k, art, new RectF(0, 0, w, h), 0.5f, p);
        } else {
            TextPaint t = text(11, WHITE, 600);
            t.setTextAlign(Paint.Align.CENTER);
            k.drawText(cut(name, t, w - 8), w / 2, h / 2, t);
        }
        Bitmap out = rounded(flat, 12 * scale);
        if (live) {
            Canvas o = canvas(out, scale);
            ring(o, new RectF(3, 3, w - 3, h - 3), 9, 2, BASE);
            ring(o, new RectF(1, 1, w - 1, h - 1), 11, 2, accent);
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            dot.setColor(accent);
            o.drawCircle(w - 18, h - 18, 13, dot);
            icon(c, o, badge, w - 18, h - 18, 15, ink);
        }
        return out;
    }

    private static void ring(Canvas k, RectF r, float radius, float width, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
        p.setColor(color);
        k.drawRoundRect(r, radius, radius, p);
    }

    /** A 44dp round button; fill 0 is the dark glass one. */
    static Bitmap button(Context c, int iconRes, float scale, int fill, int ink) {
        Bitmap out = blank(44, 44, scale);
        Canvas k = canvas(out, scale);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(fill != 0 ? fill : 0xB80C0E13);
        k.drawCircle(22, 22, 22, p);
        if (fill == 0) ring(k, new RectF(.5f, .5f, 43.5f, 43.5f), 22, 1, 0x2EFFFFFF);
        icon(c, k, iconRes, 22, 22, 20, ink);
        return out;
    }

    static Bitmap playButton(Context c, float scale, int accent, int ink) {
        Bitmap out = blank(46, 46, scale);
        Canvas k = canvas(out, scale);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(accent);
        k.drawCircle(23, 23, 23, p);
        icon(c, k, R.drawable.kynthos_w_play, 23, 23, 22, ink);
        return out;
    }

    /** The light look's colour bar; no colours draws it dim. */
    static Bitmap beam(float w, float scale, List<Integer> colors) {
        float width = Math.max(10, w);
        Bitmap out = blank(width, 6, scale);
        Canvas k = canvas(out, scale);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(colors.isEmpty() ? 0x2EFFFFFF : colors.get(0));
        if (colors.size() > 1) {
            int[] all = new int[colors.size()];
            for (int i = 0; i < all.length; i++) all[i] = colors.get(i);
            p.setShader(new LinearGradient(0, 0, width, 0, all, null, Shader.TileMode.CLAMP));
        }
        k.drawRoundRect(new RectF(0, 0, width, 6), 3, 3, p);
        return out;
    }

    // ---------------------------------------------------------------- Play time

    static Bitmap titleCard(float w, float h, float scale, boolean round, WidgetLogic.Dims dims, Game game,
                            WidgetLogic.Week week, int selected, String line, int accent) {
        boolean small = dims == WidgetLogic.Dims.S2X2;
        boolean medium = dims == WidgetLogic.Dims.S4X2;
        Bitmap out = blank(w, h, scale);
        Canvas k = canvas(out, scale);
        k.drawColor(BASE);
        if (game.art != null) cover(k, game.art, new RectF(0, 0, w, h), 0.5f, null);
        shade(k, w, 0, h, new int[]{0x1F050609, 0x2E050609, 0xDB050609, 0xF5050609}, new float[]{0, .34f, .78f, 1});
        float logoH = small ? 34 : medium ? 40 : 52;
        float logoW = small ? 96 : medium ? 120 : 150;
        float left = small ? 14 : 18;
        logo(k, game, new RectF(left, small ? 12 : medium ? 14 : 18, left + logoW, (small ? 12 : medium ? 14 : 18) + logoH), true);
        float size = small ? 38 : medium ? 52 : 70;
        big(k, WidgetLogic.bigParts(week.total, !small), small ? 13 : 16, h - (small ? 40 : medium ? 62 : 74) - size * .14f, size, false);
        if (line != null) {
            TextPaint t = text(13, SOFT, 400);
            k.drawText(cut(line, t, w - 36), 18, h - (medium ? 42 : 52) - 4, t);
        }
        float side = small ? 14 : 18;
        float gap = small ? 3 : 6;
        float col = (w - 2 * side - 6 * gap) / 7;
        for (int i = 0; i < 7; i++) {
            float x = side + i * (col + gap);
            boolean sel = i == selected;
            float bottom = h - (sel ? 11 : 12);
            float top = bottom - (sel ? 5 : 3);
            bar(k, x, top, x + col, bottom, 0x33FFFFFF);
            bar(k, x, top, x + col * week.fraction(i), bottom, i == 6 ? accent : WHITE);
        }
        return rounded(out, (round ? 26 : 6) * scale);
    }

    private static void bar(Canvas k, float l, float t, float r, float b, int color) {
        if (r <= l) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        k.drawRoundRect(new RectF(l, t, r, b), 2, 2, p);
    }

    /** One game of the Reel, with the cinema bars, its place marks and the week's total. */
    static Bitmap reel(float w, float h, float scale, boolean round, WidgetLogic.Dims dims, Game game,
                       long minutes, long total, int index, int count, int accent) {
        boolean small = dims == WidgetLogic.Dims.S2X2;
        boolean medium = dims == WidgetLogic.Dims.S4X2;
        Bitmap out = blank(w, h, scale);
        Canvas k = canvas(out, scale);
        k.drawColor(BASE);
        if (game.art != null) cover(k, game.art, new RectF(0, 0, w, h), 0.5f, null);
        shade(k, w, 0, h, new int[]{0x0F050609, 0x0F050609, 0xEB050609}, new float[]{0, .3f, 1});
        fill(k, 0, 0, w, 22, 0xFF050608);
        fill(k, 0, h - 22, w, h, 0xFF050608);

        float logoH = small ? 40 : medium ? 50 : 66;
        float logoW = small ? 110 : 170;
        float left = small ? 13 : 18;
        float logoBottom = h - (small ? 66 : medium ? 34 : 38);
        logo(k, game, new RectF(left, logoBottom - logoH, left + logoW, logoBottom), false);

        float size = small ? 32 : medium ? 38 : 46;
        if (count == 0) {
            TextPaint t = text(12, SOFT, 400);
            k.drawText(cut("No play in the last seven days", t, w - 2 * left), left, h - 30, t);
        } else {
            String[] hours = WidgetLogic.bigParts(minutes, false);
            if (small) {
                big(k, hours, 13, h - 28 - size * .14f, size, false);
            } else {
                big(k, hours, w - 18, h - 36 - 20 - size * .14f, size, true);
                TextPaint t = text(12, SOFT, 400);
                t.setTextAlign(Paint.Align.RIGHT);
                k.drawText("in seven days", w - 18, h - 36 - 3, t);
            }
        }
        float x = small ? 14 : 18;
        for (int i = 0; i < count; i++) {
            bar(k, x, h - 12, x + 22, h - 9, i == index ? accent : 0x47FFFFFF);
            x += 28;
        }
        if (!small && total > 0) {
            TextPaint t = text(12, 0xFFD5DAE2, 400);
            t.setTextAlign(Paint.Align.RIGHT);
            k.drawText(WidgetLogic.duration(total) + " in all", w - 18, h - 6, t);
        }
        return rounded(out, (round ? 26 : 6) * scale);
    }

    /** Seven towers as tall as their days, each a slice of that day's game art. */
    static Bitmap skyline(float w, float h, float scale, boolean round, WidgetLogic.Dims dims, List<Bitmap> art,
                          WidgetLogic.Week week, int selected, String line, int accent) {
        boolean small = dims == WidgetLogic.Dims.S2X2;
        boolean medium = dims == WidgetLogic.Dims.S4X2;
        Bitmap out = blank(w, h, scale);
        Canvas k = canvas(out, scale);
        k.drawColor(0xFF07080B);
        float top = dims == WidgetLogic.Dims.S4X3 ? .7f : .6f;
        float col = (w - 6 * 3) / 7;
        for (int i = 0; i < 7; i++) {
            float x = i * (col + 3);
            float height = h * (.16f + week.fraction(i) * (top - .16f));
            RectF tower = new RectF(x, h - height, x + col, h);
            Path path = new Path();
            path.addRoundRect(tower, new float[]{5, 5, 5, 5, 0, 0, 0, 0}, Path.Direction.CW);
            k.save();
            k.clipPath(path);
            fill(k, tower.left, tower.top, tower.right, tower.bottom, 0xFF1A2230);
            Bitmap b = art.get(i);
            if (b != null) cover(k, b, new RectF(x, h - h * top, x + col, h), (i + .5f) / 7f, null);
            shade(k, x, x + col, tower.top, h, new int[]{0x00050609, 0x00050609, 0xD1050609}, new float[]{0, .4f, 1});
            if (i == selected || i == 6) fill(k, x, tower.top, x + col, tower.top + 3, i == selected ? WHITE : accent);
            k.restore();
            TextPaint t = text(12, i == 6 ? accent : WHITE, 600);
            t.setTextAlign(Paint.Align.CENTER);
            String name = week.days[i].name;
            k.drawText(small && !name.isEmpty() ? name.substring(0, 1) : name, x + col / 2, h - 12, t);
        }
        float size = small ? 28 : medium ? 34 : 44;
        float left = small ? 13 : 18;
        float baseline = (small ? 11 : medium ? 12 : 16) + size * .86f;
        long shown = selected < 0 ? week.total : week.days[selected].minutes;
        big(k, WidgetLogic.bigParts(shown, selected < 0 && !small), left, baseline, size, false);
        if (line != null) {
            TextPaint t = text(12, 0xFFC3C9D3, 400);
            k.drawText(cut(line, t, w - 2 * left), left, baseline + size * .14f + 17, t);
        }
        return rounded(out, (round ? 26 : 6) * scale);
    }

    // ---------------------------------------------------------------- Game

    static Bitmap game(Context c, float w, float h, float scale, boolean round, Bitmap art, Words words,
                       String badge, int badgeIcon, int accent, int ink) {
        Bitmap out = blank(w, h, scale);
        Canvas k = canvas(out, scale);
        k.drawColor(BASE);
        if (art != null) cover(k, art, new RectF(0, 0, w, h), 0.5f, null);
        shade(k, w, 0, h, new int[]{0x00050609, 0x00050609, 0xE6050609}, new float[]{0, .45f, 1});
        if (art == null && words.title == null) words.title = words.name;

        float right = words.roomForButton ? w - 66 : w - 14;
        float y = h - 14;
        TextPaint info = text(12, 0xFFE0E5EC, 400);
        for (int i = words.info.size() - 1; i >= 0; i--) {
            k.drawText(cut(words.info.get(i), info, right - 14), 14, y - 4, info);
            y -= 17;
        }
        if (!words.info.isEmpty()) y -= 4;
        if (words.logo != null) {
            boolean wide = w >= 260;
            float height = wide ? 62 : 42;
            contain(k, words.logo, new RectF(14, y - height, Math.min(right, 14 + (wide ? 190 : right - 14)), y), false);
        } else if (words.title != null) {
            TextPaint t = text(15, WHITE, 600);
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                twoLines(k, words.title, t, 14, y, right - 14);
            } else {
                k.drawText(cut(words.title, t, right - 14), 14, y - 4, t);
            }
        }
        if (badge != null) {
            TextPaint t = text(12, ink, 600);
            String label = cut(badge, t, w - 24 - 41);
            float width = 10 + 15 + 6 + t.measureText(label) + 10;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(accent);
            k.drawRoundRect(new RectF(12, 12, 12 + width, 40), 14, 14, p);
            icon(c, k, badgeIcon, 12 + 10 + 7.5f, 26, 15, ink);
            k.drawText(label, 12 + 31, 30, t);
        }
        return rounded(out, (round ? 26 : 6) * scale);
    }

    // ---------------------------------------------------------------- Poster

    /**
     * Rounds the 2:3 cover at its exact bitmap size; when there is no picture, draws a plain
     * rounded 2:3 rectangle in the widget ground colour with the game's title.
     */
    static Bitmap poster(float w, float h, float scale, boolean round, Bitmap art, String name) {
        if (art != null && art.getWidth() > 0 && art.getHeight() > 0) {
            int pw = art.getWidth();
            int ph = art.getHeight();
            float radius = WidgetLogic.posterRadiusPx(w, h, pw, ph, round);
            Bitmap out = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            p.setShader(new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            new Canvas(out).drawRoundRect(new RectF(0, 0, pw, ph), radius, radius, p);
            return out;
        }
        float[] box = WidgetLogic.posterSize(w, h);
        if (box[0] <= 0 || box[1] <= 0) {
            box = WidgetLogic.posterSize(WidgetLogic.Dims.S2X3.w, WidgetLogic.Dims.S2X3.h);
        }
        float safeScale = scale > 0 ? scale : 1f;
        Bitmap out = blank(box[0], box[1], safeScale);
        Canvas k = canvas(out, safeScale);
        k.drawColor(BASE);
        if (name != null && !name.isEmpty()) {
            TextPaint t = text(box[0] < 110 ? 13 : 15, WHITE, 600);
            if (Build.VERSION.SDK_INT >= 23) {
                centeredLines(k, name, t, box[0], box[1]);
            } else {
                t.setTextAlign(Paint.Align.CENTER);
                k.drawText(cut(name, t, box[0] - 20), box[0] / 2f,
                        box[1] / 2f - (t.ascent() + t.descent()) / 2f, t);
            }
        }
        return rounded(out, (round ? 26 : 6) * safeScale);
    }

    @android.annotation.TargetApi(23)
    private static void centeredLines(Canvas k, String words, TextPaint paint, float width, float height) {
        float pad = Math.min(14f, width * 0.1f);
        android.text.StaticLayout layout = android.text.StaticLayout.Builder
                .obtain(words, 0, words.length(), paint, Math.max(1, (int) (width - 2 * pad)))
                .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build();
        k.save();
        k.translate(pad, Math.max(pad, (height - layout.getHeight()) / 2f));
        layout.draw(k);
        k.restore();
    }

    // ---------------------------------------------------------------- Pieces

    @android.annotation.TargetApi(23)
    private static void twoLines(Canvas k, String words, TextPaint paint, float left, float bottom, float width) {
        android.text.StaticLayout layout = android.text.StaticLayout.Builder
                .obtain(words, 0, words.length(), paint, Math.max(1, (int) width))
                .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build();
        k.save();
        k.translate(left, bottom - layout.getHeight());
        layout.draw(k);
        k.restore();
    }

    private static Bitmap blank(float w, float h, float scale) {
        return Bitmap.createBitmap(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)),
                Bitmap.Config.ARGB_8888);
    }

    private static Canvas canvas(Bitmap b, float scale) {
        Canvas k = new Canvas(b);
        k.scale(scale, scale);
        return k;
    }

    private static Bitmap rounded(Bitmap flat, float radiusPx) {
        Bitmap out = Bitmap.createBitmap(flat.getWidth(), flat.getHeight(), Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new BitmapShader(flat, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        new Canvas(out).drawRoundRect(new RectF(0, 0, flat.getWidth(), flat.getHeight()), radiusPx, radiusPx, p);
        flat.recycle();
        return out;
    }

    private static Paint picturePaint() {
        return new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    }

    /** Fills `dst` with the picture, cropping what does not fit; `across` places the crop from left (0) to right (1). */
    private static void cover(Canvas k, Bitmap b, RectF dst, float across, Paint paint) {
        float s = Math.max(dst.width() / b.getWidth(), dst.height() / b.getHeight());
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate(dst.left - (b.getWidth() * s - dst.width()) * across,
                dst.top - (b.getHeight() * s - dst.height()) / 2f);
        k.save();
        k.clipRect(dst);
        k.drawBitmap(b, m, paint != null ? paint : picturePaint());
        k.restore();
    }

    /** All of the picture inside `box`, against its left and its bottom (or top). */
    private static void contain(Canvas k, Bitmap b, RectF box, boolean top) {
        float s = Math.min(box.width() / b.getWidth(), box.height() / b.getHeight());
        float h = b.getHeight() * s;
        float y = top ? box.top : box.bottom - h;
        Paint p = picturePaint();
        p.setShadowLayer(6, 0, 1, 0x99000000);
        k.drawBitmap(b, null, new RectF(box.left, y, box.left + b.getWidth() * s, y + h), p);
    }

    private static void logo(Canvas k, Game game, RectF box, boolean top) {
        if (game.logo != null) {
            contain(k, game.logo, box, top);
            return;
        }
        TextPaint t = text(Math.min(20, box.height() * .45f), WHITE, 600);
        t.setShadowLayer(6, 0, 1, 0x99000000);
        k.drawText(cut(game.name, t, box.width() * 1.4f), box.left, top ? box.top + t.getTextSize() : box.bottom - 4, t);
    }

    /** The thin number with its small units; `x` is its left edge, or its right one with `toRight`. */
    private static void big(Canvas k, String[] parts, float x, float baseline, float size, boolean toRight) {
        TextPaint thin = text(size, WHITE, 200);
        thin.setShadowLayer(18, 0, 2, 0x80000000);
        thin.setFontFeatureSettings("tnum");
        TextPaint unit = text(size * .36f, WHITE, 400);
        float width = 0;
        for (int i = 0; i < parts.length; i++) {
            width += i % 2 == 0 ? thin.measureText(parts[i])
                    : unit.measureText(parts[i]) + unit.getTextSize() * (i == parts.length - 1 ? .15f : .65f);
        }
        float at = toRight ? x - width : x;
        for (int i = 0; i < parts.length; i++) {
            if (i % 2 == 0) {
                k.drawText(parts[i], at, baseline, thin);
                at += thin.measureText(parts[i]);
            } else {
                at += unit.getTextSize() * .15f;
                k.drawText(parts[i], at, baseline, unit);
                at += unit.measureText(parts[i]) + unit.getTextSize() * .5f;
            }
        }
    }

    private static TextPaint text(float size, int color, int weight) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.LINEAR_TEXT_FLAG);
        p.setTextSize(size);
        p.setColor(color);
        p.setTypeface(face(weight));
        return p;
    }

    private static Typeface face(int weight) {
        if (Build.VERSION.SDK_INT >= 28) return Typeface.create(Typeface.SANS_SERIF, weight, false);
        return Typeface.create(weight <= 200 ? "sans-serif-thin" : weight >= 600 ? "sans-serif-medium" : "sans-serif",
                Typeface.NORMAL);
    }

    private static String cut(String s, TextPaint p, float width) {
        return TextUtils.ellipsize(s, p, Math.max(0, width), TextUtils.TruncateAt.END).toString();
    }

    private static void fill(Canvas k, float l, float t, float r, float b, int color) {
        Paint p = new Paint();
        p.setColor(color);
        k.drawRect(l, t, r, b, p);
    }

    private static void shade(Canvas k, float w, float top, float bottom, int[] colors, float[] stops) {
        shade(k, 0, w, top, bottom, colors, stops);
    }

    private static void shade(Canvas k, float left, float right, float top, float bottom, int[] colors, float[] stops) {
        Paint p = new Paint();
        p.setShader(new LinearGradient(0, top, 0, bottom, colors, stops, Shader.TileMode.CLAMP));
        k.drawRect(left, top, right, bottom, p);
    }

    private static void icon(Context c, Canvas k, int res, float cx, float cy, float size, int color) {
        Drawable d = c.getDrawable(res);
        if (d == null) return;
        d = d.mutate();
        d.setTint(color);
        k.save();
        k.translate(cx - size / 2, cy - size / 2);
        k.scale(size / 24f, size / 24f);
        d.setBounds(0, 0, 24, 24);
        d.draw(k);
        k.restore();
    }
}
