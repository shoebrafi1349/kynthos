package app.kynthos.home;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

/**
 * Draws a {@link KynthosLayout} on a Canvas, the same way on the TV (the screensaver) and on the phone (the Wall Studio's
 * canvas and the small previews). Every widget is a box in percent of the screen; text and pictures scale with the
 * box, as the prototype's container units did (a clock is {@code min(80% of the box height, 26% of its width)}).
 * What differs is only the {@link Data} behind it: the TV gives real pictures and the song, the phone gives
 * placeholders until the pictures arrive. Nothing here keeps a Context, so it also runs in plain unit tests of the
 * pure helpers ({@link #textSize}).
 */
final class LayoutPainter {
    /** What the painter needs from the device; any method may return null when it has nothing yet. */
    interface Data {
        /** {time, "am"/"pm" or ""} for the clock. */
        String[] clock();

        String dateLine();

        /** The weather items to show in a row ("34°/22°", "UV 6"), or null. */
        String[] weather();

        /** {title, artist} of the song playing on the TV, or null. */
        String[] song();

        /**
         * A picture by key. Round 67 keys name the content: "album:REF" (an album file name), "sketch:ID",
         * "game:GAMEKEY", "spot:GAMEKEY:hero|logo|cover", "bg:photo:REF", "bg:game:GAMEKEY"; plus "bg:photo",
         * "bg:game", "bg:cover" and "cover". The old index forms ("album:3", "sketch:0", "game:2", "spot:0:hero")
         * are still sent for layouts saved before round 67. Null while a picture is not available.
         */
        Bitmap image(String key);

        /**
         * The image keys a slideshow cycles through, in order: the picked refs, or the whole album ({@code src}
         * "album") or game list ("games") when {@code pick} is empty. The default is the six old index keys.
         */
        default String[] slideKeys(String src, java.util.List<String> pick) {
            String prefix = "games".equals(src) ? "game:" : "album:";
            String[] out = new String[6];
            for (int i = 0; i < out.length; i++) out[i] = prefix + i;
            return out;
        }

        /** The text of the sticky note with this id, or null when it is gone (the painter then tries the first note). */
        default String noteTextById(long id) {
            return null;
        }

        /**
         * {day, month, title, "in N days"} for a reminder widget: {@code rem} is "next" (the next upcoming date) or a
         * reminder id; past dates are skipped when {@code hidePast}. Null when there is nothing to show.
         */
        default String[] reminder(String rem, boolean hidePast) {
            return reminder();
        }

        /** The game's name for a spotlight ({@code ref} is its key, or an old index), or null when unknown. */
        default String spotTitle(String ref) {
            return null;
        }

        /** As {@link #spotLine(int)} for a game key or an old index. */
        default String spotLineRef(String ref) {
            try {
                return spotLine(Integer.parseInt(ref));
            } catch (NumberFormatException e) {
                return null;
            }
        }

        /** One of "prev", "pause", "next" (the kynthos_media_* vectors), or null. */
        Drawable icon(String name);

        /** The wall note's text (index in the notes list), or null for a placeholder. */
        String noteText(int index);

        /** "38h played · last played yesterday" for the spotlight's game number {@code index}, or null when unknown. */
        String spotLine(int index);

        /** {day, month, title, "in N days"} for the reminder widget, or null. */
        String[] reminder();

        /** {line, "up" or "down"} for PC status. */
        String[] pcStatus();

        /** The face for a widget's font (a role or a family), bold or not. */
        Typeface face(String widgetFont, boolean bold);

        int accent();

        int hour();

        /** Slideshow step; the picture shown is {@code tick % count}. */
        int tick();

        /** 0 to 1: how far into the current slideshow step we are (for the fade and the slow zoom). */
        float tickProgress();
    }

    private static final String[] WASH = {"#ff3d7f", "#7a2cff", "#1b0f3a"};
    private static final float FADE_SHARE = 0.25f;

    private final Data data;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pic = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Rect src = new Rect();
    private final RectF dst = new RectF();

    LayoutPainter(Data data) {
        this.data = data;
    }

    // ------------------------------------------------------------ pure helpers

    /** The prototype's {@code min(a% of the box height, b% of its width)} font size, in pixels. */
    static float textSize(float boxW, float boxH, float percentOfHeight, float percentOfWidth) {
        return Math.min(boxH * percentOfHeight / 100f, boxW * percentOfWidth / 100f);
    }

    /** The pixel box of a widget on a surface of {@code w} by {@code h}. */
    static RectF boxOf(KynthosLayout.Widget wd, float w, float h) {
        return new RectF((float) (wd.x * w / 100), (float) (wd.y * h / 100),
                (float) ((wd.x + wd.w) * w / 100), (float) ((wd.y + wd.h) * h / 100));
    }

    static int colorOf(KynthosLayout.Widget wd, int accent) {
        if ("accent".equals(wd.color)) return accent;
        try {
            return Color.parseColor(wd.color);
        } catch (IllegalArgumentException e) {
            return Color.WHITE;
        }
    }

    /** The hour-of-day lamp: late night blue, morning amber, afternoon gold, evening rose. */
    static int[] lampColors(int hour) {
        if (hour >= 23 || hour < 5) return new int[]{0xFF2B3A8F, 0xFF141A44, 0xFF05060F};
        if (hour < 12) return new int[]{0xFFFFB36B, 0xFFA3475B, 0xFF1B0D16};
        if (hour < 17) return new int[]{0xFFFFD28A, 0xFFC46A4A, 0xFF24120F};
        return new int[]{0xFFFF6A7A, 0xFF6B2A7A, 0xFF120A1C};
    }

    static int lampLine(int hour) {
        return lampColors(hour)[0] == 0xFF2B3A8F ? 0xFF5B7CFF : lampColors(hour)[0];
    }

    // ------------------------------------------------------------ painting

    /** Draws the background and every widget, bottom first, onto {@code c} sized {@code w} by {@code h}. */
    void paint(Canvas c, float w, float h, KynthosLayout layout) {
        paintBackground(c, w, h, layout.bg, layout.bgPhoto, layout.bgGame);
        for (KynthosLayout.Widget wd : layout.widgets) paintWidget(c, w, h, wd);
    }

    void paintBackground(Canvas c, float w, float h, String bg) {
        paintBackground(c, w, h, bg, null, null);
    }

    /** {@code bgPhoto} is the album ref the Photo background shows, {@code bgGame} the game key of Game art. */
    void paintBackground(Canvas c, float w, float h, String bg, String bgPhoto, String bgGame) {
        switch (bg) {
            case "lamp": {
                int[] k = lampColors(data.hour());
                fill.setShader(new RadialGradient(w * 0.7f, h * 0.4f, Math.max(w, h) * 0.85f, k,
                        new float[]{0f, 0.5f, 0.9f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, fill);
                fill.setShader(null);
                break;
            }
            case "wash": {
                fill.setShader(new LinearGradient(0, 0, w, h, new int[]{Color.parseColor(WASH[0]),
                        Color.parseColor(WASH[1]), Color.parseColor(WASH[2])}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, fill);
                fill.setShader(null);
                break;
            }
            case "game":
            case "photo":
            case "cover": {
                c.drawColor(Color.BLACK);
                String pick = "photo".equals(bg) ? bgPhoto : "game".equals(bg) ? bgGame : null;
                Bitmap b = data.image(pick == null ? "bg:" + bg : "bg:" + bg + ":" + pick);
                if (b != null) {
                    drawCover(c, b, new RectF(0, 0, w, h), 1f, 255);
                    if (!"cover".equals(bg)) {
                        fill.setColor(0x59000000);
                        c.drawRect(0, 0, w, h, fill);
                    } else {
                        fill.setColor(0x73000000);
                        c.drawRect(0, 0, w, h, fill);
                    }
                }
                break;
            }
            default:
                c.drawColor(Color.BLACK);
        }
    }

    void paintWidget(Canvas c, float w, float h, KynthosLayout.Widget wd) {
        RectF b = boxOf(wd, w, h);
        float bw = b.width(), bh = b.height();
        int save = c.save();
        if (wd.tilt != 0) c.rotate(wd.tilt, b.centerX(), b.centerY());
        c.translate(b.left, b.top);
        rect.set(0, 0, bw, bh);
        int alpha = Math.round(wd.op * 2.55f);
        int layer = alpha < 255 ? c.saveLayerAlpha(-bw * 0.1f, -bh * 0.1f, bw * 1.1f, bh * 1.1f, alpha) : -1;
        c.clipRect(-bw * 0.1f, -bh * 0.1f, bw * 1.1f, bh * 1.1f);
        int color = colorOf(wd, data.accent());
        Typeface face = data.face(wd.font, false);
        Typeface bold = data.face(wd.font, true);
        float shadowR = wd.shadow ? Math.max(1f, bh * 0.012f) : 0;
        switch (wd.type) {
            case "clock": clock(c, wd, bw, bh, color, bold, shadowR); break;
            case "date": line(c, wd, bw, bh, color, face, data.dateLine(), 68, 7.5f, shadowR); break;
            case "weather": weather(c, wd, bw, bh, color, face, shadowR); break;
            case "text": line(c, wd, bw, bh, color, bold, wd.str("text", ""), 70, 9f, shadowR); break;
            case "pc": pc(c, wd, bw, bh, color, face, shadowR); break;
            case "np": np(c, wd, bw, bh, color, face, bold); break;
            case "slides": slides(c, wd, bw, bh); break;
            case "photo": photo(c, wd, bw, bh); break;
            case "sketch": sketch(c, wd, bw, bh); break;
            case "note": note(c, wd, bw, bh, face); break;
            case "reminder": reminder(c, wd, bw, bh, face, bold); break;
            case "spot": spot(c, wd, bw, bh, color, face, bold); break;
            default: break;
        }
        if (layer >= 0) c.restoreToCount(layer);
        c.restoreToCount(save);
    }

    // ------------------------------------------------------------ text widgets

    private void setText(int color, Typeface face, float size, float shadowR) {
        text.reset();
        text.setAntiAlias(true);
        text.setColor(color);
        text.setTypeface(face);
        text.setTextSize(size);
        // Paint.reset() drops these: without them a software canvas (the phone's Studio, the thumbnails) rounds every
        // glyph advance to whole pixels and the text looks loosely spaced next to the prototype's browser text.
        text.setSubpixelText(true);
        text.setLinearText(true);
        text.setLetterSpacing(0f);
        if (shadowR > 0) text.setShadowLayer(shadowR, 0, shadowR * 0.4f, 0xB3000000);
    }

    /** Shrinks the size until {@code s} fits {@code maxW}. */
    private float fitSize(String s, float size, float maxW) {
        float w = text.measureText(s);
        if (w <= maxW || w <= 0) return size;
        return size * maxW / w;
    }

    private float alignedX(String align, float boxW, float textW, boolean defaultRight) {
        String a = align == null ? (defaultRight ? "right" : "left") : align;
        if ("right".equals(a)) return boxW - textW;
        if ("mid".equals(a)) return (boxW - textW) / 2f;
        return 0;
    }

    /** The prototype's {@code letter-spacing: -.02em} on the clock digits (the am/pm mark has none). */
    static final float CLOCK_TRACKING = -0.02f;

    private void clock(Canvas c, KynthosLayout.Widget wd, float bw, float bh, int color, Typeface face, float shadowR) {
        String[] t = data.clock();
        String time = t == null || t[0] == null ? "" : t[0];
        String ap = t == null || t.length < 2 || t[1] == null ? "" : t[1];
        float size = textSize(bw, bh, 80, 26);
        boolean outline = "outline".equals(wd.str("style", "plain"));
        setText(color, face, size, outline ? 0 : shadowR);
        text.setLetterSpacing(CLOCK_TRACKING);
        if (outline) {
            text.setStyle(Paint.Style.STROKE);
            text.setStrokeWidth(Math.max(1f, size * 0.03f));
        }
        float apW = ap.isEmpty() ? 0 : size * 0.28f * 0.6f * ap.length() + size * 0.12f;
        size = fitSize(time, size, bw - apW);
        text.setTextSize(size);
        float tw = text.measureText(time);
        float x = alignedX(wd.str("align", "right"), bw, tw + apW, true);
        float base = bh / 2f + size * 0.34f;
        c.drawText(time, x, base, text);
        if (!ap.isEmpty()) {
            text.setTextSize(size * 0.28f);
            text.setLetterSpacing(0f);
            c.drawText(ap, x + tw + size * 0.12f, base, text);
        }
    }

    private void line(Canvas c, KynthosLayout.Widget wd, float bw, float bh, int color, Typeface face, String s,
                      float pctH, float pctW, float shadowR) {
        if (s == null || s.isEmpty()) return;
        float size = textSize(bw, bh, pctH, pctW);
        setText(color, face, size, shadowR);
        size = fitSize(s, size, bw);
        text.setTextSize(size);
        float x = alignedX(wd.str("align", "left"), bw, text.measureText(s), false);
        c.drawText(s, x, bh / 2f + size * 0.34f, text);
    }

    private void weather(Canvas c, KynthosLayout.Widget wd, float bw, float bh, int color, Typeface face, float shadowR) {
        String[] items = data.weather();
        if (items == null || items.length == 0) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.length; i++) sb.append(i == 0 ? "" : "   ").append(items[i]);
        line(c, wd, bw, bh, color, face, sb.toString(), 62, 7f, shadowR);
    }

    private void pc(Canvas c, KynthosLayout.Widget wd, float bw, float bh, int color, Typeface face, float shadowR) {
        String[] st = data.pcStatus();
        String s = st == null || st[0] == null ? "PC status" : st[0];
        boolean up = st != null && st.length > 1 && "up".equals(st[1]);
        float size = textSize(bw, bh, 62, 6.5f);
        setText(color, face, size, shadowR);
        float dot = size * 0.55f;
        size = fitSize(s, size, bw - dot * 1.6f);
        text.setTextSize(size);
        float tw = text.measureText(s);
        float x = alignedX(wd.str("align", "left"), bw, tw + dot * 1.6f, false);
        fill.setColor(up ? 0xFF6FD08C : 0xFFE9C46A);
        c.drawCircle(x + dot / 2f, bh / 2f, dot / 2f, fill);
        c.drawText(s, x + dot * 1.6f, bh / 2f + size * 0.34f, text);
    }

    // ------------------------------------------------------------ player

    private void np(Canvas c, KynthosLayout.Widget wd, float bw, float bh, int color, Typeface face, Typeface bold) {
        String[] song = data.song();
        String title = song == null || song[0] == null ? "Nothing playing" : song[0];
        String artist = song == null || song.length < 2 || song[1] == null ? "" : song[1];
        Bitmap cover = data.image("cover");
        if ("big".equals(wd.str("style", "pill"))) {
            float ch = bh * 0.92f;
            RectF cr = new RectF(0, (bh - ch) / 2f, ch, (bh + ch) / 2f);
            drawRounded(c, cover, cr, bh * 0.04f, 0xFF2A2433);
            float tx = ch + bw * 0.06f;
            float kSize = textSize(bw, bh, 5, 1.6f);
            setText(color, data.face("body", false), kSize, 0);
            text.setAlpha(180);
            text.setLetterSpacing(0.2f);
            c.drawText("NOW PLAYING ON THE TV", tx, bh * 0.34f, text);
            float tSize = textSize(bw, bh, 16, 5.4f);
            setText(color, bold, tSize, 0);
            tSize = fitSize(title, tSize, bw - tx);
            text.setTextSize(tSize);
            c.drawText(title, tx, bh * 0.34f + bh * 0.07f + tSize, text);
            float aSize = textSize(bw, bh, 9, 3f);
            setText(color, face, aSize, 0);
            text.setAlpha(205);
            c.drawText(artist, tx, bh * 0.34f + bh * 0.07f + tSize + bh * 0.05f + aSize, text);
            return;
        }
        float r = bh / 2f;
        fill.setColor(0xD1140F1A);
        c.drawRoundRect(rect, r, r, fill);
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(Math.max(1f, bh * 0.015f));
        fill.setColor(0x1FFFFFFF);
        c.drawRoundRect(rect, r, r, fill);
        fill.setStyle(Paint.Style.FILL);
        float pad = bh * 0.06f, cs = bh * 0.72f;
        RectF cr = new RectF(pad + bh * 0.06f, (bh - cs) / 2f, pad + bh * 0.06f + cs, (bh + cs) / 2f);
        drawRounded(c, cover, cr, bh * 0.14f, 0xFF2A2433);
        float icon = bh * 0.30f, gap = bh * 0.10f;
        float ctlW = icon * 3 + gap * 2;
        float ctlX = bw - bh * 0.05f - bh * 0.06f - ctlW;
        String[] names = {"prev", "pause", "next"};
        for (int i = 0; i < 3; i++) {
            Drawable d = data.icon(names[i]);
            if (d == null) continue;
            int x = Math.round(ctlX + i * (icon + gap));
            int y = Math.round((bh - icon) / 2f);
            d.setBounds(x, y, Math.round(x + icon), Math.round(y + icon));
            d.setTint(color);
            d.draw(c);
        }
        float tx = cr.right + bh * 0.04f;
        float room = ctlX - tx - bh * 0.04f;
        float tSize = Math.min(bh * 0.26f, bw * 0.06f);
        setText(color, face, tSize, 0);
        tSize = fitSize(title, tSize, room);
        text.setTextSize(tSize);
        c.drawText(title, tx, bh * 0.46f, text);
        float aSize = Math.min(bh * 0.22f, bw * 0.05f);
        setText(color, face, aSize, 0);
        text.setAlpha(165);
        float aFit = fitSize(artist, aSize, room);
        text.setTextSize(aFit);
        c.drawText(artist, tx, bh * 0.46f + aFit * 1.15f, text);
        fill.setColor(0x26FFFFFF);
        float barL = bw * 0.28f, barR = bw * 0.92f, barY = bh * 0.91f, barH = Math.max(1f, bh * 0.03f);
        c.drawRoundRect(barL, barY - barH, barR, barY, barH, barH, fill);
        fill.setColor(lampLine(data.hour()));
        c.drawRoundRect(barL, barY - barH, barL + (barR - barL) * 0.38f, barY, barH, barH, fill);
    }

    // ------------------------------------------------------------ pictures

    private void drawRounded(Canvas c, Bitmap b, RectF to, float radius, int placeholder) {
        if (b == null) {
            fill.setColor(placeholder);
            c.drawRoundRect(to, radius, radius, fill);
            return;
        }
        int save = c.save();
        android.graphics.Path p = new android.graphics.Path();
        p.addRoundRect(to, radius, radius, android.graphics.Path.Direction.CW);
        c.clipPath(p);
        drawCover(c, b, to, 1f, 255);
        c.restoreToCount(save);
    }

    /** Fills {@code to} with the middle of the picture, like CSS object-fit: cover. */
    private void drawCover(Canvas c, Bitmap b, RectF to, float zoom, int alpha) {
        float s = Math.max(to.width() / b.getWidth(), to.height() / b.getHeight()) * zoom;
        float sw = to.width() / s, sh = to.height() / s;
        float sx = (b.getWidth() - sw) / 2f, sy = (b.getHeight() - sh) / 2f;
        src.set(Math.round(sx), Math.round(sy), Math.round(sx + sw), Math.round(sy + sh));
        pic.setAlpha(alpha);
        c.drawBitmap(b, src, to, pic);
        pic.setAlpha(255);
    }

    /** Fits the whole picture inside {@code to} (object-fit: contain). */
    private void drawContain(Canvas c, Bitmap b, RectF to, int alpha) {
        float s = Math.min(to.width() / b.getWidth(), to.height() / b.getHeight());
        float w = b.getWidth() * s, h = b.getHeight() * s;
        dst.set(to.centerX() - w / 2f, to.centerY() - h / 2f, to.centerX() + w / 2f, to.centerY() + h / 2f);
        pic.setAlpha(alpha);
        c.drawBitmap(b, null, dst, pic);
        pic.setAlpha(255);
    }

    private void placeholder(Canvas c, RectF to, String label) {
        fill.setColor(0xFF2A2433);
        c.drawRect(to, fill);
        fill.setColor(0x33FFFFFF);
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(Math.max(1f, to.height() * 0.01f));
        c.drawLine(to.left, to.top, to.right, to.bottom, fill);
        c.drawLine(to.left, to.bottom, to.right, to.top, fill);
        fill.setStyle(Paint.Style.FILL);
        if (label != null) {
            setText(0x99FFFFFF, Typeface.DEFAULT, Math.min(to.height() * 0.12f, to.width() * 0.12f), 0);
            float w = text.measureText(label);
            c.drawText(label, to.centerX() - w / 2f, to.centerY() + text.getTextSize() * 0.34f, text);
        }
    }

    private void slides(Canvas c, KynthosLayout.Widget wd, float bw, float bh) {
        java.util.List<String> pick = new java.util.ArrayList<>();
        com.google.gson.JsonElement picked = wd.extra.get("pick");
        if (picked != null && picked.isJsonArray()) {
            for (com.google.gson.JsonElement e : picked.getAsJsonArray()) {
                if (e.isJsonPrimitive()) pick.add(e.getAsString());
            }
        }
        String[] keys = data.slideKeys(wd.str("src", "album"), pick);
        int n = keys == null ? 0 : keys.length;
        int tick = data.tick();
        RectF to = new RectF(0, 0, bw, bh);
        int save = c.save();
        c.clipRect(to);
        boolean contain = "fit".equals(wd.str("fit", "fill"));
        float p = data.tickProgress();
        float fade = Math.min(1f, p / FADE_SHARE);
        float zoom = "zoom".equals(wd.str("trans", "fade")) ? 1f + 0.08f * p : 1f;
        Bitmap prev = n == 0 ? null : data.image(keys[Math.floorMod(tick - 1, n)]);
        Bitmap cur = n == 0 ? null : data.image(keys[Math.floorMod(tick, n)]);
        if (cur == null && prev == null) placeholder(c, to, "photos");
        if (prev != null && fade < 1f) {
            if (contain) drawContain(c, prev, to, 255);
            else drawCover(c, prev, to, 1f, 255);
        }
        if (cur != null) {
            if (contain) drawContain(c, cur, to, Math.round(fade * 255));
            else drawCover(c, cur, to, zoom, Math.round(fade * 255));
        }
        c.restoreToCount(save);
    }

    private void photo(Canvas c, KynthosLayout.Widget wd, float bw, float bh) {
        String ref = wd.str("ref", null);
        Bitmap b = data.image("album:" + (ref != null ? ref : Integer.toString(wd.num("img", 0))));
        boolean bare = "bare".equals(wd.str("frame", "polaroid"));
        if (bare) {
            RectF r = new RectF(0, 0, bw, bh);
            if (b == null) {
                int save = c.save();
                android.graphics.Path p = new android.graphics.Path();
                p.addRoundRect(r, bh * 0.04f, bh * 0.04f, android.graphics.Path.Direction.CW);
                c.clipPath(p);
                placeholder(c, r, "photo");
                c.restoreToCount(save);
            } else {
                drawRounded(c, b, r, bh * 0.04f, 0xFF2A2433);
            }
            return;
        }
        fill.setColor(Color.WHITE);
        fill.setShadowLayer(bh * 0.04f, 0, bh * 0.02f, 0x80000000);
        c.drawRect(rect, fill);
        fill.clearShadowLayer();
        RectF inner = new RectF(bh * 0.04f, bh * 0.04f, bw - bh * 0.04f, bh - bh * 0.12f);
        if (b == null) {
            placeholder(c, inner, "photo");
        } else {
            int save = c.save();
            c.clipRect(inner);
            drawCover(c, b, inner, 1f, 255);
            c.restoreToCount(save);
        }
    }

    private void sketch(Canvas c, KynthosLayout.Widget wd, float bw, float bh) {
        fill.setColor(0xFFF4F1EA);
        fill.setShadowLayer(bh * 0.04f, 0, bh * 0.02f, 0x80000000);
        c.drawRoundRect(rect, bh * 0.04f, bh * 0.04f, fill);
        fill.clearShadowLayer();
        String id = wd.str("sk", null);
        Bitmap b = data.image("sketch:" + (id != null ? id : Integer.toString(wd.num("sk", 0))));
        RectF inner = new RectF(bw * 0.03f, bh * 0.03f, bw * 0.97f, bh * 0.97f);
        if (b != null) {
            drawContain(c, b, inner, 255);
            return;
        }
        fill.setColor(0xFFD11A35);
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(Math.max(2f, bh * 0.02f));
        fill.setStrokeCap(Paint.Cap.ROUND);
        android.graphics.Path p = new android.graphics.Path();
        p.moveTo(bw * 0.2f, bh * 0.7f);
        p.cubicTo(bw * 0.3f, bh * 0.1f, bw * 0.6f, bh * 0.9f, bw * 0.8f, bh * 0.3f);
        c.drawPath(p, fill);
        fill.setStyle(Paint.Style.FILL);
        fill.setStrokeCap(Paint.Cap.BUTT);
    }

    // ------------------------------------------------------------ cards

    private void note(Canvas c, KynthosLayout.Widget wd, float bw, float bh, Typeface face) {
        int tint;
        try {
            tint = Color.parseColor(wd.str("tint", "#ffe58a"));
        } catch (IllegalArgumentException e) {
            tint = 0xFFFFE58A;
        }
        fill.setColor(tint);
        fill.setShadowLayer(bh * 0.04f, 0, bh * 0.02f, 0x73000000);
        c.drawRect(rect, fill);
        fill.clearShadowLayer();
        String custom = wd.str("text", null);
        String s = custom;
        if (s == null && wd.extra.has("noteId")) {
            s = data.noteTextById(wd.num("noteId", 0));
            if (s == null) s = data.noteText(0); // the note is gone: the first one stands in
        }
        if (s == null) s = data.noteText(wd.num("note", 0));
        if (s == null) s = "A family note";
        float size = Math.min(bh * 0.22f, bw * 0.15f);
        setText(0xFF2A2016, face, size, 0);
        float padX = bw * 0.09f, padY = bh * 0.09f;
        int width = Math.max(1, Math.round(bw - padX * 2));
        StaticLayout sl = new StaticLayout(s, text, width, Layout.Alignment.ALIGN_CENTER, 1.0f, 0f, false);
        while (sl.getHeight() > bh - padY * 2 && size > 6f) {
            size *= 0.9f;
            text.setTextSize(size);
            sl = new StaticLayout(s, text, width, Layout.Alignment.ALIGN_CENTER, 1.0f, 0f, false);
        }
        c.save();
        c.translate(padX, (bh - sl.getHeight()) / 2f);
        sl.draw(c);
        c.restore();
    }

    private void reminder(Canvas c, KynthosLayout.Widget wd, float bw, float bh, Typeface face, Typeface bold) {
        com.google.gson.JsonElement remEl = wd.extra.get("rem");
        String rem = remEl != null && remEl.isJsonPrimitive() ? remEl.getAsString() : "next";
        com.google.gson.JsonElement hide = wd.extra.get("hidePast");
        boolean hidePast = hide == null || !hide.isJsonPrimitive() || hide.getAsBoolean();
        String[] r = data.reminder(rem, hidePast);
        fill.setColor(0xF0FFFFFF);
        fill.setShadowLayer(bh * 0.04f, 0, bh * 0.02f, 0x73000000);
        c.drawRoundRect(rect, bh * 0.06f, bh * 0.06f, fill);
        fill.clearShadowLayer();
        String day = r == null ? "--" : r[0], month = r == null ? "" : r[1].toUpperCase();
        String title = r == null ? "A date to look forward to" : r[2], inn = r == null ? "" : r[3];
        float padX = bw * 0.09f;
        float dSize = Math.min(bh * 0.40f, bw * 0.26f);
        setText(0xFF1A1420, bold, dSize, 0);
        c.drawText(day, padX, bh * 0.08f + dSize * 0.9f, text);
        float mSize = Math.min(bh * 0.10f, bw * 0.07f);
        setText(0xFFD11A35, data.face("body", false), mSize, 0);
        text.setLetterSpacing(0.14f);
        float y = bh * 0.08f + dSize * 0.9f + mSize * 1.5f;
        c.drawText(month, padX, y, text);
        float tSize = Math.min(bh * 0.13f, bw * 0.09f);
        setText(0xFF1A1420, bold, tSize, 0);
        tSize = fitSize(title, tSize, bw - padX * 2);
        text.setTextSize(tSize);
        y += tSize * 1.6f;
        c.drawText(title, padX, y, text);
        float iSize = Math.min(bh * 0.10f, bw * 0.07f);
        setText(0x991A1420, face, iSize, 0);
        c.drawText(inn, padX, y + iSize * 1.5f, text);
    }

    private void spot(Canvas c, KynthosLayout.Widget wd, float bw, float bh, int color, Typeface face, Typeface bold) {
        String gameKey = wd.str("game", null);
        String g = gameKey != null ? gameKey : Integer.toString(wd.num("g", 0));
        RectF to = new RectF(0, 0, bw, bh);
        Bitmap hero = data.image("spot:" + g + ":hero");
        if (hero == null) {
            fill.setColor(0xFF1C1724);
            c.drawRect(to, fill);
        } else {
            drawCover(c, hero, to, 1f, 255);
        }
        fill.setShader(new LinearGradient(0, 0, bw, 0, new int[]{0xE6000000, 0x66000000, 0x1A000000},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(to, fill);
        fill.setShader(null);
        Bitmap logo = data.image("spot:" + g + ":logo");
        if (logo != null) drawContainLeft(c, logo, new RectF(bw * 0.06f, bh * 0.18f, bw * 0.44f, bh * 0.50f));
        else {
            // No logo art for this game: its name stands in, as large as the logo would be.
            String name = data.spotTitle(g);
            if (name != null) {
                float nSize = Math.min(bh * 0.12f, bw * 0.06f);
                setText(color, bold, nSize, 0);
                text.setTextSize(fitSize(name, nSize, bw * 0.44f));
                c.drawText(name, bw * 0.06f, bh * 0.35f, text);
            }
        }
        String meta = data.spotLineRef(g);
        if (meta != null) {
            float mSize = textSize(bw, bh, 6, 2.4f);
            setText(color, face, mSize, 0);
            text.setAlpha(217);
            float room = bw * 0.44f;
            text.setTextSize(fitSize(meta, mSize, room));
            c.drawText(meta, bw * 0.06f, bh * 0.60f + mSize, text);
        }
        Bitmap cover = data.image("spot:" + g + ":cover");
        float ch = bh * 0.76f, cw = ch * 2f / 3f;
        RectF cr = new RectF(bw - bw * 0.06f - cw, bh * 0.12f, bw - bw * 0.06f, bh * 0.12f + ch);
        drawRounded(c, cover, cr, bh * 0.02f, 0xFF2A2433);
    }

    private void drawContainLeft(Canvas c, Bitmap b, RectF to) {
        float s = Math.min(to.width() / b.getWidth(), to.height() / b.getHeight());
        float w = b.getWidth() * s, h = b.getHeight() * s;
        dst.set(to.left, to.centerY() - h / 2f, to.left + w, to.centerY() + h / 2f);
        c.drawBitmap(b, null, dst, pic);
    }
}
