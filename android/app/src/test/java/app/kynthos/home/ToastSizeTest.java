package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ToastSizeTest {
    @Test
    public void theTvKeepsTheSystemToastAndThePhoneGetsThePill() {
        assertTrue(ToastSize.useSystemToast(true));
        assertFalse(ToastSize.useSystemToast(false));
    }

    @Test
    public void thePillMatchesTheRound57PrototypeOnThePhone() {
        // .toast: font-size 3.4cqw, bottom 22cqw; the 1080 px Note gives 37 px text and 238 px gap.
        assertArrayEquals(new int[]{37, 238}, ToastSize.pillToastPx(1080));
        assertArrayEquals(new int[]{15, 95}, ToastSize.pillToastPx(432));
    }

    @Test
    public void aPillOnA1920TvWouldBeHugeWhichIsWhyTheTvDoesNotUseIt() {
        int tvText = ToastSize.pillToastPx(1920)[0];
        assertTrue(tvText > 60);
        assertTrue(ToastSize.useSystemToast(true));
    }
}
