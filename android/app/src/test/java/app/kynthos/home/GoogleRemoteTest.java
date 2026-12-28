package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.GoogleRemoteProto.Fields;
import app.kynthos.home.GoogleRemoteProto.Out;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.Arrays;

/**
 * The pure parts of the TV remote link. The hex strings and the proof are what the Python library
 * androidtvremote2 0.3.2 (which paired with the real TV on 2026-11-01) produces for the same input.
 */
public class GoogleRemoteTest {
    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }

    @Test
    public void varintsRoundTrip() {
        byte[] data = new Out().varint(1, 0).varint(2, 127).varint(3, 128).varint(4, 300).varint(5, 1L << 40).toBytes();
        Fields f = Fields.parse(data);
        assertEquals(0, f.varint(1, -1));
        assertEquals(127, f.varint(2, -1));
        assertEquals(128, f.varint(3, -1));
        assertEquals(300, f.varint(4, -1));
        assertEquals(1L << 40, f.varint(5, -1));
        assertEquals(-1, f.varint(9, -1));
    }

    @Test
    public void nestedMessagesStringsAndBytesRoundTrip() {
        byte[] data = new Out().string(1, "Kynthos").message(2, new Out().varint(1, 7).bytes(2, new byte[]{1, 2, 3})).toBytes();
        Fields f = Fields.parse(data);
        assertEquals("Kynthos", f.string(1));
        Fields inner = f.message(2);
        assertNotNull(inner);
        assertEquals(7, inner.varint(1, 0));
        assertArrayEquals(new byte[]{1, 2, 3}, inner.bytes(2));
        assertNull(f.message(3));
        assertEquals("", f.string(3));
    }

    @Test
    public void parseSkipsFixedWidthFieldsAndRejectsBrokenInput() {
        byte[] withFixed = hex("0d01020304" + "1001");
        assertEquals(1, Fields.parse(withFixed).varint(2, 0));
        boolean threw = false;
        try {
            Fields.parse(hex("0a05" + "6162"));
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        assertTrue(threw);
    }

    @Test
    public void framesRoundTripAndSplitStreams() throws IOException {
        byte[] a = new byte[200];
        Arrays.fill(a, (byte) 9);
        byte[] b = {1, 2};
        byte[] stream = new byte[0];
        for (byte[] m : new byte[][]{GoogleRemoteProto.frame(a), GoogleRemoteProto.frame(b)}) {
            byte[] merged = Arrays.copyOf(stream, stream.length + m.length);
            System.arraycopy(m, 0, merged, stream.length, m.length);
            stream = merged;
        }
        ByteArrayInputStream in = new ByteArrayInputStream(stream);
        assertArrayEquals(a, GoogleRemoteProto.readFrame(in));
        assertArrayEquals(b, GoogleRemoteProto.readFrame(in));
        assertNull(GoogleRemoteProto.readFrame(in));
    }

    @Test(expected = IOException.class)
    public void cutOffFrameIsAnError() throws IOException {
        GoogleRemoteProto.readFrame(new ByteArrayInputStream(hex("05" + "0102")));
    }

    @Test
    public void pairingMessagesMatchTheLibrary() {
        assertArrayEquals(hex("080210c80152140a0961747672656d6f746512074b796e74686f73"), GoogleRemoteMessages.pairingRequest("Kynthos"));
        assertArrayEquals(hex("080210c801a201080a04080310061801"), GoogleRemoteMessages.pairingOptions());
        assertArrayEquals(hex("080210c801f201080a04080310061001"), GoogleRemoteMessages.pairingConfiguration());
    }

    @Test
    public void pairingRepliesAreReadBack() {
        Fields ack = Fields.parse(hex("080210c801" + "5a00"));
        assertEquals(GoogleRemoteMessages.STATUS_OK, GoogleRemoteMessages.pairingStatus(ack));
        assertEquals(GoogleRemoteMessages.PAIR_REQUEST_ACK, GoogleRemoteMessages.pairingKind(ack));
        Fields secretAck = Fields.parse(GoogleRemoteMessages.pairingSecret(new byte[]{5}));
        assertEquals(0, GoogleRemoteMessages.pairingKind(secretAck));
    }

    @Test
    public void remoteMessagesMatchTheLibrary() {
        assertArrayEquals(hex("520408161003"), GoogleRemoteMessages.keyInject(22));
        // Round 62: key down and key up on their own (a real long press).
        assertArrayEquals(hex("520408161001"), GoogleRemoteMessages.keyInject(22, GoogleRemoteMessages.DIRECTION_START_LONG));
        assertArrayEquals(hex("520408161002"), GoogleRemoteMessages.keyInject(22, GoogleRemoteMessages.DIRECTION_END_LONG));
        assertArrayEquals(hex("d205190a1768747470733a2f2f7777772e796f75747562652e636f6d"),
                GoogleRemoteMessages.appLaunch("https://www.youtube.com"));
        assertArrayEquals(hex("0a1c08ee04121718012201312a0961747672656d6f74653205312e302e30"), GoogleRemoteMessages.configureReply(622));
        assertArrayEquals(hex("120308ee04"), GoogleRemoteMessages.setActiveReply(622));
        assertArrayEquals(hex("4a020805"), GoogleRemoteMessages.pingResponse(5));
    }

    @Test
    public void tvStateMessagesAreRead() {
        Fields start = Fields.parse(hex("c202020801"));
        assertEquals(Boolean.TRUE, GoogleRemoteMessages.started(start));
        assertNull(GoogleRemoteMessages.volume(start));
        Fields vol = Fields.parse(hex("92030a1a027476306438254001"));
        GoogleRemoteMessages.Volume v = GoogleRemoteMessages.volume(vol);
        assertNotNull(v);
        assertEquals(37, v.level);
        assertEquals(100, v.max);
        assertTrue(v.muted);
        assertNull(GoogleRemoteMessages.started(vol));
        Fields ping = Fields.parse(hex("42020805"));
        assertEquals(5, GoogleRemoteMessages.pingValue(ping));
    }

    @Test
    public void offeredFeaturesAreMaskedToWhatThePhoneAsksFor() {
        Fields cfg = Fields.parse(GoogleRemoteMessages.configureReply(0x7FF));
        int offered = GoogleRemoteMessages.offeredFeatures(cfg);
        assertEquals(0x7FF, offered);
        assertEquals(611, offered & GoogleRemoteMessages.WANTED_FEATURES);
    }

    @Test
    public void proofMatchesTheLibrary() {
        BigInteger cn = new BigInteger("C3" + repeat("5A", 255), 16);
        BigInteger sn = new BigInteger("9F" + repeat("17", 255), 16);
        BigInteger e = BigInteger.valueOf(65537);
        byte[] secret = GoogleRemotePairing.secret(cn, e, sn, e, "2A2B3C");
        assertArrayEquals(hex("2a20148ae3cf210b33b4001f9ee1d5b32a654fef8d07ecb657c5599596d3cee2"), secret);
        assertTrue(GoogleRemotePairing.codeChecks(secret, "2A2B3C"));
        assertFalse(GoogleRemotePairing.codeChecks(secret, "1A2B3C"));
    }

    @Test
    public void exponentIsWrittenAsMinimalBytes() {
        assertArrayEquals(new byte[]{1, 0, 1}, GoogleRemotePairing.unsigned(BigInteger.valueOf(65537)));
        assertArrayEquals(new byte[]{(byte) 0x80}, GoogleRemotePairing.unsigned(BigInteger.valueOf(128)));
        assertArrayEquals(new byte[]{0}, GoogleRemotePairing.unsigned(BigInteger.ZERO));
    }

    @Test
    public void codesAreSixHexCharacters() {
        assertTrue(GoogleRemotePairing.isValidCode("1A2B3C"));
        assertTrue(GoogleRemotePairing.isValidCode(GoogleRemotePairing.normalize(" 1a2b3c ")));
        assertFalse(GoogleRemotePairing.isValidCode("1A2B3"));
        assertFalse(GoogleRemotePairing.isValidCode("1A2B3G"));
        assertFalse(GoogleRemotePairing.isValidCode(null));
    }

    @Test
    public void keysMapToProtocolCodes() {
        for (TvRemote.Key k : TvRemote.Key.values()) {
            int expected = k == TvRemote.Key.POWER ? 26 : k.keyCode;
            assertEquals(k.name(), expected, GoogleRemoteKeys.code(k));
        }
        assertEquals(22, GoogleRemoteKeys.code(TvRemote.Key.RIGHT));
        assertEquals(23, GoogleRemoteKeys.code(TvRemote.Key.OK));
        assertEquals(164, GoogleRemoteKeys.code(TvRemote.Key.MUTE));
        assertEquals(85, GoogleRemoteKeys.code(TvRemote.Key.PLAY_PAUSE));
    }

    @Test
    public void appLinksKeepSchemesAndWrapPackages() {
        assertEquals("https://www.youtube.com", GoogleRemoteKeys.appLink("https://www.youtube.com"));
        assertEquals("market://launch?id=com.netflix.ninja", GoogleRemoteKeys.appLink(" com.netflix.ninja "));
        assertFalse(GoogleRemoteKeys.knownApps().isEmpty());
    }
}
