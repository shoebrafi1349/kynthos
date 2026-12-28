package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;

/** One effect on the Lights page: a card with a tiny looping preview, its name and who can run it. */
final class EffectTile extends View {
    private static final int DOTS = 5;
    private static final float[] PALETTE = {0f, 40f, 120f, 190f, 260f, 310f};

    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint name = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private String id = "still";
    private String title = "";
    private String partsText = "";
    private boolean selected;
    private boolean usesColour = true;
    private int base = Color.WHITE;
    private boolean animate = true;

    EffectTile(Context c) {
        super(c);
        name.setTypeface(KynthosUi.font(c, KynthosUi.Weight.BOLD));
        name.setTextSize(KynthosUi.dp(c, 14));
        name.setColor(KynthosUi.TEXT);
        small.setTypeface(KynthosUi.font(c, KynthosUi.Weight.REGULAR));
        small.setTextSize(KynthosUi.dp(c, 11));
        card.setStyle(Paint.Style.FILL);
        setMinimumHeight(KynthosUi.dp(c, 76));
        animate = Settings.Global.getFloat(c.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f;
        KynthosViews.focusable(this);
    }

    void bind(String effectId, String effectName, String parts, boolean isSelected, boolean colour, int baseColourArgb) {
        id = effectId == null ? "still" : effectId;
        title = effectName == null ? "" : effectName;
        partsText = parts == null ? "" : parts;
        selected = isSelected;
        usesColour = colour;
        base = baseColourArgb;
        setContentDescription(title + ", " + partsText);
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        setMeasuredDimension(width, Math.max(getMinimumHeight(), KynthosUi.dp(getContext(), 78)));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        Context c = getContext();
        float r = KynthosUi.dp(c, 12);
        rect.set(1, 1, getWidth() - 1, getHeight() - 1);
        card.setStyle(Paint.Style.FILL);
        card.setColor(KynthosUi.SURFACE_2);
        canvas.drawRoundRect(rect, r, r, card);
        card.setStyle(Paint.Style.STROKE);
        card.setStrokeWidth(KynthosUi.dp(c, selected ? 2 : 1));
        card.setColor(selected ? KynthosUi.ACCENT : KynthosUi.BORDER);
        canvas.drawRoundRect(rect, r, r, card);
        float t = animate ? (SystemClock.uptimeMillis() % 100000L) / 1000f : 1.3f;
        float pad = KynthosUi.dp(c, 10);
        float dw = KynthosUi.dp(c, 14);
        float dh = KynthosUi.dp(c, 6);
        float gap = KynthosUi.dp(c, 4);
        for (int i = 0; i < DOTS; i++) {
            dot.setColor(previewColour(i, t));
            float x = pad + i * (dw + gap);
            rect.set(x, pad, x + dw, pad + dh);
            canvas.drawRoundRect(rect, dh, dh, dot);
        }
        canvas.drawText(title, pad, getHeight() * 0.58f, name);
        small.setColor("every part".equals(partsText) ? KynthosUi.MUTED : KynthosUi.WARN);
        canvas.drawText(partsText, pad, getHeight() * 0.58f + KynthosUi.dp(c, 16), small);
        if (animate) postInvalidateOnAnimation();
    }

    private static int hsv(float h, float s, float v) {
        return Color.HSVToColor(new float[] {((h % 360f) + 360f) % 360f, s, Math.max(0.05f, Math.min(1f, v))});
    }

    private static float hash(int a, int b) {
        double x = Math.sin(a * 127.1 + b * 311.7) * 43758.5453;
        return (float) (x - Math.floor(x));
    }

    /** The colour of dot i at time t seconds, per effect id (a cartoon of what the lights do). */
    private int previewColour(int i, float t) {
        float[] hsvBase = new float[3];
        Color.colorToHSV(usesColour ? base : Color.WHITE, hsvBase);
        float ph = (t * 0.6f) % 1f;
        float p = i / (float) (DOTS - 1);
        switch (id) {
            case "still":
                return hsv(hsvBase[0], hsvBase[1], 1f);
            case "breathe":
                return hsv(hsvBase[0], hsvBase[1], 0.06f + 0.94f * (0.5f - 0.5f * (float) Math.cos(ph * 2 * Math.PI)));
            case "flash":
                return hsv(hsvBase[0], hsvBase[1], ph < 0.18f ? 1f : 0f);
            case "double_flash":
                return hsv(hsvBase[0], hsvBase[1], (ph < 0.1f || (ph > 0.2f && ph < 0.3f)) ? 1f : 0f);
            case "colour_cycle":
                return hsv(t * 54f, 1f, 1f);
            case "wave":
            case "rainbow":
                return hsv(p * 360f - t * 96f, 1f, 1f);
            case "random":
                return hsv(hash(i, (int) (t * 3f)) * 360f, 1f, 1f);
            case "gradient":
                return hsv(p * 150f + t * 15f, 1f, 1f);
            case "colour_shift": {
                float q = t * 0.5f;
                int a = (int) q % PALETTE.length;
                float f = q % 1f;
                float e = f < 0.6f ? 0f : (f - 0.6f) / 0.4f;
                float ha = PALETTE[a];
                float hb = PALETTE[(a + 1) % PALETTE.length];
                if (hb < ha) hb += 360f;
                return hsv(ha + (hb - ha) * e, 1f, 1f);
            }
            case "dazzle": {
                int k = (int) (t * 4f);
                return hash(i, k) < 0.3f ? hsv(hash(i + 50, k) * 360f, 0.6f, 1f) : hsv(0f, 0f, 0.06f);
            }
            default:
                return hsv(hsvBase[0], hsvBase[1], 1f);
        }
    }
}
