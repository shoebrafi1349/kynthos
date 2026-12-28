package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PowerTextTest {
    @Test
    public void chargerLostMatchesFrame4a() {
        PowerText.Message m = PowerText.chargerLost(72);
        assertEquals("Your PC lost its charger", m.title);
        assertEquals("The laptop is on battery at 72%. Plug it in to keep streaming at full speed.", m.text);
    }

    @Test
    public void chargerLostWithoutPercentOmitsIt() {
        assertEquals("The laptop is on battery. Plug it in to keep streaming at full speed.",
                PowerText.chargerLost(null).text);
    }

    @Test
    public void batteryLowMatchesFrame4b() {
        PowerText.Message m = PowerText.batteryLow(28, 41);
        assertEquals("Laptop battery at 28%", m.title);
        assertEquals("About 41 minutes left at this rate. Plug in, or switch on Travel mode on the PC.", m.text);
    }

    @Test
    public void batteryLowWithoutMinutesDropsTheEstimate() {
        assertEquals("Plug in, or switch on Travel mode on the PC.", PowerText.batteryLow(28, null).text);
    }

    @Test
    public void forEventPicksTheRightMessage() {
        assertEquals("Your PC lost its charger", PowerText.forEvent(PowerWatch.Event.CHARGER_LOST, 50, null).title);
        assertEquals("Laptop battery at 50%", PowerText.forEvent(PowerWatch.Event.BATTERY_LOW, 50, null).title);
    }
}
