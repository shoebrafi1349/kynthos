package app.kynthos.home;

import android.app.Activity;
import android.content.res.Configuration;
import android.view.ViewGroup;
import android.widget.LinearLayout;

/**
 * Round 131: the parts of a tab under each other, or in two columns beside the side rail on a wide screen. It follows
 * a turn of the phone by itself.
 */
final class WideColumns extends LinearLayout {
    final LinearLayout first;
    final LinearLayout second;

    WideColumns(Activity a) {
        super(a);
        first = column(a);
        second = column(a);
        arrange();
    }

    private LinearLayout column(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(VERTICAL);
        addView(l);
        return l;
    }

    private void arrange() {
        boolean wide = NavBar.isRail(getContext());
        setOrientation(wide ? HORIZONTAL : VERTICAL);
        LayoutParams one = wide ? new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) : KynthosUi.matchWidth();
        LayoutParams two = wide ? new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) : KynthosUi.matchWidth();
        if (wide) two.setMarginStart(KynthosUi.dp(getContext(), 20));
        first.setLayoutParams(one);
        second.setLayoutParams(two);
    }

    @Override
    protected void onConfigurationChanged(Configuration now) {
        super.onConfigurationChanged(now);
        arrange();
    }
}
