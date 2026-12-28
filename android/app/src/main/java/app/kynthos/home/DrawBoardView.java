package app.kynthos.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The drawing canvas (round-22): real touch events, smoothed, kept as {@link DrawStroke}s as fractions of the
 * canvas so the same drawing can be sent to the TV and redrawn at any size. The view only draws and
 * reports; {@link DrawPanel} sends.
 */
final class DrawBoardView extends View {
    /** The canvas is 16:9 like the TV, so strokes are not stretched; x and y are fractions of this area. */
    static final float HEIGHT_PER_WIDTH = 9f / 16f;
    private static final int BACKGROUND = Color.parseColor("#F6F1F8");

    interface Listener {
        void onStrokeStart(DrawStroke stroke);

        void onStrokeEnd(DrawStroke stroke);
    }

    private final List<DrawStroke> strokes = new ArrayList<>();
    private final Map<DrawStroke, Path> paths = new HashMap<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Listener listener;
    private int nextId = 1;
    private int color = Color.parseColor("#FF2D55");
    private int width = 90;
    private boolean erase;
    private DrawStroke active;
    private DrawStroke.Smoother smoother;

    DrawBoardView(Context c) {
        super(c);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setPen(int color, int width, boolean erase) {
        this.color = color;
        this.width = width;
        this.erase = erase;
    }

    /** A copy of the strokes drawn so far, oldest first. */
    List<DrawStroke> strokes() {
        return new ArrayList<>(strokes);
    }

    boolean isEmpty() {
        return strokes.isEmpty();
    }

    void undo() {
        if (strokes.isEmpty()) return;
        DrawStroke last = strokes.remove(strokes.size() - 1);
        paths.remove(last);
        invalidate();
    }

    void clear() {
        strokes.clear();
        paths.clear();
        invalidate();
    }

    /** The drawing on its background, for Save. */
    Bitmap snapshot() {
        Bitmap bmp = Bitmap.createBitmap(Math.max(1, getWidth()), Math.max(1, getHeight()), Bitmap.Config.ARGB_8888);
        draw(new Canvas(bmp));
        return bmp;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = Math.round(w * HEIGHT_PER_WIDTH);
        // Short of room (landscape): fill as much as fits, still 16:9.
        if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(heightSpec) < h) {
            h = MeasureSpec.getSize(heightSpec);
            w = Math.round(h / HEIGHT_PER_WIDTH);
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        paths.clear();
        for (DrawStroke s : strokes) paths.put(s, build(s, s != active));
    }

    /**
     * Round 53: the picture behind the drawing (a game's art or the uploaded photo), centre-cropped and dimmed as
     * the TV dims it, or null for plain. The strokes draw on their own layer above it, so the eraser never
     * rubs the picture out. The view owns the bitmap from here on.
     */
    void setBackdrop(Bitmap art) {
        Bitmap old = backdrop;
        backdrop = art;
        if (old != null && old != art && !old.isRecycled()) old.recycle();
        invalidate();
    }

    private Bitmap backdrop;
    private final Paint plain = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.Rect src = new android.graphics.Rect();
    private final android.graphics.Rect dst = new android.graphics.Rect();

    private void drawBackdrop(Canvas canvas) {
        Bitmap bg = backdrop;
        if (bg == null || bg.isRecycled() || getWidth() == 0) return;
        float scale = Math.max(getWidth() / (float) bg.getWidth(), getHeight() / (float) bg.getHeight());
        int sw = Math.round(getWidth() / scale);
        int sh = Math.round(getHeight() / scale);
        int sx = (bg.getWidth() - sw) / 2;
        int sy = (bg.getHeight() - sh) / 2;
        src.set(sx, sy, sx + sw, sy + sh);
        dst.set(0, 0, getWidth(), getHeight());
        canvas.drawBitmap(bg, src, dst, plain);
        canvas.drawColor(0x94070609); // the TV's veil (SketchReceiver), so the phone shows what the TV will
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(BACKGROUND);
        drawBackdrop(canvas);
        int layer = canvas.saveLayer(0, 0, getWidth(), getHeight(), null);
        for (DrawStroke s : strokes) drawStroke(canvas, s);
        canvas.restoreToCount(layer);
    }

    private void drawStroke(Canvas canvas, DrawStroke s) {
        float px = s.width / (float) DrawStroke.UNITS * getWidth();
        paint.setXfermode(s.erase ? new PorterDuffXfermode(PorterDuff.Mode.CLEAR) : null);
        paint.setColor(s.erase ? Color.TRANSPARENT : s.color);
        if (s.points() == 1) {
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(pxX(s.x(0)), pxY(s.y(0)), px / 2f, paint);
            return;
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(px);
        Path p = paths.get(s);
        if (p != null) canvas.drawPath(p, paint);
    }

    private float pxX(int units) {
        return units / (float) DrawStroke.UNITS * getWidth();
    }

    private float pxY(int units) {
        return units / (float) DrawStroke.UNITS * getHeight();
    }

    /** A smooth path through the points: curves between midpoints. */
    private Path build(DrawStroke s, boolean finished) {
        Path p = new Path();
        for (int i = 0; i < s.points(); i++) extend(p, s, i);
        if (finished && s.points() > 1) p.lineTo(pxX(s.x(s.points() - 1)), pxY(s.y(s.points() - 1)));
        return p;
    }

    private void extend(Path p, DrawStroke s, int i) {
        float x = pxX(s.x(i));
        float y = pxY(s.y(i));
        if (i == 0) {
            p.moveTo(x, y);
            return;
        }
        float px = pxX(s.x(i - 1));
        float py = pxY(s.y(i - 1));
        p.quadTo(px, py, (px + x) / 2f, (py + y) / 2f);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // The page scrolls; drawing must not.
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                begin(e.getX(), e.getY());
                return true;
            case MotionEvent.ACTION_MOVE:
                for (int h = 0; h < e.getHistorySize(); h++) move(e.getHistoricalX(h), e.getHistoricalY(h));
                move(e.getX(), e.getY());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                end(e.getX(), e.getY());
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    private int unitX(float x) {
        return clamp(Math.round(x / Math.max(1, getWidth()) * DrawStroke.UNITS), 0, DrawStroke.UNITS);
    }

    private int unitY(float y) {
        return clamp(Math.round(y / Math.max(1, getHeight()) * DrawStroke.UNITS), 0, DrawStroke.UNITS);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void begin(float x, float y) {
        active = new DrawStroke(nextId++, color, width, erase);
        smoother = new DrawStroke.Smoother();
        strokes.add(active);
        int[] first = smoother.accept(unitX(x), unitY(y));
        active.add(first[0], first[1]);
        paths.put(active, build(active, false));
        if (listener != null) listener.onStrokeStart(active);
        invalidate();
    }

    private void move(float x, float y) {
        if (active == null) return;
        int[] p = smoother.accept(unitX(x), unitY(y));
        if (p == null) return;
        active.add(p[0], p[1]);
        Path path = paths.get(active);
        if (path != null) extend(path, active, active.points() - 1);
        invalidate();
    }

    private void end(float x, float y) {
        if (active == null) return;
        int[] last = smoother.finish(unitX(x), unitY(y));
        if (last != null) active.add(last[0], last[1]);
        paths.put(active, build(active, true));
        DrawStroke done = active;
        active = null;
        smoother = null;
        invalidate();
        if (listener != null) listener.onStrokeEnd(done);
    }
}
