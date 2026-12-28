package app.kynthos.home;

import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import app.kynthos.stream.nvstream.input.ControllerPacket;

/**
 * Draws one touch control in a skin (round-9-stream-tools.html, frames 7 to 8): the live overlay
 * and the editor both use it, so what you edit is what you play with. Everything is drawn inside
 * a w by h box at the origin.
 */
final class TouchPaint {
    /** What a control looks like right now. */
    static final class State {
        boolean pressed;
        /** The d-pad directions held (ControllerPacket flags). */
        int dpadFlags;
        /** A stick knob's push, -1..1 on each axis, y down as drawn. */
        float knobX;
        float knobY;
        /** In the editor: a dashed outline, and an accent one when selected. */
        boolean editing;
        boolean selected;
    }

    private static final float KNOB_SHARE = 0.42f;
    private static final float KNOB_TRAVEL = 0.28f;

    private final StreamStyle st;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Typeface mono;

    TouchPaint(StreamStyle st) {
        this.st = st;
        this.mono = KynthosUi.font(st.a, KynthosUi.Weight.BOLD);
    }

    void draw(Canvas c, TouchElement e, float w, float h, TouchSkin.Palette p, State s) {
        switch (e.kind) {
            case STICK:
                drawStick(c, e, w, h, p, s);
                break;
            case DPAD:
                drawDpad(c, w, h, p, s);
                break;
            default:
                drawKey(c, e, w, h, p, s);
                break;
        }
        if (s.editing) drawEditOutline(c, w, h, s.selected);
    }

    // ------------------------------------------------------------------ keys and buttons

    private void drawKey(Canvas c, TouchElement e, float w, float h, TouchSkin.Palette p, State s) {
        boolean round = isRound(e);
        float inset = Math.min(w, h) * (s.pressed ? 0.06f : 0f);
        rect.set(inset, inset, w - inset, h - inset);
        float radius = round ? Math.min(rect.width(), rect.height()) / 2f : Math.min(rect.width(), rect.height()) * p.radius;
        if (s.pressed) drawGlow(c, rect, radius, p);
        fillGradient(c, rect, radius, s.pressed ? p.pressHi : p.fillHi, s.pressed ? p.pressLo : p.fillLo);
        stroke(c, rect, radius, s.pressed ? p.pressStroke : p.stroke);
        drawLabel(c, labelOf(e, p), w / 2f, h / 2f, w, h, p.text);
    }

    private static boolean isRound(TouchElement e) {
        if (e.kind == TouchElement.Kind.MOUSE) return true;
        if (e.kind != TouchElement.Kind.BUTTON) return false;
        return e.code == ControllerPacket.A_FLAG || e.code == ControllerPacket.B_FLAG
                || e.code == ControllerPacket.X_FLAG || e.code == ControllerPacket.Y_FLAG
                || e.code == ControllerPacket.LS_CLK_FLAG || e.code == ControllerPacket.RS_CLK_FLAG;
    }

    private static String labelOf(TouchElement e, TouchSkin.Palette p) {
        switch (e.kind) {
            case BUTTON:
                return p.faceLabel(e.code, e.label);
            case WHEEL:
                return e.code == TouchElement.WHEEL_UP ? "▲" : "▼";
            default:
                return e.label;
        }
    }

    /** Writes {@code text} centred on (x, y), sized to fit a w by h box. */
    private void drawLabel(Canvas c, String text, float x, float y, float w, float h, int color) {
        if (text == null || text.isEmpty()) return;
        paint.reset();
        paint.setAntiAlias(true);
        paint.setTypeface(mono);
        paint.setColor(color);
        paint.setTextAlign(Paint.Align.CENTER);
        float size = Math.min(h * 0.38f, w * 0.8f / Math.max(1, text.length()) * 1.6f);
        paint.setTextSize(Math.max(size, 8f));
        Paint.FontMetrics fm = paint.getFontMetrics();
        c.drawText(text, x, y - (fm.ascent + fm.descent) / 2f, paint);
    }

    // ------------------------------------------------------------------ sticks

    private void drawStick(Canvas c, TouchElement e, float w, float h, TouchSkin.Palette p, State s) {
        float d = Math.min(w, h);
        float cx = w / 2f;
        float cy = h / 2f;
        rect.set(cx - d / 2f, cy - d / 2f, cx + d / 2f, cy + d / 2f);
        fillGradient(c, rect, d / 2f, withAlpha(p.fillLo, 0.45f), withAlpha(p.fillLo, 0.9f));
        stroke(c, rect, d / 2f, p.stroke);
        if (e.layer == TouchElement.Layer.KEYS) {
            drawLabel(c, "W", cx, cy - d * 0.4f, d * 0.2f, d * 0.2f, withAlpha(p.text, 0.55f));
            drawLabel(c, "S", cx, cy + d * 0.4f, d * 0.2f, d * 0.2f, withAlpha(p.text, 0.55f));
            drawLabel(c, "A", cx - d * 0.4f, cy, d * 0.2f, d * 0.2f, withAlpha(p.text, 0.55f));
            drawLabel(c, "D", cx + d * 0.4f, cy, d * 0.2f, d * 0.2f, withAlpha(p.text, 0.55f));
        }
        float kr = d * KNOB_SHARE / 2f;
        float kx = cx + s.knobX * d * KNOB_TRAVEL;
        float ky = cy + s.knobY * d * KNOB_TRAVEL;
        rect.set(kx - kr, ky - kr, kx + kr, ky + kr);
        if (s.pressed) drawGlow(c, rect, kr, p);
        fillGradient(c, rect, kr, s.pressed ? p.pressHi : p.fillHi, s.pressed ? p.pressLo : withAlpha(p.fillLo, 1f));
        stroke(c, rect, kr, s.pressed ? p.pressStroke : p.stroke);
    }

    // ------------------------------------------------------------------ d-pad

    private void drawDpad(Canvas c, float w, float h, TouchSkin.Palette p, State s) {
        float d = Math.min(w, h);
        float cell = d / 3f;
        float ox = (w - d) / 2f;
        float oy = (h - d) / 2f;
        pad(c, ox + cell, oy, cell, p, (s.dpadFlags & ControllerPacket.UP_FLAG) != 0);
        pad(c, ox, oy + cell, cell, p, (s.dpadFlags & ControllerPacket.LEFT_FLAG) != 0);
        pad(c, ox + 2 * cell, oy + cell, cell, p, (s.dpadFlags & ControllerPacket.RIGHT_FLAG) != 0);
        pad(c, ox + cell, oy + 2 * cell, cell, p, (s.dpadFlags & ControllerPacket.DOWN_FLAG) != 0);
    }

    private void pad(Canvas c, float x, float y, float size, TouchSkin.Palette p, boolean down) {
        float gap = size * 0.06f;
        rect.set(x + gap, y + gap, x + size - gap, y + size - gap);
        float radius = size * p.radius * 1.4f;
        if (down) drawGlow(c, rect, radius, p);
        fillGradient(c, rect, radius, down ? p.pressHi : p.fillHi, down ? p.pressLo : p.fillLo);
        stroke(c, rect, radius, down ? p.pressStroke : p.stroke);
    }

    // ------------------------------------------------------------------ pieces

    private void fillGradient(Canvas c, RectF r, float radius, int hi, int lo) {
        paint.reset();
        paint.setAntiAlias(true);
        paint.setStyle(Paint.Style.FILL);
        float gr = Math.max(r.width(), r.height()) * 0.7f;
        paint.setShader(new RadialGradient(r.left + r.width() * 0.35f, r.top + r.height() * 0.3f, gr, hi, lo, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, radius, radius, paint);
    }

    private void stroke(Canvas c, RectF r, float radius, int color) {
        paint.reset();
        paint.setAntiAlias(true);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1.5f, st.cq(0.12f)));
        paint.setColor(color);
        c.drawRoundRect(r, radius, radius, paint);
    }

    /** A soft halo behind a pressed control: two translucent rings, since a shadow layer is not drawn for shapes on every Android. */
    private void drawGlow(Canvas c, RectF r, float radius, TouchSkin.Palette p) {
        float grow = Math.min(r.width(), r.height()) * 0.16f;
        paint.reset();
        paint.setAntiAlias(true);
        paint.setStyle(Paint.Style.FILL);
        for (int i = 2; i >= 1; i--) {
            float g = grow * i / 2f;
            rect.set(r.left - g, r.top - g, r.right + g, r.bottom + g);
            paint.setColor(withAlpha(p.glow, 0.22f / i));
            c.drawRoundRect(rect, radius + g, radius + g, paint);
        }
        rect.set(r);
    }

    private void drawEditOutline(Canvas c, float w, float h, boolean selected) {
        paint.reset();
        paint.setAntiAlias(true);
        paint.setStyle(Paint.Style.STROKE);
        float line = Math.max(2f, st.cq(0.2f));
        paint.setStrokeWidth(line);
        if (selected) {
            paint.setColor(st.accent);
        } else {
            paint.setColor(StreamStyle.withAlpha(st.text, 115));
            paint.setPathEffect(new DashPathEffect(new float[]{line * 3, line * 2}, 0));
        }
        float m = line;
        c.drawRect(m, m, w - m, h - m, paint);
    }

    private static int withAlpha(int color, float factor) {
        int a = Math.round(((color >>> 24) & 0xFF) * factor);
        return (color & 0x00FFFFFF) | (Math.min(255, a) << 24);
    }
}
