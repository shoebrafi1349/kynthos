package app.kynthos.home;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** Children laid out left to right, wrapping to a new line: the Send keys chips. */
final class StreamFlow extends ViewGroup {
    private final int gap;

    StreamFlow(Context c, int gap) {
        super(c);
        this.gap = gap;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int maxW = MeasureSpec.getSize(widthSpec);
        int x = 0;
        int y = 0;
        int lineH = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            v.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
            int w = v.getMeasuredWidth();
            if (x > 0 && x + w > maxW) {
                x = 0;
                y += lineH + gap;
                lineH = 0;
            }
            x += w + gap;
            lineH = Math.max(lineH, v.getMeasuredHeight());
        }
        setMeasuredDimension(maxW, y + lineH);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int maxW = r - l;
        int x = 0;
        int y = 0;
        int lineH = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            int w = v.getMeasuredWidth();
            int h = v.getMeasuredHeight();
            if (x > 0 && x + w > maxW) {
                x = 0;
                y += lineH + gap;
                lineH = 0;
            }
            v.layout(x, y, x + w, y + h);
            x += w + gap;
            lineH = Math.max(lineH, h);
        }
    }
}
