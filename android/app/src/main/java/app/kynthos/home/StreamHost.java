package app.kynthos.home;

import android.app.Activity;
import android.widget.FrameLayout;

import java.util.List;

/**
 * What the in-stream tools need from the stream activity (Game), so the fit package does not reach
 * into Game's fields. Game's adapter (app.kynthos.stream.GameHost) implements it with Game's own
 * methods, the same ones the old game menu called.
 */
public interface StreamHost {
    /** A labelled action, such as a controller's own menu option. */
    final class Option {
        public final String label;
        public final Runnable run;

        public Option(String label, Runnable run) {
            this.label = label;
            this.run = run;
        }
    }

    Activity activity();

    /** The stream window's root: the layer the tools draw into, above the video. */
    FrameLayout overlayRoot();

    /** Gives the keyboard and controller focus back to the stream. */
    void restoreStreamFocus();

    String gameName();

    // ---- Session ----
    void disconnect();

    void quit();

    /** Leaves the stream and starts it again, so a new quality step takes effect. */
    void reconnect();

    float targetFps();

    // ---- Capabilities ----
    boolean canRotate();

    boolean canChangeMouseMode();

    boolean canToggleTouchGamepad();

    boolean hasTouchscreen();

    // ---- Panel actions (the old menu's items) ----
    void toggleKeyboard();

    void toggleFullKeyboard();

    void sendClipboard();

    void fetchClipboard();

    /** The host's configured server commands (Apollo/Vibepollo send-commands); may be empty. */
    List<String> serverCommands();

    void runServerCommand(int index);

    boolean isPanZoom();

    void togglePanZoom();

    void rotate();

    void flipLandscape();

    void togglePortrait();

    void sendKeys(short[] keys);

    void selectMouseMode();

    int mouseMode();

    int cycleMouseMode();

    String mouseModeName();

    String mouseModeDescription();

    boolean touchSensitivityOn();

    void toggleTouchSensitivity();

    boolean textOverlayOn();

    void toggleTextOverlay();

    void toggleFloatingButton();

    // ---- Touch controls (the touch gamepad and on-screen keys draw into the stream) ----

    /** A stable id of the game being streamed (the host's app id), the key of its saved touch layout. */
    String gameKey();

    /** Sends the touch gamepad's whole state as controller 1. Sticks are -32767..32767, y up. */
    void reportPad(int buttons, short leftX, short leftY, short rightX, short rightY, byte leftTrigger, byte rightTrigger);

    /** One PC key (a Windows virtual key) going down or up. Modifiers held earlier apply to later keys. */
    void sendKeyDown(short vk);

    void sendKeyUp(short vk);

    /** A mouse button (MouseButtonPacket.BUTTON_*) going down or up. */
    void sendMouseButton(int button, boolean down);

    /** Wheel clicks, positive up. */
    void sendMouseScroll(int clicks);

    /** Whether this game's touch gamepad is on, so the host counts a controller as present. */
    void setTouchPadActive(boolean active);

    /** the stream engine's own on-screen gamepad and keys step aside while the Kynthos ones are on. */
    void hideBuiltInGamepad();

    void hideBuiltInKeys();

    /** False when the person turned off the built-in Send special keys (a the stream engine setting). */
    boolean defaultKeysEnabled();

    /** Custom shortcuts the person imported (the old Send special keys list's second half). */
    List<StreamKeys.Combo> importedCombos();

    /** Whether the the stream engine stats should be measured (the pill or Auto quality needs them). */
    void setStatsWanted(boolean wanted);
}
