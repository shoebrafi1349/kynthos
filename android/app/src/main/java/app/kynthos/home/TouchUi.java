package app.kynthos.home;

import android.content.Context;
import android.view.Gravity;
import android.widget.TextView;

import java.util.Locale;

/** The small controls the touch editor and the macro editor share: key chips, buttons and section titles. */
final class TouchUi {
    private final Context context;
    private final StreamStyle st;

    TouchUi(Context context, StreamStyle st) {
        this.context = context;
        this.st = st;
    }

    Context context() {
        return context;
    }

    StreamStyle style() {
        return st;
    }

    /** A key chip, as on the More screen's Send keys list. */
    TextView chip(String label, Runnable click) {
        return chip(label, false, click);
    }

    TextView chip(String label, boolean on, Runnable click) {
        TextView t = st.text(label, 1.1f, on ? st.shine : st.text, KynthosUi.Weight.MONO);
        t.setPadding(st.cq(0.8f), st.cq(0.45f), st.cq(0.8f), st.cq(0.45f));
        st.button(t, st.round(on ? st.accentDim : st.surface2, on ? st.accent : st.border, 0.7f), 0.7f, click);
        t.setContentDescription("add-" + label);
        return t;
    }

    TextView button(String label, int fill, int stroke, Runnable click) {
        TextView t = st.text(label, 1.2f, st.text, KynthosUi.Weight.MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setPadding(st.cq(0.8f), st.cq(0.7f), st.cq(0.8f), st.cq(0.7f));
        st.button(t, st.round(fill, stroke, 1f), 1f, click);
        t.setContentDescription("btn-" + label);
        return t;
    }

    TextView eyebrow(String s) {
        TextView t = st.text(st.tv ? s : s.toUpperCase(Locale.US), 1.05f, st.muted, KynthosUi.Weight.MONO);
        if (!st.tv) t.setLetterSpacing(0.1f);
        return t;
    }
}
