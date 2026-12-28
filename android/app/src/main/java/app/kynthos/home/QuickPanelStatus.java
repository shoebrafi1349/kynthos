package app.kynthos.home;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.view.InputDevice;

/**
 * The second lines of the quick panel tiles and the PC section heading (round 54): the Wi-Fi name, how many
 * Bluetooth devices are paired, how many controllers are connected, and "MY-LAPTOP, on". The wording is built
 * from plain values so it is unit tested; the readers below only fetch those values and give an empty line
 * (no second line) when the TV will not say.
 */
final class QuickPanelStatus {
    private QuickPanelStatus() {}

    /** The network name, or "Connected" when Android hides it, or "Not connected". */
    static String wifiLine(boolean connected, String ssid) {
        if (!connected) return "Not connected";
        if (ssid == null) return "Connected";
        String s = ssid.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
        if (s.isEmpty() || s.equals("<unknown ssid>") || s.equals("0x")) return "Connected";
        return s;
    }

    /** "Off", "No devices" or "1 device"; empty when the count is unknown (-1). */
    static String bluetoothLine(boolean on, int paired) {
        if (!on) return "Off";
        if (paired < 0) return "";
        if (paired == 0) return "No devices";
        return paired == 1 ? "1 device" : paired + " devices";
    }

    /** "None paired" or "2 paired", the mock-up's wording. */
    static String controllersLine(int paired) {
        return paired <= 0 ? "None paired" : paired + " paired";
    }

    /** The PC section tag: "MY-LAPTOP, on", "MY-LAPTOP, streaming" or "MY-LAPTOP, off"; empty without a name. */
    static String pcTag(String name, boolean on, boolean streaming) {
        if (name == null || name.trim().isEmpty()) return "";
        return name.trim() + ", " + (streaming ? "streaming" : on ? "on" : "off");
    }

    /** The notice second line: "261110.0930, OK to install". */
    static String updateLine(String versionName) {
        return (versionName == null || versionName.isEmpty() ? "A newer build" : versionName) + ", OK to install";
    }

    // ---------------------------------------------------------------- Readers

    static String wifi(Context c) {
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            Network n = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
            boolean connected = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            String ssid = null;
            if (connected) {
                WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                WifiInfo info = wm == null ? null : wm.getConnectionInfo();
                ssid = info == null ? null : info.getSSID();
            }
            return wifiLine(connected, ssid);
        } catch (RuntimeException e) {
            return "";
        }
    }

    static String bluetooth(Context c) {
        try {
            BluetoothManager bm = c.getSystemService(BluetoothManager.class);
            BluetoothAdapter a = bm == null ? null : bm.getAdapter();
            if (a == null) return "";
            if (!a.isEnabled()) return bluetoothLine(false, -1);
            int n;
            try {
                n = a.getBondedDevices().size();
            } catch (SecurityException noPermission) {
                n = -1;
            }
            return bluetoothLine(true, n);
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Bluetooth gamepads and joysticks the TV has paired, connected or not. */
    private static int pairedGamepads(Context c) {
        try {
            BluetoothManager bm = c.getSystemService(BluetoothManager.class);
            BluetoothAdapter a = bm == null ? null : bm.getAdapter();
            if (a == null || !a.isEnabled()) return 0;
            int n = 0;
            for (android.bluetooth.BluetoothDevice d : a.getBondedDevices()) {
                android.bluetooth.BluetoothClass k = d.getBluetoothClass();
                if (k == null) continue;
                int cls = k.getDeviceClass();
                if (cls == 0x0508 || cls == 0x0504) n++;   // peripheral: gamepad, joystick
            }
            return n;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    static String controllers(Context c) {
        try {
            int n = 0;
            for (int id : InputDevice.getDeviceIds()) {
                if (PadHints.isPad(InputDevice.getDevice(id))) n++;
            }
            return controllersLine(Math.max(n, pairedGamepads(c)));
        } catch (RuntimeException e) {
            return "";
        }
    }
}
