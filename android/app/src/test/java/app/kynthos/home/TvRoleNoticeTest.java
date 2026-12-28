package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

/** Which failures mean "this TV was paired as a phone", and that the notice is shown only once. */
public class TvRoleNoticeTest {
    @Test
    public void aForbiddenTvOnlyCallIsARoleRefusal() {
        assertTrue(TvRoleNotice.isRoleRefusal(new KynthosApi.ApiException(403, "Only the TV can share its state")));
        assertTrue(TvRoleNotice.isRoleRefusal(new KynthosApi.ApiException(403, "Only the TV can read these")));
    }

    @Test
    public void otherFailuresAreNot() {
        assertFalse(TvRoleNotice.isRoleRefusal(new KynthosApi.ApiException(403, "This phone is not allowed to ask.")));
        assertFalse(TvRoleNotice.isRoleRefusal(new KynthosApi.ApiException(401, "Only the TV can share its state")));
        assertFalse(TvRoleNotice.isRoleRefusal(new KynthosApi.ApiException(500, "HTTP 500")));
        assertFalse(TvRoleNotice.isRoleRefusal(new IOException("Only the TV can share its state")));
        assertFalse(TvRoleNotice.isRoleRefusal(null));
    }

    @Test
    public void theGateOpensOnlyOnce() {
        AtomicBoolean gate = new AtomicBoolean();
        assertTrue(TvRoleNotice.firstTime(gate));
        assertFalse(TvRoleNotice.firstTime(gate));
        assertFalse(TvRoleNotice.firstTime(gate));
    }

    @Test
    public void theNoticeTellsTheFix() {
        assertTrue(TvRoleNotice.MESSAGE.contains("Only TV mode"));
        assertFalse(TvRoleNotice.MESSAGE.contains("—"));
    }
}
