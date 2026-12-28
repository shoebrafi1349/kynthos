package app.kynthos.home;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SupportTest {
    @Test
    public void theSimDecidesTheOrder() {
        assertTrue(Support.inIndia("in", "US", "America/New_York"));
        assertFalse(Support.inIndia("us", "IN", "Asia/Kolkata"));
    }

    @Test
    public void withoutASimTheRegionOrTheTimeZoneDecides() {
        assertTrue(Support.inIndia("", "IN", "Europe/Paris"));
        assertTrue(Support.inIndia(null, "US", "Asia/Kolkata"));
        assertTrue(Support.inIndia(null, "US", "Asia/Calcutta"));
        assertFalse(Support.inIndia(null, "US", "Europe/Paris"));
    }

    @Test
    public void theUpiLinkNamesTheIdAndNoAmount() {
        assertEquals("upi://pay?pa=rafi.2000@yescred&pn=Rafi&cu=INR", Support.UPI_LINK);
        assertFalse(Support.UPI_LINK.contains("am="));
    }
}
