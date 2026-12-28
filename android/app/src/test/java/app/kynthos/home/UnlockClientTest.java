package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;

public class UnlockClientTest {
    @Test
    public void readsWhatThePcSends() throws IOException {
        UnlockClient.View v = UnlockClient.parse(200, "{\"setUp\":true,\"needsNewPassword\":false,\"allowed\":true,"
                + "\"stopped\":false,\"hasKey\":true,\"locked\":null,\"attempt\":{\"id\":3,\"state\":\"signingIn\",\"message\":\"\"}}",
                UnlockClient.View.class);
        assertTrue(v.setUp && v.allowed && v.hasKey);
        assertNull(v.locked);
        assertEquals(UnlockClient.Attempt.SIGNING_IN, v.attempt.state);
    }

    @Test
    public void aRefusalKeepsItsCodeAndWords() {
        UnlockClient.RefusedException e = assertThrows(UnlockClient.RefusedException.class,
                () -> UnlockClient.parse(403, "{\"error\":\"No.\",\"code\":\"stopped\"}", UnlockClient.View.class));
        assertEquals("stopped", e.code);
        assertEquals("No.", e.getMessage());
        assertEquals("old_pc", assertThrows(UnlockClient.RefusedException.class,
                () -> UnlockClient.parse(404, "", UnlockClient.View.class)).code);
        assertThrows(IOException.class, () -> UnlockClient.parse(200, "<html>", UnlockClient.View.class));
        assertThrows(IOException.class, () -> UnlockClient.parse(500, "", UnlockClient.View.class));
    }
}
