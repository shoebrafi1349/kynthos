package app.kynthos.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;

import app.kynthos.stream.binding.PlatformBinding;
import app.kynthos.stream.computers.ComputerManagerListener;
import app.kynthos.stream.computers.ComputerManagerService;
import app.kynthos.stream.nvstream.http.ComputerDetails;
import app.kynthos.stream.nvstream.http.NvHTTP;
import app.kynthos.stream.nvstream.http.PairingManager;

import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The step after pairing with Kynthos: lets this device share its screen with the PC's streaming
 * host. Kynthos asks the PC for a one-time code ({@code POST /host/pair}), then the normal pairing
 * runs with that code, so nobody types a PIN. If the one-time code is not available the PC is
 * handed a PIN the device shows instead. Blocking: call from a background thread.
 */
final class KynthosHostPair {
    /** What happened, with a message in plain words when it did not work. */
    static final class Outcome {
        final boolean ok;
        final String message;

        private Outcome(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }

        static Outcome good() {
            return new Outcome(true, "");
        }

        static Outcome fail(String message) {
            return new Outcome(false, message);
        }
    }

    private static final int PIN_SUBMIT_DELAY_MS = 1500;
    private static final int PAIR_WAIT_SECONDS = 60;
    private static final int SERVICE_WAIT_SECONDS = 10;
    private static final int POLL_WAIT_SECONDS = 20;

    private KynthosHostPair() {}

    static Outcome run(Context context, KynthosConfig config, String deviceName) {
        Context app = context.getApplicationContext();
        final ComputerManagerService.ComputerManagerBinder[] holder = new ComputerManagerService.ComputerManagerBinder[1];
        final CountDownLatch bound = new CountDownLatch(1);
        ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                holder[0] = (ComputerManagerService.ComputerManagerBinder) binder;
                bound.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                holder[0] = null;
            }
        };
        if (!app.bindService(new Intent(app, ComputerManagerService.class), connection, Context.BIND_AUTO_CREATE)) {
            return Outcome.fail("Kynthos could not start. Close it and open it again.");
        }
        try {
            if (!bound.await(SERVICE_WAIT_SECONDS, TimeUnit.SECONDS) || holder[0] == null) {
                return Outcome.fail("Kynthos could not start. Close it and open it again.");
            }
            return pairWith(app, holder[0], config, deviceName);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Outcome.fail("Connecting was interrupted. Try again.");
        } finally {
            try {
                holder[0] = null;
                app.unbindService(connection);
            } catch (RuntimeException ignored) {
                // Already unbound.
            }
        }
    }

    private static Outcome pairWith(Context app, ComputerManagerService.ComputerManagerBinder binder,
                                    KynthosConfig config, String deviceName) throws InterruptedException {
        binder.waitForReady();
        ComputerDetails details = new ComputerDetails();
        ComputerDetails.AddressTuple address = new ComputerDetails.AddressTuple(config.host, NvHTTP.DEFAULT_HTTP_PORT);
        details.manualAddress = address;
        // Bound to this PC: the poll uses only its endpoints and refuses an answer from another host, so
        // the other PC's computer entry (and its certificate) can never be picked up by mistake.
        String pcId = KynthosPcs.localIdFor(config);
        details.kynthosPcId = pcId;
        if (!binder.addComputerBlocking(details)) {
            return Outcome.fail("Your PC is on, but it is not ready to share its screen. Open Kynthos on the PC and try again.");
        }
        String owner = PollTargets.pcIdFor(app, details.uuid);
        if (owner != null && !owner.equals(pcId)
                || !PollTargets.answerMatches(null, PollTargets.savedUuid(app, pcId), details.uuid)) {
            return Outcome.fail("The screen sharing that answered belongs to a different PC. Check that you are connecting to the right one.");
        }
        PollTargets.bindUuid(app, pcId, details.uuid);
        try {
            NvHTTP http = new NvHTTP(address, details.httpsPort, binder.getUniqueId(), details.serverCert,
                    PlatformBinding.getCryptoProvider(app));
            if (http.getPairState() != PairingManager.PairState.PAIRED) {
                Outcome paired = pairNow(http, new KynthosApi(config), deviceName);
                if (!paired.ok) return paired;
                ComputerDetails known = binder.getComputer(details.uuid);
                if (known != null) {
                    known.serverCert = http.getPairingManager().getPairedCert();
                    binder.invalidateStateForComputer(details.uuid);
                }
            }
            return waitUntilPaired(binder, details.uuid);
        } catch (KynthosApi.ApiException e) {
            return apiErrorOutcome(e);
        } catch (IOException | org.xmlpull.v1.XmlPullParserException e) {
            return Outcome.fail("Could not reach your PC's screen sharing. Check that it is on, then try again.");
        }
    }

    /** One-time code first; a PIN handed to the PC when that is not on offer. */
    private static Outcome pairNow(NvHTTP http, KynthosApi api, String deviceName)
            throws IOException, org.xmlpull.v1.XmlPullParserException, InterruptedException {
        KynthosApi.HostPair offer;
        try {
            offer = api.hostPair(deviceName, null, null);
        } catch (KynthosApi.ApiException e) {
            String why = SetupText.explainHostPairError(e);
            if (why != null) return Outcome.fail(why);
            return pairWithPin(http, api, deviceName);
        }
        if (!isOneTimeCode(offer)) {
            return pairWithPin(http, api, deviceName);
        }
        PairingManager.PairState state = http.getPairingManager().pair(http.getServerInfo(true), offer.otp, offer.passphrase);
        return outcomeOf(state);
    }

    private static Outcome pairWithPin(NvHTTP http, KynthosApi api, String deviceName)
            throws IOException, InterruptedException {
        String pin = PairingManager.generatePinString();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<PairingManager.PairState> pairing = pool.submit((Callable<PairingManager.PairState>) () ->
                    http.getPairingManager().pair(http.getServerInfo(true), pin, null));
            // The PC can only hand over the PIN while the host is waiting for it.
            Thread.sleep(PIN_SUBMIT_DELAY_MS);
            api.hostPair(deviceName, "pin", pin);
            return outcomeOf(pairing.get(PAIR_WAIT_SECONDS, TimeUnit.SECONDS));
        } catch (java.util.concurrent.ExecutionException | TimeoutException e) {
            return Outcome.fail("Your PC did not finish connecting this device. Try again.");
        } finally {
            pool.shutdownNow();
        }
    }

    /** True when the PC offered a usable one-time code (method otp, with the code and its passphrase). */
    static boolean isOneTimeCode(KynthosApi.HostPair offer) {
        return offer != null && "otp".equals(offer.method) && offer.otp != null && offer.passphrase != null;
    }

    /** The PC's own words for a refusal, or a general line when it gave none. */
    static Outcome apiErrorOutcome(KynthosApi.ApiException e) {
        String why = SetupText.explainHostPairError(e);
        return Outcome.fail(why != null ? why : "Your PC's screen sharing did not accept this device. Try again.");
    }

    static Outcome outcomeOf(PairingManager.PairState state) {
        switch (state) {
            case PAIRED:
                return Outcome.good();
            case ALREADY_IN_PROGRESS:
                return Outcome.fail("Your PC is connecting another device right now. Wait a minute and try again.");
            case PIN_WRONG:
            case FAILED:
            default:
                return Outcome.fail("Your PC did not accept this device. Try again.");
        }
    }

    /**
     * Polls the PC for a few seconds so it saves the pairing and its auto grant has run before
     * the first game is started. Never a failure by itself: a slow grant only means the first
     * launch may need a moment.
     */
    private static Outcome waitUntilPaired(ComputerManagerService.ComputerManagerBinder binder, String uuid)
            throws InterruptedException {
        CountDownLatch seen = new CountDownLatch(1);
        ComputerManagerListener listener = updated -> {
            if (updated != null && uuid != null && uuid.equals(updated.uuid)
                    && updated.pairState == PairingManager.PairState.PAIRED) {
                seen.countDown();
            }
        };
        binder.startPolling(listener);
        try {
            seen.await(POLL_WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            binder.stopPolling();
        }
        return Outcome.good();
    }
}
