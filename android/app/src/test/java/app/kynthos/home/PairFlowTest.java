package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The pairing flow against a small fake PC on this machine (plain HTTP, the away-from-home rules):
 * identity check, matching number, waiting for Allow, and what ends the wait.
 */
public class PairFlowTest {
    private static final String ID = "3f9a1c7e5b2d4a60";

    private ServerSocket server;
    private Thread acceptor;
    private int port;
    private volatile String helloId = ID;
    private volatile String pollState = "approved";
    private volatile String pollToken = "tok123";
    private volatile String pcRandom = "00112233445566778899aabbccddeeff";
    private volatile String requestIdSent = "0123456789abcdef01234567";
    private volatile boolean oldPc;
    private volatile String requestRaw = null;
    private volatile int requestStatus = 200;
    private volatile int requestExpires = 120;
    private volatile String requestReason = "";
    private volatile int revealStatus = 200;
    private volatile String revealReason = "";
    private final AtomicReference<String> revealBody = new AtomicReference<>("");
    private final AtomicReference<String> requestBody = new AtomicReference<>("");
    private final List<String> paths = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Before
    public void start() throws IOException {
        server = new ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"));
        port = server.getLocalPort();
        acceptor = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket s = server.accept()) {
                    serve(s);
                } catch (IOException ignored) {
                    // closed by the test
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
    }

    @After
    public void stop() throws IOException {
        server.close();
    }

    /** One request per connection: read it, route it, answer with JSON. */
    private void serve(Socket s) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
        String line = in.readLine();
        if (line == null) return;
        String path = line.split(" ")[1];
        int length = 0;
        String header;
        while ((header = in.readLine()) != null && !header.isEmpty()) {
            if (header.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(header.substring(15).trim());
        }
        char[] body = new char[length];
        int got = 0;
        while (got < length) {
            int n = in.read(body, got, length - got);
            if (n < 0) break;
            got += n;
        }
        String text = new String(body, 0, got);
        String answer;
        int status = 200;
        if (path.endsWith("/reveal")) {
            paths.add("reveal");
            revealBody.set(text);
            if (revealStatus != 200) {
                status = revealStatus;
                answer = "{\"error\":\"x\",\"reason\":\"" + revealReason + "\"}";
            } else {
                answer = "{\"state\":\"pending\",\"expiresInSeconds\":90}";
            }
        } else if (path.contains("/pair/request/")) {
            paths.add("poll");
            String extra = pollToken == null ? "" : ",\"token\":\"" + pollToken + "\",\"role\":\"tv\",\"deviceId\":\"d1\","
                    + "\"hostId\":\"" + ID + "\",\"hostName\":\"SAMS-PC\"";
            answer = "{\"state\":\"" + pollState + "\"" + ("approved".equals(pollState) ? extra : "") + "}";
        } else if (path.endsWith("/pair/request")) {
            paths.add("request");
            requestBody.set(text);
            if (requestStatus != 200) {
                status = requestStatus;
                answer = "{\"error\":\"x\",\"reason\":\"" + requestReason + "\"}";
            } else {
                String random = pcRandom == null ? "" : ",\"pcRandom\":\"" + pcRandom + "\"";
                answer = requestRaw != null ? requestRaw
                        : "{\"requestId\":\"" + requestIdSent + "\",\"state\":\"pending\",\"expiresInSeconds\":"
                        + requestExpires + random + "}";
            }
        } else if (path.endsWith("/pair")) {
            paths.add("pair");
            requestBody.set(text);
            answer = !oldPc ? "{\"requestId\":\"" + requestIdSent + "\",\"state\":\"pending\",\"expiresInSeconds\":90,\"numberVersion\":2}"
                    : "{\"token\":\"direct1\",\"role\":\"phone\",\"deviceId\":\"d2\",\"hostId\":\"" + ID + "\",\"hostName\":\"SAMS-PC\"}";
        } else {
            paths.add("hello");
            answer = "{\"product\":\"Kynthos\",\"hostName\":\"SAMS-PC\",\"hostId\":\"" + helloId + "\",\"apiPort\":" + port + "}";
        }
        byte[] b = answer.getBytes(StandardCharsets.UTF_8);
        OutputStream out = s.getOutputStream();
        String head = "HTTP/1.1 " + status + " X\r\nContent-Type: application/json\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(b);
        out.flush();
    }

    private static class Recorder implements PairFlow.Events {
        final List<String> numbers = new ArrayList<>();
        volatile boolean cancelled;

        @Override
        public void onNumber(String number) {
            numbers.add(number);
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }
    }

    private static String field(String json, String name) {
        int i = json.indexOf("\"" + name + "\":\"");
        if (i < 0) return "";
        int from = i + name.length() + 4;
        return json.substring(from, json.indexOf('"', from));
    }

    @Test
    public void awayNetworkWithACodeAlsoWaitsForAllowAndShowsTheNumber() throws Exception {
        Recorder rec = new Recorder();
        PairFlow.Outcome o = PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", "482917", false, "Phone", "phone", rec);
        assertEquals("tok123", o.poll.token);
        String nonce = field(requestBody.get(), "nonce");
        assertEquals("2", field(requestBody.get(), "numberVersion"));
        assertEquals(java.util.Collections.singletonList(PairNumber.computeV2("", nonce, "482917")), rec.numbers);
        assertTrue(paths.contains("pair"));
        assertTrue(paths.contains("poll"));
        assertFalse(field(requestBody.get(), "nonce").isEmpty());
    }

    @Test
    public void anOldPcThatAnswersWithTheTokenAtOnceStillPairs() throws Exception {
        oldPc = true;
        Recorder rec = new Recorder();
        PairFlow.Outcome o = PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", "482917", false, "Phone", "phone", rec);
        assertEquals("direct1", o.poll.token);
        assertTrue(rec.numbers.isEmpty());
        assertTrue(paths.contains("pair"));
        assertEquals("Phone", field(requestBody.get(), "deviceName"));
        assertFalse(requestBody.get().contains("device_name"));
    }

    @Test
    public void theSecondAddressUsesItsOwnPort() throws Exception {
        PairFlow.Outcome o = PairFlow.run(new String[]{"127.0.0.1", "127.0.0.1"}, new int[]{1, port}, ID, "", "482917",
                false, "Phone", "phone", new Recorder());
        assertEquals(port, o.port);
    }

    @Test
    public void aDifferentAnnouncedFingerprintIsNotThePcThatWasPinned() {
        String a = "6da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4";
        String b = "7da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4";
        assertTrue(PairFlow.fingerprintDiffers(a, b));
        assertFalse(PairFlow.fingerprintDiffers(a, a.toUpperCase()));
        assertFalse(PairFlow.fingerprintDiffers(a, ""));
        assertFalse(PairFlow.fingerprintDiffers("", b));
    }

    @Test
    public void pickingThePcWaitsForAllowAndShowsTheNumberMadeFromTheNonce() throws Exception {
        Recorder rec = new Recorder();
        PairFlow.Outcome o = PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", "503862", true, "TV", "tv", rec);
        assertEquals("tok123", o.poll.token);
        assertEquals(1, rec.numbers.size());
        String nonce = field(revealBody.get(), "nonce");
        assertFalse(nonce.isEmpty());
        assertEquals(PairNumber.computeV2("", nonce, "00112233445566778899aabbccddeeff"), rec.numbers.get(0));
        assertEquals("tv", field(requestBody.get(), "deviceKind"));
    }

    @Test
    public void theRequestBodyNeverContainsACodeOnAnyPath() throws Exception {
        // picked PC, even when a code is passed in
        PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", "503862", true, "TV", "tv", new Recorder());
        assertFalse(requestBody.get().contains("\"code\""));
        assertFalse(requestBody.get().contains("503862"));
        // typed address
        PairFlow.Plan plan = PairFlow.planFor(true, false, "482917");
        PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", plan.code, plan.byRequest, "Phone", "phone", new Recorder());
        assertFalse(requestBody.get().contains("\"code\""));
        // no code at all
        PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", new Recorder());
        assertFalse(requestBody.get().contains("\"code\""));
    }

    @Test
    public void theNumberShownHasSixDigits() throws Exception {
        Recorder rec = new Recorder();
        PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", rec);
        assertTrue(rec.numbers.get(0).matches("\\d{6}"));
    }

    @Test
    public void aPeerThatSendsAHugeLifetimeIsClampedToTwoMinutes() {
        assertEquals(120, PairFlow.waitSeconds(999_999));
        assertEquals(120, PairFlow.waitSeconds(121));
        assertEquals(120, PairFlow.waitSeconds(Integer.MAX_VALUE));
        assertEquals(120, PairFlow.waitSeconds(0));
        assertEquals(120, PairFlow.waitSeconds(-5));
        assertEquals(90, PairFlow.waitSeconds(90));
        assertEquals(120, PairFlow.waitSeconds(120));
    }

    @Test
    public void aHugeLifetimeFromThePeerStillPairsNormally() throws Exception {
        requestExpires = 999_999;
        PairFlow.Outcome o = PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", new Recorder());
        assertEquals("tok123", o.poll.token);
    }

    @Test
    public void aShortNonceIsRefusedBeforeAnythingIsSent() throws Exception {
        java.util.function.Supplier<String> original = PairFlow.nonceSource;
        PairFlow.nonceSource = () -> "k3J9x2Qw7Lm1";
        try {
            PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", new Recorder());
            fail("a nonce shorter than 22 must be refused");
        } catch (IOException e) {
            assertNotNull(e.getMessage());
        } finally {
            PairFlow.nonceSource = original;
        }
        assertFalse(paths.contains("request"));
        assertFalse(paths.contains("reveal"));
    }

    @Test
    public void aTwentyTwoCharacterNonceIsAccepted() throws Exception {
        java.util.function.Supplier<String> original = PairFlow.nonceSource;
        PairFlow.nonceSource = () -> "k3J9x2Qw7Lm1Rt5Yp8Vb4N";
        try {
            PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", new Recorder());
        } finally {
            PairFlow.nonceSource = original;
        }
        assertEquals("k3J9x2Qw7Lm1Rt5Yp8Vb4N", field(revealBody.get(), "nonce"));
    }

    @Test
    public void theFirstRequestCarriesTheCommitAndNeverTheNonce() throws Exception {
        PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", new Recorder());
        String nonce = field(revealBody.get(), "nonce");
        assertTrue(nonce.matches("[A-Za-z0-9_-]{24,64}"));
        assertFalse(requestBody.get().contains("\"nonce\""));
        assertFalse(requestBody.get().contains(nonce));
        assertEquals(PairNumber.commit(nonce), field(requestBody.get(), "commit"));
    }

    @Test
    public void revealComesOnlyAfterTheRequestAnswerAndBeforeThePolls() throws Exception {
        PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", new Recorder());
        int request = paths.indexOf("request");
        int reveal = paths.indexOf("reveal");
        int poll = paths.indexOf("poll");
        assertTrue(request >= 0 && request < reveal && reveal < poll);
        assertEquals(1, java.util.Collections.frequency(paths, "reveal"));
    }

    @Test
    public void theNumberUsesThePcRandomThatWasReceived() throws Exception {
        pcRandom = "ffeeddccbbaa99887766554433221100";
        Recorder rec = new Recorder();
        PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", rec);
        String nonce = field(revealBody.get(), "nonce");
        assertEquals(PairNumber.computeV2("", nonce, "ffeeddccbbaa99887766554433221100"), rec.numbers.get(0));
    }

    @Test
    public void aPcThatAnswersWithoutPcRandomIsTooOldAndGetsNoNonce() throws Exception {
        pcRandom = null;
        assertTooOld();
        assertFalse(paths.contains("reveal"));
    }

    @Test
    public void aMalformedPcRandomIsTooOldAndGetsNoNonce() throws Exception {
        pcRandom = "00112233445566778899AABBCCDDEEFF";
        assertTooOld();
        pcRandom = "0011";
        assertTooOld();
        assertFalse(paths.contains("reveal"));
    }

    @Test
    public void updateRequiredFromThePcSaysToUpdateThePc() throws Exception {
        requestStatus = 400;
        requestReason = "updateRequired";
        assertTooOld();
        assertFalse(paths.contains("reveal"));
    }

    @Test
    public void aMalformedRequestIdNeverReachesAUrl() throws Exception {
        for (String bad : new String[]{"r1", "", "0123456789ABCDEF01234567", "0123456789abcdef0123456/", "../../x",
                "0123456789abcdef012345678", "0123456789abcdef0123456", "0123456789abcdef 1234567"}) {
            paths.clear();
            requestIdSent = bad;
            assertTooOld();
            assertFalse("reveal for '" + bad + "'", paths.contains("reveal"));
            assertFalse("poll for '" + bad + "'", paths.contains("poll"));
        }
    }

    @Test
    public void aGoodRequestIdIsAccepted() {
        assertTrue(KynthosApi.isRequestId("0123456789abcdef01234567"));
        assertFalse(KynthosApi.isRequestId(null));
    }

    @Test
    public void theApiRefusesABadRequestIdBeforeBuildingAUrl() throws Exception {
        for (String bad : new String[]{"a/b", "", null, "XYZ"}) {
            try {
                KynthosApi.pollPairRequest("127.0.0.1", port, bad, "n");
                fail("poll must refuse '" + bad + "'");
            } catch (KynthosApi.ApiException e) {
                assertEquals("updateRequired", e.reason);
            }
            try {
                KynthosApi.revealPairRequest("127.0.0.1", port, bad, "n", "");
                fail("reveal must refuse '" + bad + "'");
            } catch (KynthosApi.ApiException e) {
                assertEquals("updateRequired", e.reason);
            }
        }
        assertTrue(paths.isEmpty());
    }

    @Test
    public void aGarbledPairResponseEndsAsACouldNotPairNotACrash() throws Exception {
        for (String raw : new String[]{"{\"requestId\":", "[1,2]", "{\"requestId\":{\"a\":1}}", "not json"}) {
            requestRaw = raw;
            try {
                PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", new Recorder());
                fail("garbled answer '" + raw + "' must not pair");
            } catch (IOException e) {
                assertEquals(SetupText.UNREACHABLE, SetupText.explainPairError(e));
            }
        }
        assertFalse(paths.contains("reveal"));
    }

    private void assertTooOld() {
        try {
            PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", new Recorder());
            fail("an old PC must not be paired with");
        } catch (IOException e) {
            assertEquals(SetupText.UPDATE_PC, SetupText.explainPairError(e));
            assertEquals("Your PC needs a newer Kynthos to pair this way. Update Kynthos on the PC.", SetupText.UPDATE_PC);
        }
    }

    @Test
    public void badRevealIsExplainedInPlainWords() throws Exception {
        revealStatus = 403;
        revealReason = "badReveal";
        try {
            PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", new Recorder());
            fail("a refused reveal must end the flow");
        } catch (KynthosApi.ApiException e) {
            assertEquals(403, e.status);
            assertTrue(SetupText.explainPairError(e).contains("nothing was paired"));
        }
        assertFalse(paths.contains("poll"));
    }

    @Test
    public void aReveal404MeansTheRequestRanOut() throws Exception {
        revealStatus = 404;
        try {
            PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", null, true, "TV", "tv", new Recorder());
            fail("an unknown request must end the flow");
        } catch (PairFlow.Declined e) {
            assertFalse(e.denied);
            assertTrue(SetupText.explainPairError(e).contains("too long"));
        }
        assertFalse(paths.contains("poll"));
    }

    @Test
    public void theCodeFlowStaysV1WithNoCommitAndNoReveal() throws Exception {
        PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", "482917", false, "Phone", "phone", new Recorder());
        assertFalse(paths.contains("request"));
        assertFalse(paths.contains("reveal"));
        assertFalse(requestBody.get().contains("commit"));
    }

    @Test
    public void aPcWithAnotherIdGetsNothing() throws Exception {
        helloId = "aaaaaaaaaaaaaaaa";
        Recorder rec = new Recorder();
        try {
            PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", "503862", true, "TV", "tv", rec);
            fail("a look-alike must be refused");
        } catch (IOException e) {
            assertEquals(SetupText.NOT_THAT_PC, SetupText.explainPairError(e));
        }
        assertFalse(paths.contains("request"));
        assertFalse(paths.contains("pair"));
    }

    @Test
    public void aPcThatSendsNoIdIsRefusedWhenOneIsExpected() throws Exception {
        helloId = "";
        try {
            PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", "503862", true, "TV", "tv", new Recorder());
            fail("a missing id must fail closed");
        } catch (IOException e) {
            assertEquals(SetupText.NOT_THAT_PC, SetupText.explainPairError(e));
        }
        assertFalse(paths.contains("request"));
    }

    @Test
    public void deniedEndsTheWait() throws Exception {
        pollState = "denied";
        try {
            PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", "503862", true, "TV", "tv", new Recorder());
            fail("denied must end the flow");
        } catch (PairFlow.Declined e) {
            assertTrue(e.denied);
        }
    }

    @Test
    public void approvedWithoutATokenSaysTheAnswerWasLost() throws Exception {
        pollToken = null;
        try {
            PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", "503862", true, "TV", "tv", new Recorder());
            fail("an approval with no token is not a pairing");
        } catch (IOException e) {
            assertNotNull(e.getMessage());
            assertEquals(SetupText.ANSWER_LOST, SetupText.explainPairError(e));
        }
    }

    @Test
    public void aHomeAddressWithoutAFingerprintSendsNothing() throws Exception {
        try {
            PairFlow.run(new String[]{"192.168.1.20"}, 47110, ID, "", "482917", false, "Phone", "phone", new Recorder());
            fail("no pin, no pairing on the home network");
        } catch (IOException e) {
            assertEquals(SetupText.NEEDS_PICKED_PC, SetupText.explainPairError(e));
        }
    }

    @Test
    public void aTypedHomeAddressAlwaysUsesTheRequestFlowWithNoCode() {
        PairFlow.Plan plan = PairFlow.planFor(true, false, "482917");
        assertTrue(plan.byRequest);
        assertNull(plan.code);
    }

    @Test
    public void aTypedHomeAddressIgnoresACodeEvenWhenTheRequestFlowAsks() {
        PairFlow.Plan plan = PairFlow.planFor(true, true, "503862");
        assertTrue(plan.byRequest);
        assertNull(plan.code);
    }

    @Test
    public void pickedAndScannedPcsKeepTheirCodeAndFlow() {
        PairFlow.Plan typedCode = PairFlow.planFor(false, false, "482917");
        assertFalse(typedCode.byRequest);
        assertEquals("482917", typedCode.code);
        PairFlow.Plan own = PairFlow.planFor(false, true, "503862");
        assertTrue(own.byRequest);
        assertEquals("503862", own.code);
    }

    @Test
    public void aTypedAddressSendsNoCodeToThePc() throws Exception {
        PairFlow.Plan plan = PairFlow.planFor(true, false, "482917");
        PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", plan.code, plan.byRequest, "Phone", "phone", new Recorder());
        assertTrue(paths.contains("request"));
        assertFalse(paths.contains("pair"));
        assertFalse(requestBody.get().contains("\"code\""));
        assertFalse(requestBody.get().contains("482917"));
    }

    @Test
    public void cancellingStopsTheWait() throws Exception {
        pollState = "pending";
        Recorder rec = new Recorder() {
            @Override
            public void onNumber(String number) {
                super.onNumber(number);
                cancelled = true;
            }
        };
        try {
            PairFlow.run(new String[]{"127.0.0.1"}, port, ID, "", "503862", true, "TV", "tv", rec);
            fail("cancel must end the flow");
        } catch (PairFlow.Declined e) {
            assertFalse(e.denied);
        }
    }
}
