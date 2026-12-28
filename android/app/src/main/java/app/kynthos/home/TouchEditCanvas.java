package app.kynthos.home;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import app.kynthos.stream.nvstream.input.ControllerPacket;

import java.util.ArrayList;
import java.util.List;

/**
 * The editor's drawing surface (round-9-stream-tools.html, frame 8): every control of the screen,
 * the active layer solid and the other faint. A finger drags a control, two fingers on a selected
 * control pinch it larger or smaller. It owns the list while a gesture runs and tells the editor.
 */
@SuppressLint("ViewConstructor")
final class TouchEditCanvas extends View {
    interface Listener {
        /** A control was selected (or null for none). */
        void onSelect(String id);

        /** The list changed; {@code done} is true when the gesture ended. */
        void onChange(List<TouchElement> list, boolean done);
    }

    private static final int OTHER_LAYER_ALPHA = 70;

    private final StreamStyle st;
    private final TouchPaint painter;
    private final Listener listener;
    private final TouchPaint.State state = new TouchPaint.State();

    private List<TouchElement> elements = new ArrayList<>();
    private TouchSettings settings = TouchSettings.defaults();
    private TouchElement.Layer active = TouchElement.Layer.GAMEPAD;
    private String selectedId;

    private int dragId = -1;
    private float grabDx;
    private float grabDy;
    private boolean pinching;
    private float pinchStart;
    private float startW;
    private float startH;

    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF outlineRect = new RectF();
    private static final int CYAN_OUTLINE = Color.parseColor("#7dd3fc");
    private static final int CYAN_FILL = Color.argb(71, 125, 211, 252);
    private static final int WHITE_DASHED = Color.argb(128, 255, 255, 255);

    TouchEditCanvas(Context c, StreamStyle st, TouchPaint painter, Listener listener) {
        super(c);
        this.st = st;
        this.painter = painter;
        this.listener = listener;
        state.editing = true;
    }

    void setModel(List<TouchElement> list, TouchSettings s, TouchElement.Layer layer, String selected) {
        elements = list;
        settings = s;
        active = layer;
        selectedId = selected;
        invalidate();
    }

    private TouchGeometry.Box boxOf(TouchElement e) {
        return TouchGeometry.box(e, getWidth(), getHeight(), settings.style(e.layer).scale);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        for (int pass = 0; pass < 2; pass++) {
            boolean activePass = pass == 1;
            for (TouchElement e : elements) {
                if ((e.layer == active) != activePass) continue;
                TouchGeometry.Box b = boxOf(e);
                TouchSettings.Style style = settings.style(e.layer);
                boolean isSelected = activePass && e.id.equals(selectedId);
                state.selected = isSelected;
                state.editing = false;
                int save = canvas.save();
                canvas.translate(b.left, b.top);
                if (!activePass) {
                    canvas.saveLayerAlpha(0, 0, b.width, b.height, OTHER_LAYER_ALPHA);
                }
                painter.draw(canvas, e, b.width, b.height, style.skin.palette(st), state);
                canvas.restoreToCount(save);

                if (activePass) {
                    drawOutline(canvas, e, b, isSelected);
                }
            }
        }
    }

    private void drawOutline(Canvas canvas, TouchElement e, TouchGeometry.Box b, boolean selected) {
        float offset = Math.max(2f, st.cq(0.2f));
        outlineRect.set(b.left - offset, b.top - offset, b.left + b.width + offset, b.top + b.height + offset);
        float radius;
        if (e.kind == TouchElement.Kind.STICK || e.kind == TouchElement.Kind.MOUSE || isRoundButton(e)) {
            radius = Math.min(outlineRect.width(), outlineRect.height()) / 2f;
        } else if (e.kind == TouchElement.Kind.DPAD) {
            radius = Math.min(outlineRect.width(), outlineRect.height()) * 0.24f;
        } else {
            radius = Math.min(outlineRect.width(), outlineRect.height()) * 0.27f;
        }

        if (selected) {
            outlinePaint.reset();
            outlinePaint.setAntiAlias(true);
            outlinePaint.setStyle(Paint.Style.FILL);
            outlinePaint.setColor(CYAN_FILL);
            canvas.drawRoundRect(outlineRect, radius, radius, outlinePaint);

            outlinePaint.setStyle(Paint.Style.STROKE);
            outlinePaint.setStrokeWidth(Math.max(2.5f, st.cq(0.22f)));
            outlinePaint.setColor(CYAN_OUTLINE);
            canvas.drawRoundRect(outlineRect, radius, radius, outlinePaint);
        } else {
            outlinePaint.reset();
            outlinePaint.setAntiAlias(true);
            outlinePaint.setStyle(Paint.Style.STROKE);
            float strokeW = Math.max(2f, st.cq(0.18f));
            outlinePaint.setStrokeWidth(strokeW);
            outlinePaint.setColor(WHITE_DASHED);
            outlinePaint.setPathEffect(new DashPathEffect(new float[]{strokeW * 3f, strokeW * 2f}, 0));
            canvas.drawRoundRect(outlineRect, radius, radius, outlinePaint);
        }
    }

    private static boolean isRoundButton(TouchElement e) {
        if (e.kind != TouchElement.Kind.BUTTON) return false;
        return e.code == ControllerPacket.A_FLAG || e.code == ControllerPacket.B_FLAG
                || e.code == ControllerPacket.X_FLAG || e.code == ControllerPacket.Y_FLAG
                || e.code == ControllerPacket.LS_CLK_FLAG || e.code == ControllerPacket.RS_CLK_FLAG
                || e.code == ControllerPacket.SPECIAL_BUTTON_FLAG;
    }

    private int hitActive(float x, float y) {
        List<TouchGeometry.Box> boxes = new ArrayList<>();
        List<Integer> index = new ArrayList<>();
        for (int i = 0; i < elements.size(); i++) {
            if (elements.get(i).layer != active) continue;
            boxes.add(boxOf(elements.get(i)));
            index.add(i);
        }
        int h = TouchGeometry.hit(boxes, x, y);
        return h < 0 ? -1 : index.get(h);
    }

    @Override
    @SuppressLint("ClickableViewAccessibility")
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down(e.getX(), e.getY());
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                startPinch(e);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pinching && e.getPointerCount() >= 2) pinch(e);
                else if (!pinching) drag(e.getX(), e.getY());
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (pinching && e.getPointerCount() <= 2) {
                    pinching = false;
                    dragId = -1;
                    listener.onChange(elements, true);
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragId >= 0 || pinching) listener.onChange(elements, true);
                dragId = -1;
                pinching = false;
                return true;
            default:
                return true;
        }
    }

    private void down(float x, float y) {
        int i = hitActive(x, y);
        dragId = i;
        if (i < 0) {
            selectedId = null;
            listener.onSelect(null);
            invalidate();
            return;
        }
        TouchElement el = elements.get(i);
        TouchGeometry.Box b = boxOf(el);
        grabDx = x - b.centerX();
        grabDy = y - b.centerY();
        selectedId = el.id;
        listener.onSelect(el.id);
        invalidate();
    }

    private void drag(float x, float y) {
        if (dragId < 0 || dragId >= elements.size()) return;
        float[] c = TouchGeometry.fractionOf(x - grabDx, y - grabDy, getWidth(), getHeight());
        elements = TouchEditing.move(elements, elements.get(dragId).id, c[0], c[1]);
        listener.onChange(elements, false);
        invalidate();
    }

    private void startPinch(MotionEvent e) {
        TouchElement sel = TouchEditing.find(elements, selectedId);
        if (sel == null || e.getPointerCount() < 2) return;
        pinching = true;
        pinchStart = distance(e);
        startW = sel.w;
        startH = sel.h;
    }

    private void pinch(MotionEvent e) {
        float f = TouchGeometry.pinchFactor(pinchStart, distance(e));
        elements = TouchEditing.resize(elements, selectedId, startW * f, startH * f);
        listener.onChange(elements, false);
        invalidate();
    }

    private static float distance(MotionEvent e) {
        return (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
    }
}
