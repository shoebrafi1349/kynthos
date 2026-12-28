package app.kynthos.home;

import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.ArrayList;
import java.util.List;

/**
 * The PC key strip (round-9-stream-tools.html, frame 4): a row of PC keys (Esc, Tab, Ctrl, Alt,
 * Shift, Win and a few F-keys) that sits right above the phone's soft keyboard whenever it is up.
 * Ctrl, Alt, Shift and Win light up when tapped and join the next key; a long press sends the
 * modifier alone (Win alone opens the Start menu). The keys never take focus, so the keyboard
 * stays open. Phone only: a TV has no touch to reach it.
 */
final class KeyStrip {
    private static final long LONG_PRESS_MS = 450;
    private static final float KEYBOARD_MIN_SHARE = 0.15f;

    private final StreamHost host;
    private final StreamStyle st;
    private final FrameLayout bar;
    private final LinearLayout keys;
    private final List<StreamKeys.StripKey> latched = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ViewTreeObserver.OnGlobalLayoutListener layoutListener = this::onLayout;
    private boolean attached;

    KeyStrip(StreamHost host, StreamStyle st) {
        this.host = host;
        this.st = st;
        bar = new FrameLayout(host.activity());
        bar.setBackgroundColor(0xFF0D0B10);
        bar.setVisibility(View.GONE);
        bar.setFocusable(false);
        View line = new View(host.activity());
        line.setBackgroundColor(st.border);
        bar.addView(line, new FrameLayout.LayoutParams(-1, 1, Gravity.TOP));

        HorizontalScrollView scroller = new HorizontalScrollView(host.activity());
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setFocusable(false);
        keys = new LinearLayout(host.activity());
        keys.setGravity(Gravity.CENTER_VERTICAL);
        keys.setPadding(st.cq(1.4f), st.cq(0.9f), st.cq(1.4f), st.cq(0.9f));
        scroller.addView(keys, new FrameLayout.LayoutParams(-2, -2));
        bar.addView(scroller, new FrameLayout.LayoutParams(-1, -2));
        build();
    }

    void attach() {
        if (attached) return;
        attached = true;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        host.overlayRoot().addView(bar, lp);
        ViewCompat.setElevation(bar, StreamStyle.LAYER_ELEVATION);
        host.activity().getWindow().getDecorView().getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
    }

    void detach() {
        if (!attached) return;
        attached = false;
        handler.removeCallbacksAndMessages(null);
        host.activity().getWindow().getDecorView().getViewTreeObserver().removeOnGlobalLayoutListener(layoutListener);
        host.overlayRoot().removeView(bar);
    }

    private void onLayout() {
        View decor = host.activity().getWindow().getDecorView();
        Rect frame = new Rect();
        decor.getWindowVisibleDisplayFrame(frame);
        int screenH = decor.getRootView().getHeight();
        int covered = Math.max(0, screenH - frame.bottom);
        boolean byRect = screenH > 0 && covered > screenH * KEYBOARD_MIN_SHARE;
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(decor);
        boolean byInsets = insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
        boolean visible = byRect || byInsets;
        bar.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) {
            latched.clear();
            paint();
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) bar.getLayoutParams();
        int margin = byRect ? covered : 0;
        if (lp != null && lp.bottomMargin != margin) {
            lp.bottomMargin = margin;
            bar.setLayoutParams(lp);
        }
    }

    private void build() {
        for (StreamKeys.StripKey k : StreamKeys.strip()) {
            TextView chip = st.text(k.label, 1.2f, st.text, KynthosUi.Weight.MONO);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(st.cq(1f), st.cq(0.55f), st.cq(1f), st.cq(0.55f));
            chip.setTag(k);
            chip.setFocusable(false);
            chip.setOnTouchListener(new KeyTouch(k));
            LinearLayout.LayoutParams lp = StreamStyle.wrap();
            lp.setMarginEnd(st.cq(0.6f));
            keys.addView(chip, lp);
        }
        TextView tag = st.text("types into the PC", 1.1f, st.muted, KynthosUi.Weight.MONO);
        keys.addView(tag, StreamStyle.wrap());
        paint();
    }

    private void paint() {
        for (int i = 0; i < keys.getChildCount(); i++) {
            View v = keys.getChildAt(i);
            if (!(v.getTag() instanceof StreamKeys.StripKey)) continue;
            StreamKeys.StripKey k = (StreamKeys.StripKey) v.getTag();
            boolean hot = latched.contains(k);
            ((TextView) v).setTextColor(hot ? st.shine : st.text);
            v.setBackground(st.round(hot ? st.accentDim : st.surface2, hot ? StreamStyle.withAlpha(st.accent, 90) : st.border, 0.7f));
        }
    }

    /** A tap sends (or latches a modifier); a long press on a modifier sends it alone. */
    private final class KeyTouch implements View.OnTouchListener {
        private final StreamKeys.StripKey key;
        private boolean longPressed;

        KeyTouch(StreamKeys.StripKey key) {
            this.key = key;
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    longPressed = false;
                    if (key.isModifier) {
                        handler.postDelayed(() -> {
                            longPressed = true;
                            latched.remove(key);
                            paint();
                            host.sendKeys(new short[]{key.vk});
                        }, LONG_PRESS_MS);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    handler.removeCallbacksAndMessages(null);
                    if (!longPressed) tapped(key);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacksAndMessages(null);
                    return true;
                default:
                    return true;
            }
        }
    }

    private void tapped(StreamKeys.StripKey key) {
        if (key.isModifier) {
            if (!latched.remove(key)) latched.add(key);
            paint();
            return;
        }
        host.sendKeys(StreamKeys.resolve(latched, key));
        latched.clear();
        paint();
    }
}
