package app.kynthos.home;

import android.content.Context;
import android.hardware.input.InputManager;
import android.view.InputDevice;

import app.kynthos.stream.binding.input.ControllerHandler;

import java.util.ArrayList;
import java.util.List;

/**
 * Watches the attached input devices and reports the list whenever one is added, removed or
 * changed (a controller connecting or disconnecting), for TouchAutoHide.
 */
final class TouchDeviceWatch implements InputManager.InputDeviceListener {
    interface Listener {
        void onDevices(List<TouchAutoHide.Device> devices);
    }

    private final InputManager manager;
    private final Listener listener;
    private boolean started;

    TouchDeviceWatch(Context context, Listener listener) {
        this.manager = (InputManager) context.getSystemService(Context.INPUT_SERVICE);
        this.listener = listener;
    }

    /** Starts watching and reports the devices attached right now. */
    void start() {
        if (started || manager == null) return;
        started = true;
        manager.registerInputDeviceListener(this, null);
        listener.onDevices(snapshot());
    }

    void stop() {
        if (!started) return;
        started = false;
        manager.unregisterInputDeviceListener(this);
    }

    static List<TouchAutoHide.Device> snapshot() {
        List<TouchAutoHide.Device> out = new ArrayList<>();
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null) continue;
            int sources = d.getSources();
            boolean keyboard = (sources & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
                    && d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC;
            boolean mouse = (sources & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE;
            out.add(new TouchAutoHide.Device(d.isVirtual(), ControllerHandler.isRealGamepad(d), keyboard, mouse));
        }
        return out;
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {
        listener.onDevices(snapshot());
    }

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        listener.onDevices(snapshot());
    }

    @Override
    public void onInputDeviceChanged(int deviceId) {
        listener.onDevices(snapshot());
    }
}
