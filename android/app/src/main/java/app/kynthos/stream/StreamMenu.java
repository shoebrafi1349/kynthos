package app.kynthos.stream;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.FrameLayout;
import android.widget.Toast;

import app.kynthos.stream.binding.input.GameInputDevice;
import app.kynthos.home.MouseModeLogic;
import app.kynthos.home.StreamHost;
import app.kynthos.home.StreamKeys;
import app.kynthos.home.StreamStats;
import app.kynthos.home.StreamTools;
import app.kynthos.stream.preferences.PreferenceConfiguration;
import app.kynthos.stream.utils.KeyConfigHelper;
import app.kynthos.stream.utils.KeyMapper;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Game's side of the Kynthos in-stream tools. It is the quick panel in place of the old game menu
 * (Game.GameMenuCallbacks: the panel opens wherever the old menu did) and it lets the fit package
 * drive the stream (StreamHost) with the same Game methods the old menu called.
 */
public final class StreamMenu implements Game.GameMenuCallbacks, StreamHost {
    private static final long RECONNECT_DELAY_MS = 1200;

    private final Game game;
    private final StreamTools tools;
    private final PreferenceConfiguration prefs;

    StreamMenu(Game game, PreferenceConfiguration prefs) {
        this.game = game;
        this.prefs = prefs;
        this.tools = new StreamTools(this);
    }

    StreamTools tools() {
        return tools;
    }

    // ---- Game.GameMenuCallbacks: where the old menu opened, the panel opens ----

    @Override
    public void showMenu(GameInputDevice device) {
        List<Option> options = new ArrayList<>();
        if (device != null) {
            for (GameMenu.MenuOption o : device.getGameMenuOptions()) {
                if (o.getRunnable() != null) options.add(new Option(o.getLabel(), o.getRunnable()));
            }
        }
        tools.openPanel(options, device != null);
    }

    @Override
    public void hideMenu() {
        tools.closePanel();
    }

    @Override
    public boolean isMenuOpen() {
        return tools.isPanelOpen();
    }

    // ---- StreamHost ----

    @Override
    public Activity activity() {
        return game;
    }

    @Override
    public FrameLayout overlayRoot() {
        return game.getKynthosOverlayRoot();
    }

    @Override
    public void restoreStreamFocus() {
        game.restoreKynthosStreamFocus();
    }

    @Override
    public String gameName() {
        return game.getKynthosGameName();
    }

    @Override
    public void disconnect() {
        game.disconnect();
    }

    @Override
    public void quit() {
        game.quit();
    }

    @Override
    public void reconnect() {
        // The host keeps the game running when the stream is left; the stream then starts again
        // with the step the stream plan chooses (StreamProfile applies it at start).
        Intent again = new Intent(game.getIntent());
        again.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Context app = game.getApplicationContext();
        game.disconnect();
        new Handler(Looper.getMainLooper()).postDelayed(() -> app.startActivity(again), RECONNECT_DELAY_MS);
    }

    @Override
    public float targetFps() {
        return prefs.fps;
    }

    @Override
    public boolean canRotate() {
        return !game.isOnExternalDisplay();
    }

    @Override
    public boolean canChangeMouseMode() {
        return game.allowChangeMouseMode;
    }

    @Override
    public boolean canToggleTouchGamepad() {
        return !game.isOnExternalDisplay();
    }

    @Override
    public boolean hasTouchscreen() {
        return game.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
    }

    @Override
    public void toggleKeyboard() {
        game.toggleKeyboard();
    }

    @Override
    public void toggleFullKeyboard() {
        game.toggleFullKeyboard();
    }

    @Override
    public void sendClipboard() {
        game.sendClipboard(true);
    }

    @Override
    public void fetchClipboard() {
        game.getClipboard(0);
    }

    @Override
    public List<String> serverCommands() {
        List<String> cmds = game.getServerCmds();
        return cmds == null ? new ArrayList<>() : cmds;
    }

    @Override
    public void runServerCommand(int index) {
        game.sendExecServerCmd(index);
    }

    @Override
    public boolean isPanZoom() {
        return game.isZoomModeEnabled();
    }

    @Override
    public void togglePanZoom() {
        game.toggleZoomMode();
    }

    @Override
    public void rotate() {
        game.rotateScreen();
    }

    @Override
    public void flipLandscape() {
        game.flipLandscape();
    }

    @Override
    public void togglePortrait() {
        game.togglePortrait();
    }

    @Override
    public void sendKeys(short[] keys) {
        game.sendKeys(keys);
    }

    @Override
    public void selectMouseMode() {
        game.selectMouseMode(game);
    }

    @Override
    public int mouseMode() {
        return game.getActiveMouseMode();
    }

    @Override
    public int cycleMouseMode() {
        return game.cycleMouseMode();
    }

    @Override
    public String mouseModeName() {
        return MouseModeLogic.name(game.getActiveMouseMode());
    }

    @Override
    public String mouseModeDescription() {
        return MouseModeLogic.description(game.getActiveMouseMode());
    }

    @Override
    public boolean touchSensitivityOn() {
        return prefs.enableTouchSensitivity;
    }

    @Override
    public void toggleTouchSensitivity() {
        game.switchTouchSensitivity();
    }

    @Override
    public boolean textOverlayOn() {
        return prefs.enablePerfOverlay;
    }

    @Override
    public void toggleTextOverlay() {
        game.toggleHUD();
    }

    @Override
    public void toggleFloatingButton() {
        game.toggleFloatingButtonVisibility();
    }

    @Override
    public String gameKey() {
        return game.getKynthosGameKey();
    }

    @Override
    public void reportPad(int buttons, short leftX, short leftY, short rightX, short rightY, byte leftTrigger, byte rightTrigger) {
        game.kynthosReportPad(buttons, leftX, leftY, rightX, rightY, leftTrigger, rightTrigger);
    }

    @Override
    public void sendKeyDown(short vk) {
        game.kynthosKey(vk, true);
    }

    @Override
    public void sendKeyUp(short vk) {
        game.kynthosKey(vk, false);
    }

    @Override
    public void sendMouseButton(int button, boolean down) {
        game.kynthosMouseButton((byte) button, down);
    }

    @Override
    public void sendMouseScroll(int clicks) {
        game.mouseScroll((byte) clicks);
    }

    @Override
    public void setTouchPadActive(boolean active) {
        prefs.touchPad = active;
    }

    @Override
    public void hideBuiltInGamepad() {
        game.hideBuiltInGamepad();
    }

    @Override
    public void hideBuiltInKeys() {
        game.hideBuiltInKeys();
    }

    @Override
    public boolean defaultKeysEnabled() {
        return !prefs.disableDefaultExtraKeys;
    }

    @Override
    public List<StreamKeys.Combo> importedCombos() {
        List<StreamKeys.Combo> combos = new ArrayList<>();
        SharedPreferences sp = game.getSharedPreferences(GameMenu.PREF_NAME, Activity.MODE_PRIVATE);
        String value = sp.getString(GameMenu.KEY_NAME, "");
        if (TextUtils.isEmpty(value)) return combos;
        try {
            KeyConfigHelper.ShortcutFile file = KeyConfigHelper.parseShortcutFile(value);
            if (file == null || file.data == null) return combos;
            for (KeyConfigHelper.Shortcut sc : file.data) {
                short[] codes = new short[sc.keys.size()];
                for (int i = 0; i < codes.length; i++) codes[i] = (short) keyCode(sc.keys.get(i));
                combos.add(new StreamKeys.Combo(sc.name, codes));
            }
        } catch (Exception e) {
            LimeLog.warning("Imported shortcuts could not be read: " + e);
            Toast.makeText(game, game.getString(R.string.wrong_import_format), Toast.LENGTH_SHORT).show();
        }
        return combos;
    }

    /** "0x1B" or "VK_ESCAPE": the two forms the shortcut files use. */
    private static int keyCode(String code) throws ReflectiveOperationException {
        if (code.startsWith("0x")) return Integer.parseInt(code.substring(2), 16);
        if (code.startsWith("VK_")) {
            Field field = KeyMapper.class.getDeclaredField(code);
            return field.getInt(null);
        }
        throw new IllegalArgumentException("Unknown key code: " + code);
    }

    @Override
    public void setStatsWanted(boolean wanted) {
        prefs.kynthosStats = wanted;
    }

    // ---- Game's forwards ----

    void onStats(StreamStats.Snapshot s) {
        tools.onStats(s);
    }
}
