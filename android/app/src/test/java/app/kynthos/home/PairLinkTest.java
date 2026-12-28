package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class PairLinkTest {
    @Test
    public void parsesTheLinkFitShows() {
        PairLink p = PairLink.parse("fitremote://pair?host=100.64.0.11&port=47110&code=042917");
        assertEquals("100.64.0.11", p.host);
        assertEquals(47110, p.port);
        assertEquals("042917", p.code);
    }

    @Test
    public void portDefaultsWhenMissing() {
        assertEquals(PairLink.DEFAULT_PORT, PairLink.parse("fitremote://pair?host=h&code=123456").port);
    }

    @Test
    public void rejectsOtherSchemesAndHosts() {
        assertNull(PairLink.parse("https://pair?host=h&code=123456"));
        assertNull(PairLink.parse("fitremote://other?host=h&code=123456"));
        assertNull(PairLink.parse("art://pair?host=h&code=123456"));
    }

    @Test
    public void rejectsBadCodesAndPorts() {
        assertNull(PairLink.parse("fitremote://pair?host=h&code=12345"));
        assertNull(PairLink.parse("fitremote://pair?host=h&code=abcdef"));
        assertNull(PairLink.parse("fitremote://pair?host=h&code=123456&port=99999"));
        assertNull(PairLink.parse("fitremote://pair?host=h&code=123456&port=x"));
        assertNull(PairLink.parse("fitremote://pair?code=123456"));
        assertNull(PairLink.parse(null));
        assertNull(PairLink.parse("not a uri %%"));
    }

    @Test
    public void altPortIsReadWhenPresentAndFallsBackToPort() {
        PairLink a = PairLink.parse("fitremote://pair?v=2&host=192.168.1.5&alt=100.64.0.11&port=47200&altport=47110&code=123456");
        assertEquals(47200, a.port);
        assertEquals(47110, a.altPort);
        assertEquals(2, a.portsToTry().length);
        assertEquals(47110, a.portsToTry()[1]);
        PairLink b = PairLink.parse("fitremote://pair?v=2&host=192.168.1.5&alt=100.64.0.11&port=47200&code=123456");
        assertEquals(47200, b.altPort);
        assertNull(PairLink.parse("fitremote://pair?host=h&code=123456&altport=0"));
    }
}
