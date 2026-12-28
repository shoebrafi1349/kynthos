package app.kynthos.home;

import android.view.View;
import android.widget.FrameLayout;

import java.util.List;

/**
 * The live touch gamepad and on-screen keys: one transparent layer holding a TouchControl for
 * every control of each layer that is switched on. It rebuilds itself when the layout, the
 * settings or the screen's shape change, and hides (letting go of every input) while a physical
 * controller is connected or the editor is open.
 */
final class TouchOverlay {
    private final StreamHost host;
    private final StreamStyle st;
    private final TouchOutput output;
    private final TouchPaint painter;
    private final FrameLayout root;

    private TouchLayout layout;
    private final Runnable onAllKeys;
    /** One box per layer, so a controller can hide the gamepad and leave the keys. */
    private final FrameLayout padBox;
    private final FrameLayout keysBox;
    private boolean padSuppressed;
    private boolean keysSuppressed;
    private boolean editing;
    private int builtW;
    private int builtH;

    TouchOverlay(StreamHost host, StreamStyle st, TouchOutput output, TouchLayout layout, Runnable onAllKeys) {
        this.onAllKeys = onAllKeys;
        this.host = host;
        this.st = st;
        this.output = output;
        this.layout = layout;
        this.painter = new TouchPaint(st);
        this.root = new FrameLayout(host.activity());
        root.setClipChildren(false);
        root.setClickable(false);
        root.setFocusable(false);
        padBox = new FrameLayout(host.activity());
        keysBox = new FrameLayout(host.activity());
        for (FrameLayout box : new FrameLayout[]{padBox, keysBox}) {
            box.setClipChildren(false);
            root.addView(box, new FrameLayout.LayoutParams(-1, -1));
        }
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != builtW || b - t != builtH) root.post(this::rebuild);
        });
    }

    View view() {
        return root;
    }

    int width() {
        return root.getWidth();
    }

    int height() {
        return root.getHeight();
    }

    TouchLayout.Orientation orientation() {
        return TouchLayout.Orientation.of(root.getWidth(), root.getHeight());
    }

    void apply(TouchLayout next) {
        layout = next;
        rebuild();
    }

    /** Hides one layer while a physical controller, keyboard or mouse is connected (TouchAutoHide decides). */
    void setSuppressed(TouchElement.Layer layer, boolean on) {
        boolean pad = layer == TouchElement.Layer.GAMEPAD;
        if ((pad ? padSuppressed : keysSuppressed) == on) return;
        if (pad) padSuppressed = on;
        else keysSuppressed = on;
        refreshVisibility();
    }

    /** The editor draws the controls itself while it is open. */
    void setEditing(boolean on) {
        editing = on;
        refreshVisibility();
    }

    boolean isShowing() {
        return padBox.getVisibility() == View.VISIBLE || keysBox.getVisibility() == View.VISIBLE;
    }

    private void refreshVisibility() {
        show(padBox, !padSuppressed && !editing);
        show(keysBox, !keysSuppressed && !editing);
    }

    /** Hiding a layer lets go of what its controls hold, and only of that. */
    private static void show(FrameLayout box, boolean on) {
        if (!on) letGo(box);
        box.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private static void letGo(FrameLayout box) {
        for (int i = 0; i < box.getChildCount(); i++) {
            if (box.getChildAt(i) instanceof TouchControl) ((TouchControl) box.getChildAt(i)).letGo();
        }
    }

    void releaseAll() {
        letGo(padBox);
        letGo(keysBox);
        output.releaseAll();
    }

    private void rebuild() {
        int w = root.getWidth();
        int h = root.getHeight();
        releaseAll();
        padBox.removeAllViews();
        keysBox.removeAllViews();
        builtW = w;
        builtH = h;
        if (w <= 0 || h <= 0) return;
        TouchLayout.Orientation o = TouchLayout.Orientation.of(w, h);
        List<TouchElement> all = layout.elements(o);
        for (TouchElement.Layer layer : TouchElement.Layer.values()) {
            if (!layout.settings.isOn(layer)) continue;
            TouchSettings.Style style = layout.settings.style(layer);
            TouchSkin.Palette palette = style.skin.palette(st);
            if (layer == TouchElement.Layer.KEYS) addAllKeysButton(w, h, style);
            for (TouchElement e : all) {
                if (e.layer == layer) addControl(e, style, palette, w, h);
            }
        }
    }

    /** The small keyboard button beside the keys: every other key, pressed once. */
    private void addAllKeysButton(int w, int h, TouchSettings.Style style) {
        boolean land = w >= h;
        float cx = layout.settings.padOn ? (land ? 0.43f : 0.08f) : land ? 0.045f : 0.08f;
        float cy = layout.settings.padOn ? (land ? 0.11f : 0.27f) : land ? 0.20f : 0.32f;
        int size = KynthosUi.dp(host.activity(), 46);
        android.widget.TextView b = new android.widget.TextView(host.activity());
        b.setText("⌨");
        b.setTextSize(20);
        b.setTextColor(KynthosUi.TEXT);
        b.setGravity(android.view.Gravity.CENTER);
        b.setBackground(KynthosUi.rounded(android.graphics.Color.argb(200, 12, 13, 20), android.graphics.Color.argb(110, 255, 255, 255), 12,
                host.activity()));
        b.setAlpha(style.opacity / 100f);
        b.setContentDescription("All keys");
        b.setOnClickListener(v -> onAllKeys.run());
        b.setFocusable(false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        lp.leftMargin = Math.max(0, Math.round(cx * w - size / 2f));
        lp.topMargin = Math.max(0, Math.round(cy * h - size / 2f));
        keysBox.addView(b, lp);
    }

    private void addControl(TouchElement e, TouchSettings.Style style, TouchSkin.Palette palette, int w, int h) {
        TouchGeometry.Box box = TouchGeometry.box(e, w, h, style.scale);
        TouchControl c = new TouchControl(host.activity(), e, output, painter, palette, layout.settings.vibrates(e.layer),
                layout.settings.stickClick);
        c.setAlpha(style.opacity / 100f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(box.width, box.height);
        lp.leftMargin = box.left;
        lp.topMargin = box.top;
        (e.layer == TouchElement.Layer.GAMEPAD ? padBox : keysBox).addView(c, lp);
    }
}
