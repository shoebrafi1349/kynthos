package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.InputDevice;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings, Controllers (round 57 prototype, SCREENS.controllers): a normal portrait page listing the pads that are
 * connected now, the on-screen controller and a note about the stick click. It asks for no permission and never changes
 * the screen's orientation; pairing a new pad is Android's own Bluetooth page, one row away. The leanback pairing page
 * (ControllersActivity) stays for the TV.
 */
public class PhoneControllersActivity extends Activity {
    /** The names of the game controllers connected now (no permission needed: the input system lists them). */
    static List<String> connectedPads() {
        List<String> names = new ArrayList<>();
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.isVirtual()) continue;
            int s = d.getSources();
            boolean pad = (s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
            if (pad && d.getName() != null) names.add(d.getName());
        }
        return names;
    }

    /** "2 connected" or "none connected": the value Settings shows beside Controllers. */
    static String summary(Context c) {
        int n = connectedPads().size();
        return n == 0 ? "none connected" : n + " connected";
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PhoneTheme.ensure(this);
        LinearLayout body = SetBlocks.body(this);
        LinearLayout rows = KynthosBlocks.rows(this);
        for (String name : connectedPads()) KynthosBlocks.row(this, rows, name, null, KynthosBlocks.value(this, "connected"));
        SetBlocks.nav(this, rows, "Pair a controller", "", () -> startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        body.addView(rows, KynthosUi.matchWidth());
        body.addView(SetBlocks.para(this, "On-screen buttons are changed while you stream: open the panel with Back, then hold Gamepad or My keys. Their look, places and the double tap for L3 and R3 are all there."), KynthosUi.matchWidth());
        SetBlocks.show(this, "Controllers", body);
    }
}
