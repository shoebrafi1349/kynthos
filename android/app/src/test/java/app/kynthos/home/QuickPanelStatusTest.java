package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class QuickPanelStatusTest {
    @Test
    public void wifiShowsTheNetworkNameWithoutQuotes() {
        assertEquals("Home", QuickPanelStatus.wifiLine(true, "\"Home\""));
    }

    @Test
    public void wifiSaysConnectedWhenAndroidHidesTheName() {
        assertEquals("Connected", QuickPanelStatus.wifiLine(true, "<unknown ssid>"));
        assertEquals("Connected", QuickPanelStatus.wifiLine(true, null));
    }

    @Test
    public void wifiSaysNotConnectedOffline() {
        assertEquals("Not connected", QuickPanelStatus.wifiLine(false, "\"Home\""));
    }

    @Test
    public void bluetoothCountsDevicesInPlainWords() {
        assertEquals("Off", QuickPanelStatus.bluetoothLine(false, 3));
        assertEquals("No devices", QuickPanelStatus.bluetoothLine(true, 0));
        assertEquals("1 device", QuickPanelStatus.bluetoothLine(true, 1));
        assertEquals("2 devices", QuickPanelStatus.bluetoothLine(true, 2));
        assertEquals("", QuickPanelStatus.bluetoothLine(true, -1));
    }

    @Test
    public void controllersCountConnectedPads() {
        assertEquals("None paired", QuickPanelStatus.controllersLine(0));
        assertEquals("2 paired", QuickPanelStatus.controllersLine(2));
    }

    @Test
    public void pcTagNamesThePcAndItsState() {
        assertEquals("MY-LAPTOP, on", QuickPanelStatus.pcTag("MY-LAPTOP", true, false));
        assertEquals("MY-LAPTOP, streaming", QuickPanelStatus.pcTag("MY-LAPTOP", true, true));
        assertEquals("MY-LAPTOP, off", QuickPanelStatus.pcTag("MY-LAPTOP", false, false));
        assertEquals("", QuickPanelStatus.pcTag(null, true, false));
    }

    @Test
    public void updateLineEndsWithTheKeyToPress() {
        assertEquals("261110.0930, OK to install", QuickPanelStatus.updateLine("261110.0930"));
    }
}
