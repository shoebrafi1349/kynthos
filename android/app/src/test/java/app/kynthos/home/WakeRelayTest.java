package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WakeRelayTest {
    private static final String TOKEN = "abcdefghijklmnop1234";

    @Test
    public void atHomeBothWaysAreTried() {
        WakeRelay.Plan p = WakeRelay.plan(true, false, true, true);
        assertTrue(p.direct);
        assertTrue(p.relay);
    }

    @Test
    public void awayOnlyTheRelayWorks() {
        WakeRelay.Plan p = WakeRelay.plan(true, false, false, true);
        assertFalse(p.direct);
        assertTrue(p.relay);
        assertTrue(p.any());
    }

    @Test
    public void awayWithoutRelayNothingWorks() {
        assertFalse(WakeRelay.plan(true, false, false, false).any());
    }

    @Test
    public void relayWakesAPcThatSaidItCannotBeWokenDirectly() {
        WakeRelay.Plan p = WakeRelay.plan(true, true, true, true);
        assertFalse(p.direct);
        assertTrue(p.any());
        assertTrue(WakeRelay.canTry(false, true, true));
    }

    @Test
    public void cannotMessageOnlyWhenNeitherPathExists() {
        assertFalse(WakeRelay.canTry(true, true, false));
        assertFalse(WakeRelay.canTry(false, false, false));
        assertTrue(WakeRelay.canTry(true, false, false));
    }

    @Test
    public void relayIdIsTheLowerCaseDashedName() {
        assertEquals("my-pc", WakeRelay.relayId(" MY-PC "));
        assertEquals("gaming-pc-2", WakeRelay.relayId("Gaming PC (2)"));
        assertEquals("", WakeRelay.relayId(null));
    }

    @Test
    public void tooSoonCountsAsSent() {
        assertTrue(WakeRelay.sentStatus(200));
        assertTrue(WakeRelay.sentStatus(429));
        assertFalse(WakeRelay.sentStatus(401));
        assertFalse(WakeRelay.sentStatus(404));
        assertFalse(WakeRelay.sentStatus(502));
    }

    @Test
    public void setupCodeParses() {
        assertArrayEquals(new String[] {"192.168.1.110:8080,homeserver:8080", TOKEN},
                WakeRelay.parseCode("192.168.1.110:8080, homeserver:8080;" + TOKEN));
        assertNull(WakeRelay.parseCode("192.168.1.110:8080;short"));
        assertNull(WakeRelay.parseCode("no token"));
        assertNull(WakeRelay.parseCode(";" + TOKEN));
        assertNull(WakeRelay.parseCode(null));
    }

    private static com.google.gson.JsonObject root(String json) {
        return new com.google.gson.JsonParser().parse(json).getAsJsonObject();
    }

    @Test
    public void pcSendsRelaySettings() {
        WakeRelay.Settings st = WakeRelay.parseFromPc(root(
                "{\"wakeRelay\":{\"urls\":[\"http://192.168.1.110:8080/\",\"homeserver:8080\"],\"pc\":\"my-pc\",\"token\":\"" + TOKEN + "\"}}"));
        assertEquals("192.168.1.110:8080,homeserver:8080", st.hosts);
        assertEquals("my-pc", st.pc);
        assertEquals(TOKEN, st.token);
    }

    @Test
    public void snakeCaseKeyIsAlsoRead() {
        assertTrue(WakeRelay.parseFromPc(root(
                "{\"wake_relay\":{\"urls\":[\"homeserver:8080\"],\"pc\":\"x\",\"token\":\"" + TOKEN + "\"}}")) != null);
    }

    @Test
    public void missingNullOrBadRelayIsIgnored() {
        assertNull(WakeRelay.parseFromPc(root("{}")));
        assertNull(WakeRelay.parseFromPc(root("{\"wakeRelay\":null}")));
        assertNull(WakeRelay.parseFromPc(root("{\"wakeRelay\":{\"urls\":[],\"pc\":\"x\",\"token\":\"" + TOKEN + "\"}}")));
        assertNull(WakeRelay.parseFromPc(root("{\"wakeRelay\":{\"urls\":[\"homeserver:8080\"],\"pc\":\"x\",\"token\":\"short\"}}")));
        assertNull(WakeRelay.parseFromPc(null));
    }
}
