package app.kynthos.home;

import android.content.Context;
import android.content.pm.PackageManager;
import android.view.View;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * The touch gamepad and on-screen keys of the stream (round-9-stream-tools.html, part 2): this
 * game's saved layout and settings, the live overlay, and what the More screen switches. Only
 * created on a phone; a TV has no touch.
 */
public final class TouchTools {
    private final StreamHost host;
    private final TouchOutput output;
    private final TouchOverlay overlay;
    private final StreamStyle st;
    private final String gameKey;

    private final TouchDeviceWatch watch;
    private List<TouchAutoHide.Device> devices = new ArrayList<>();
    private StreamTools tools;
    private TouchEditor editor;
    private TouchLayout layout;

    TouchTools(StreamHost host, StreamStyle st) {
        this.host = host;
        this.st = st;
        this.gameKey = host.gameKey();
        this.layout = TouchStore.load(host.activity(), gameKey);
        this.output = new TouchOutput(host);
        this.overlay = new TouchOverlay(host, st, output, layout, this::showAllKeys);
        this.watch = new TouchDeviceWatch(host.activity(), list -> {
            devices = list;
            applyAutoHide();
        });
    }

    /**
     * Whether this game's touch gamepad is switched on, read before the stream connects so the
     * host is told a controller is present (a gamepad cannot be added after the start).
     */
    public static boolean padWantedAtStart(Context c, String gameKey) {
        return !KynthosTv.isTv(c) && c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
                && TouchStore.load(c, gameKey).settings.padOn;
    }

    /** Adds the overlay under the panel and tells the host which controls are live. */
    void attach(StreamTools tools) {
        this.tools = tools;
        tools.addUnderlay(overlay.view(), new FrameLayout.LayoutParams(-1, -1));
        overlay.apply(layout);
        syncHost();
        watch.start();
    }

    /** Each layer hides by its own switches: a controller hides the gamepad, and the keys stay unless asked. */
    private void applyAutoHide() {
        for (TouchElement.Layer layer : TouchElement.Layer.values()) {
            overlay.setSuppressed(layer, TouchAutoHide.shouldHide(devices, layout.settings.hidesWithController(layer),
                    layout.settings.hidesWithKeyboardMouse(layer)));
        }
    }

    // ------------------------------------------------------------------ settings

    boolean isOn(TouchElement.Layer layer) {
        return layout.settings.isOn(layer);
    }

    void setOn(TouchElement.Layer layer, boolean on) {
        commit(layout.withSettings(layout.settings.withOn(layer, on)));
    }

    TouchSettings settings() {
        return layout.settings;
    }

    void change(TouchSettings next) {
        commit(layout.withSettings(next));
    }

    /** One set of keys for every game, or this game's own again. */
    void keepKeysEverywhere(boolean on) {
        TouchStore.setKeysEverywhere(host.activity(), on, layout);
        commit(TouchStore.load(host.activity(), gameKey));
    }

    // ------------------------------------------------------------------ every key, pressed once

    private View keyList;

    /** The list of all keys: a tap presses that key once on the PC, without putting it on the screen. */
    void showAllKeys() {
        if (keyList != null || editor != null || tools == null) return;
        keyList = new TouchKeyPicker(host.activity(), st, TouchKeyPicker.Mode.PRESS_ONCE, new ArrayList<>(), new TouchKeyPicker.Listener() {
            @Override
            public void onKey(TouchKeys.Choice key) {
                pressOnce(key);
            }

            @Override
            public void onCombo(List<TouchKeys.Choice> keys) {
            }

            @Override
            public void onClose() {
                closeAllKeys();
            }
        }).view();
        tools.layers().addView(keyList, new FrameLayout.LayoutParams(-1, -1));
    }

    private void pressOnce(TouchKeys.Choice key) {
        if (key.kind == TouchElement.Kind.KEY) {
            host.sendKeys(new short[]{(short) key.code});
        } else if (key.kind == TouchElement.Kind.WHEEL) {
            host.sendMouseScroll(key.code);
        } else {
            output.mouse(key.code, true);
            keyList.postDelayed(() -> output.mouse(key.code, false), 60);
        }
    }

    boolean isKeyListOpen() {
        return keyList != null;
    }

    void closeAllKeys() {
        if (keyList == null) return;
        tools.layers().removeView(keyList);
        keyList = null;
        host.restoreStreamFocus();
    }

    /** Saves {@code next}, draws it and tells the host. A failed save keeps it for this stream only. */
    private void commit(TouchLayout next) {
        layout = next;
        TouchStore.save(host.activity(), gameKey, next);
        overlay.apply(next);
        syncHost();
        applyAutoHide();
    }

    /** The host announces a gamepad and lets go of the stream engine's own controls while this game's are on. */
    private void syncHost() {
        host.setTouchPadActive(layout.settings.padOn);
        if (layout.settings.padOn) host.hideBuiltInGamepad();
        if (layout.settings.keysOn) host.hideBuiltInKeys();
    }

    // ------------------------------------------------------------------ editor

    boolean isEditing() {
        return editor != null;
    }

    /** Opens the editor of one layer over the stream; the live controls step aside until it closes. */
    void openEditor(TouchElement.Layer layer) {
        closeAllKeys();
        if (editor != null || tools == null || overlay.width() <= 0) return;
        overlay.setEditing(true);
        editor = new TouchEditor(host.activity(), st, host.gameName(), layout, overlay.orientation(), layer, this::finishEditing);
        tools.layers().addView(editor.view(), new FrameLayout.LayoutParams(-1, -1));
    }

    /** Back or Done: keep what was arranged. */
    void closeEditor() {
        if (editor != null) editor.done();
    }

    private void finishEditing(TouchLayout result) {
        if (editor == null) return;
        tools.layers().removeView(editor.view());
        editor = null;
        overlay.setEditing(false);
        commit(result);
        host.restoreStreamFocus();
    }

    // ------------------------------------------------------------------ lifecycle

    /** The stream window lost the screen: let go of everything held. */
    void onPause() {
        overlay.releaseAll();
    }

    void onEnd() {
        watch.stop();
        closeAllKeys();
        if (editor != null) {
            tools.layers().removeView(editor.view());
            editor = null;
        }
        output.end();
    }
}
