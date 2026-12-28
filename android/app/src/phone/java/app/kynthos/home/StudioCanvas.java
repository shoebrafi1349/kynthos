package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * The Wall Studio's canvas (round 65): the TV's 16:9 screen with the layout drawn by the same painter the TV uses.
 * Touch a widget to select it, drag to move it, drag the white dot at its corner to resize. Boxes stay in percent of
 * the screen. With the grid on, moves snap to a 20 by 22 grid and sizes to 5 and 8.9 percent steps. The view owns
 * no history: it reports the layout while a finger is down ({@code done} false) and once more when it lifts.
 * The drawing is {@link StudioData#paint}: the TV's real pictures and values, nothing sample.
 */
final class StudioCanvas extends View {
    interface Listener {
        /** A finger went down on a widget (or on nothing: null). */
        void onSelect(String id);

        /** A drag is about to change the layout: the owner keeps the old one for Undo. */
        void onDragStart(KynthosLayout before);

        void onChange(KynthosLayout layout, boolean done);
    }

    private static final float HANDLE_DP = 22f;
    private static final float MOVE_GRID_X = 2.5f;
    private static final float MOVE_GRID_Y = 100f / 22.5f;
    private static final float SIZE_GRID_X = 5f;
    private static final float SIZE_GRID_Y = 100f / 11.25f;

    private StudioData data;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint();
    private KynthosLayout layout;
    private String selected;
    private boolean snap = true;
    private Listener listener;

    private String dragId;
    private boolean resizing;
    private float downX, downY;
    private double startX, startY, startW, startH;
    private boolean moved;

    StudioCanvas(Context c, StudioData data, KynthosLayout layout) {
        super(c);
        this.data = data;
        this.layout = layout;
        line.setStyle(Paint.Style.STROKE);
        line.setColor(KynthosUi.ACCENT);
        grid.setColor(0x0FFFFFFF);
        grid.setStrokeWidth(1f);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setLayout(KynthosLayout l) {
        layout = l;
        invalidate();
    }

    void setSelected(String id) {
        selected = id;
        invalidate();
    }

    /** The data behind the pictures changed (the TV shared something new): draw with it. */
    void setData(StudioData d) {
        data = d;
        invalidate();
    }

    KynthosLayout layout() {
        return layout;
    }

    void setSnap(boolean on) {
        snap = on;
        invalidate();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        int fw = Math.min(w, h * 16 / 9);
        setMeasuredDimension(fw, fw * 9 / 16);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        data.paint(c, w, h, layout);
        if (snap) {
            for (int i = 1; i < 20; i++) c.drawLine(w * i / 20f, 0, w * i / 20f, h, grid);
            for (int i = 1; i < 10; i++) c.drawLine(0, h * i / 10f, w, h * i / 10f, grid);
        }
        KynthosLayout.Widget s = selected == null ? null : layout.find(selected);
        if (s == null) return;
        RectF b = LayoutPainter.boxOf(s, w, h);
        float density = getResources().getDisplayMetrics().density;
        line.setStrokeWidth(2f * density);
        int save = c.save();
        if (s.tilt != 0) c.rotate(s.tilt, b.centerX(), b.centerY());
        c.drawRect(b, line);
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setColor(0xFFFFFFFF);
        c.drawCircle(b.right, b.bottom, 7f * density, dot);
        dot.setStyle(Paint.Style.STROKE);
        dot.setStrokeWidth(3f * density);
        dot.setColor(KynthosUi.ACCENT);
        c.drawCircle(b.right, b.bottom, 7f * density, dot);
        c.restoreToCount(save);
    }

    private String hit(float x, float y) {
        float w = getWidth(), h = getHeight();
        for (int i = layout.widgets.size() - 1; i >= 0; i--) {
            KynthosLayout.Widget wd = layout.widgets.get(i);
            if (LayoutPainter.boxOf(wd, w, h).contains(x, y)) return wd.id;
        }
        return null;
    }

    private boolean onHandle(KynthosLayout.Widget s, float x, float y) {
        RectF b = LayoutPainter.boxOf(s, getWidth(), getHeight());
        float r = HANDLE_DP * getResources().getDisplayMetrics().density;
        return Math.abs(x - b.right) <= r && Math.abs(y - b.bottom) <= r;
    }

    private double snapTo(double v, float grid) {
        return snap ? Math.round(v / grid) * grid : v;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                KynthosLayout.Widget sel = selected == null ? null : layout.find(selected);
                String id;
                if (sel != null && onHandle(sel, x, y)) {
                    id = sel.id;
                    resizing = true;
                } else {
                    id = hit(x, y);
                    resizing = false;
                }
                if (listener != null) listener.onSelect(id);
                selected = id;
                dragId = id;
                moved = false;
                KynthosLayout.Widget w = id == null ? null : layout.find(id);
                if (w != null) {
                    downX = x;
                    downY = y;
                    startX = w.x;
                    startY = w.y;
                    startW = w.w;
                    startH = w.h;
                }
                invalidate();
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                KynthosLayout.Widget w = dragId == null ? null : layout.find(dragId);
                if (w == null) return true;
                double dx = (x - downX) / getWidth() * 100.0, dy = (y - downY) / getHeight() * 100.0;
                if (!moved && Math.abs(dx) + Math.abs(dy) > 0.3) {
                    moved = true;
                    if (listener != null) listener.onDragStart(layout);
                }
                if (!moved) return true;
                KynthosLayout.Widget next = resizing
                        ? w.withBox(w.x, w.y, snapTo(startW + dx, SIZE_GRID_X), snapTo(startH + dy, SIZE_GRID_Y))
                        : w.withBox(snapTo(startX + dx, MOVE_GRID_X), snapTo(startY + dy, MOVE_GRID_Y), w.w, w.h);
                layout = layout.replace(next);
                invalidate();
                if (listener != null) listener.onChange(layout, false);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (moved && listener != null) listener.onChange(layout, true);
                dragId = null;
                moved = false;
                return true;
            default:
                return true;
        }
    }
}
