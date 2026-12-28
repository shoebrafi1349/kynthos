package app.kynthos.home;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One pen or eraser stroke of the drawing board, and the pure logic that turns strokes into the small
 * batches the PC accepts (board.stroke: JSON up to 2 KB, 30 batches a second). No Android here so it can
 * be tested.
 *
 * Points are kept as whole numbers in 1/10000 of the canvas width (x) and of the canvas height (y), the pen
 * width in 1/10000 of the canvas width. A batch is the TV's format (see TvEventsLogic):
 * {"s":id,"c":"#RRGGBB","w":0.009,"e":false,"p":[x,y,x,y,...]} with x, y and w as fractions 0 to 1. The same
 * "s" continues one line across batches. Every batch after a stroke's first begins with the last point of
 * the one before, so the pieces join.
 */
final class DrawStroke {
    static final String KIND = TvEvent.BOARD_STROKE;
    /** The canvas width in coordinate units. */
    static final int UNITS = 10_000;
    /** A batch is kept under this many bytes (the PC allows 2048). */
    static final int MAX_BYTES = 2_000;
    /** Points closer than this to the last kept one are dropped. */
    static final int MIN_STEP = 25;
    static final int MIN_WIDTH = 40;
    static final int MAX_WIDTH = 400;
    private static final float SMOOTHING = 0.55f;

    final int id;
    final int color;
    final int width;
    final boolean erase;
    private int[] coords = new int[32];
    private int count;

    DrawStroke(int id, int color, int width, boolean erase) {
        this.id = id;
        this.color = color;
        this.width = Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, width));
        this.erase = erase;
    }

    void add(int x, int y) {
        if (count + 2 > coords.length) coords = java.util.Arrays.copyOf(coords, coords.length * 2);
        coords[count++] = x;
        coords[count++] = y;
    }

    int points() {
        return count / 2;
    }

    int x(int i) {
        return coords[i * 2];
    }

    int y(int i) {
        return coords[i * 2 + 1];
    }

    /** Evens out a shaky finger and drops points that barely moved. */
    static final class Smoother {
        private float sx;
        private float sy;
        private boolean started;
        private int lastX;
        private int lastY;

        /** The point to keep for this raw touch point, or null to skip it. */
        int[] accept(int x, int y) {
            if (!started) {
                started = true;
                sx = x;
                sy = y;
                lastX = x;
                lastY = y;
                return new int[]{x, y};
            }
            sx += (x - sx) * SMOOTHING;
            sy += (y - sy) * SMOOTHING;
            int ix = Math.round(sx);
            int iy = Math.round(sy);
            if (distanceSquared(ix, iy, lastX, lastY) < (long) MIN_STEP * MIN_STEP) return null;
            lastX = ix;
            lastY = iy;
            return new int[]{ix, iy};
        }

        /** The exact place the finger lifted, or null when the stroke already ends there. */
        int[] finish(int x, int y) {
            if (!started || (x == lastX && y == lastY)) return null;
            lastX = x;
            lastY = y;
            return new int[]{x, y};
        }
    }

    private static long distanceSquared(int ax, int ay, int bx, int by) {
        long dx = ax - bx;
        long dy = ay - by;
        return dx * dx + dy * dy;
    }

    /** Hands out a stroke's points in batches that fit the PC's size limit. */
    static final class Batcher {
        private final DrawStroke stroke;
        /** Points already placed in a batch. */
        private int sent;

        Batcher(DrawStroke stroke) {
            this.stroke = stroke;
        }

        boolean hasPending() {
            return sent < stroke.points();
        }

        /** The next batch as JSON, or null when everything has been handed out. */
        String next() {
            if (!hasPending()) return null;
            int from = sent > 0 ? sent - 1 : 0;
            StringBuilder sb = new StringBuilder(MAX_BYTES);
            sb.append(String.format(Locale.US, "{\"s\":%d,\"c\":\"#%06X\",\"w\":%s,\"e\":%s,\"p\":[",
                    stroke.id, stroke.color & 0xFFFFFF, fraction(stroke.width), stroke.erase));
            int i = from;
            for (; i < stroke.points(); i++) {
                String pair = fraction(stroke.x(i)) + "," + fraction(stroke.y(i));
                int need = pair.length() + (i > from ? 1 : 0);
                // Leave room for the closing "]}"; always take at least one new point.
                if (sb.length() + need + 2 > MAX_BYTES && i > sent) break;
                if (i > from) sb.append(',');
                sb.append(pair);
            }
            sent = i;
            return sb.append("]}").toString();
        }
    }

    /** Units (0 to 10000) as a fraction of the canvas with four decimals: 500 becomes "0.0500". */
    static String fraction(int units) {
        int u = Math.max(0, Math.min(UNITS, units));
        return u == UNITS ? "1" : u == 0 ? "0" : String.format(Locale.US, "0.%04d", u);
    }

    /** Every batch of a finished stroke, for sending a drawing again. */
    static List<String> allBatches(DrawStroke stroke) {
        List<String> out = new ArrayList<>();
        Batcher b = new Batcher(stroke);
        String next;
        while ((next = b.next()) != null) out.add(next);
        return out;
    }
}
