package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import app.kynthos.home.StreamRoute.Link;
import app.kynthos.home.StreamRoute.Node;
import app.kynthos.home.StreamRoute.State;

/**
 * Draws the route of Connection details (round 80): a round picture and a name for each hop, and between them a
 * link with its name above it. Wired links are solid, wireless ones dashed. The slowest link wears a "slowest"
 * tag, and a lost stream puts a cross on the first link.
 */
final class StreamRouteView extends View {
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint circleLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tag = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final int okColor;
    private final int warnColor;
    private final int badColor;

    private StreamRoute route;
    private State state = State.GREAT;

    StreamRouteView(Context c, int ok, int warn, int bad) {
        super(c);
        okColor = ok;
        warnColor = warn;
        badColor = bad;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeWidth(dp(3));
        circle.setColor(android.graphics.Color.argb(26, 255, 255, 255));
        circleLine.setStyle(Paint.Style.STROKE);
        circleLine.setStrokeWidth(dp(1));
        circleLine.setColor(KynthosUi.BORDER);
        icon.setStyle(Paint.Style.STROKE);
        icon.setStrokeWidth(dp(1.6f));
        icon.setStrokeCap(Paint.Cap.ROUND);
        icon.setStrokeJoin(Paint.Join.ROUND);
        icon.setColor(KynthosUi.TEXT);
        label.setColor(KynthosUi.MUTED);
        label.setTextAlign(Paint.Align.CENTER);
        label.setTypeface(KynthosUi.font(c, KynthosUi.Weight.REGULAR));
        tag.setTextAlign(Paint.Align.CENTER);
        tag.setTypeface(KynthosUi.font(c, KynthosUi.Weight.MONO));
        tag.setTextSize(dp(8.5f));
    }

    private float dp(float v) {
        return KynthosUi.dp(getContext(), v);
    }

    void set(StreamRoute route, State state) {
        this.route = route;
        this.state = state;
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(resolveSize(0, w), (int) dp(104));
    }

    private int linkColor(int i) {
        if (state == State.LOST) return badColor;
        if (route.tagsSlowest(state) && i == route.slowLink) return state == State.POOR ? badColor : warnColor;
        return okColor;
    }

    @Override
    protected void onDraw(Canvas c) {
        if (route == null) return;
        int n = route.nodes.size();
        float nodeW = dp(58);
        float linkW = (getWidth() - n * nodeW) / Math.max(1, n - 1);
        float cy = dp(44);
        float r = dp(19);
        for (int i = 0; i < n; i++) {
            float cx = i * (nodeW + linkW) + nodeW / 2f;
            c.drawCircle(cx, cy, r, circle);
            c.drawCircle(cx, cy, r, circleLine);
            drawIcon(c, route.nodes.get(i), cx, cy);
            label.setTextSize(dp(10));
            c.drawText(route.nodes.get(i).name, cx, cy + r + dp(15), label);
            if (i < n - 1) drawLink(c, route.links.get(i), i, cx + nodeW / 2f, linkW, cy);
        }
    }

    private void drawLink(Canvas c, Link link, int index, float left, float width, float cy) {
        int color = linkColor(index);
        line.setColor(color);
        line.setPathEffect(link.wired ? null : new DashPathEffect(new float[]{dp(5), dp(5)}, 0));
        c.drawLine(left + dp(2), cy, left + width - dp(2), cy, line);
        // The name sits above the line, shrunk until it fits the gap.
        float size = 9.5f;
        label.setTextSize(dp(size));
        while (size > 7f && label.measureText(link.label) > width - dp(4)) {
            size -= 0.5f;
            label.setTextSize(dp(size));
        }
        c.drawText(link.label, left + width / 2f, cy - dp(9), label);
        float mid = left + width / 2f;
        if (state == State.LOST && index == 0) {
            circle.setColor(android.graphics.Color.BLACK);
            c.drawCircle(mid, cy, dp(9), circle);
            circle.setColor(android.graphics.Color.argb(26, 255, 255, 255));
            icon.setColor(color);
            c.drawLine(mid - dp(3.5f), cy - dp(3.5f), mid + dp(3.5f), cy + dp(3.5f), icon);
            c.drawLine(mid - dp(3.5f), cy + dp(3.5f), mid + dp(3.5f), cy - dp(3.5f), icon);
            icon.setColor(KynthosUi.TEXT);
        }
        if (route.tagsSlowest(state) && index == route.slowLink) {
            float w = tag.measureText("slowest") + dp(14);
            box.set(mid - w / 2f, cy + dp(13), mid + w / 2f, cy + dp(28));
            tag.setColor(StreamStyle.withAlpha(color, 56));
            tag.setStyle(Paint.Style.FILL);
            c.drawRoundRect(box, dp(8), dp(8), tag);
            tag.setColor(color);
            c.drawText("slowest", mid, cy + dp(24), tag);
        }
    }

    /** A simple line picture for each kind of hop, drawn in a 24 by 24 box centred on (cx, cy). */
    private void drawIcon(Canvas c, Node node, float cx, float cy) {
        float u = dp(19) / 12f * 0.5f;
        float x = cx - 12 * u;
        float y = cy - 12 * u;
        icon.setColor(KynthosUi.TEXT);
        switch (node.kind) {
            case PHONE:
                box.set(x + 7 * u, y + 3 * u, x + 17 * u, y + 21 * u);
                c.drawRoundRect(box, 2.5f * u, 2.5f * u, icon);
                c.drawLine(x + 11 * u, y + 18 * u, x + 13 * u, y + 18 * u, icon);
                break;
            case ACCESS_POINT:
                box.set(x + 3 * u, y + 13 * u, x + 21 * u, y + 20 * u);
                c.drawRoundRect(box, 2 * u, 2 * u, icon);
                c.drawLine(x + 7 * u, y + 13 * u, x + 7 * u, y + 5 * u, icon);
                c.drawLine(x + 17 * u, y + 13 * u, x + 17 * u, y + 5 * u, icon);
                c.drawLine(x + 7 * u, y + 16.5f * u, x + 7.1f * u, y + 16.5f * u, icon);
                break;
            case INTERNET:
                c.drawCircle(cx, cy, 8 * u, icon);
                box.set(cx - 3.5f * u, cy - 8 * u, cx + 3.5f * u, cy + 8 * u);
                c.drawOval(box, icon);
                c.drawLine(cx - 8 * u, cy, cx + 8 * u, cy, icon);
                break;
            default:
                box.set(x + 5 * u, y + 5 * u, x + 19 * u, y + 15 * u);
                c.drawRoundRect(box, 1.5f * u, 1.5f * u, icon);
                c.drawLine(x + 2 * u, y + 19 * u, x + 22 * u, y + 19 * u, icon);
                break;
        }
    }

}
