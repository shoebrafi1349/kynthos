package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class DeviceNameTest {
    @Test
    public void thePersonsOwnNameWinsOverTheModelCode() {
        assertEquals("Galaxy Note20 Ultra", DeviceName.choose("Galaxy Note20 Ultra", "SCG06"));
    }

    @Test
    public void aBlankNameFallsBackToTheModel() {
        assertEquals("SCG06", DeviceName.choose("   ", "SCG06"));
        assertEquals("SCG06", DeviceName.choose(null, "SCG06"));
    }

    @Test
    public void noNameAndNoModelGivesAPlainDefault() {
        assertEquals("My device", DeviceName.choose(null, null));
        assertEquals("My device", DeviceName.choose("", ""));
    }

    @Test
    public void controlCharactersAreRemovedAndTheNameIsTrimmed() {
        assertEquals("Living room TV", DeviceName.clean("  Living room\n TV\u0007  ").replace("  ", " "));
    }

    @Test
    public void aLongNameIsCutAtTheLimit() {
        String longName = "A".repeat(100);
        assertEquals(DeviceName.MAX_LENGTH, DeviceName.clean(longName).length());
    }
}
