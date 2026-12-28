package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.CancellationSignal;

import java.io.IOException;
import java.security.Signature;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/** The real phone and PC behind {@link WakeRun}. Used on the run's own thread. */
final class WakePc implements WakeRun.Pc {
    private static final String PREFS = "kynthos_wake_unlock";
    private static final String ALLOWED = "allowed_";

    private final Activity a;
    private final String pcId;
    private final String pcName;
    private final KynthosConfig config;
    private final KynthosApi quick;
    private final UnlockClient client;
    private final CancellationSignal cancel = new CancellationSignal();
    private String answeredPcId = "";
    private Signature released;
    private boolean replaced;

    WakePc(Activity a, KynthosConfig config, String pcId, String pcName) {
        this.a = a;
        this.config = config;
        this.pcId = pcId;
        this.pcName = pcName;
        quick = KynthosApi.quick(config);
        client = new UnlockClient(new KynthosApi(config));
    }

    /** Closes an open fingerprint question. */
    void stop() {
        cancel.cancel();
    }

    static void rememberAllowed(Context c, String pcId, boolean allowed) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        p.edit().putBoolean(ALLOWED + pcId, allowed).apply();
    }

    @Override
    public boolean answers() {
        try {
            KynthosApi.Status s = quick.status();
            answeredPcId = s.pc_id == null ? "" : s.pc_id;
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public void sendWake() {
        KynthosWake.send(a);
    }

    @Override
    public boolean hostReady() {
        try {
            return quick.status().apollo_reachable;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public UnlockClient.View view() throws IOException {
        return remember(client.view());
    }

    private UnlockClient.View remember(UnlockClient.View v) {
        rememberAllowed(a, pcId, v.setUp && v.allowed);
        return v;
    }

    @Override
    public UnlockKey.Can canProve() {
        return UnlockKey.can(a);
    }

    @Override
    public UnlockClient.View register() throws Exception {
        UnlockKey.Ready key = UnlockKey.open(pcId);
        replaced |= key.replaced;
        return remember(client.register(UnlockProof.hex(key.publicKey)));
    }

    @Override
    public boolean wasAllowed() {
        return a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ALLOWED + pcId, false);
    }

    @Override
    public boolean keyReplaced() {
        return replaced;
    }

    @Override
    public WakeRun.Finger askFinger() throws Exception {
        UnlockKey.Ready key = UnlockKey.open(pcId);
        replaced |= key.replaced;
        // A new key means the PC has to allow this phone again first: a fingerprint now would be for nothing.
        if (key.replaced) {
            rememberAllowed(a, pcId, false);
            return WakeRun.Finger.OK;
        }
        CountDownLatch answered = new CountDownLatch(1);
        AtomicReference<String> problem = new AtomicReference<>();
        a.runOnUiThread(() -> {
            try {
                UnlockKey.ask(a, pcName, key.signature, cancel, (signature, why) -> {
                    released = signature;
                    problem.set(why);
                    answered.countDown();
                });
            } catch (RuntimeException e) {
                problem.set("Android did not ask for the fingerprint. Try again.");
                android.util.Log.w("WakePc", "no fingerprint question", e);
                answered.countDown();
            }
        });
        answered.await();
        if (released != null) return WakeRun.Finger.OK;
        if (problem.get() == null) return WakeRun.Finger.CANCELLED;
        throw new IOException(problem.get());
    }

    @Override
    public UnlockClient.Challenge challenge(String purpose) throws IOException {
        return client.challenge(purpose);
    }

    @Override
    public UnlockClient.Attempt unlock(UnlockClient.Challenge c, String purpose) throws Exception {
        Signature s = released;
        released = null;
        if (s == null) throw new IOException("The fingerprint is needed again. Try once more.");
        // The PC this phone was paired with; an old pairing did not keep its id, so then the one that answered.
        String pc = config.hostId == null || config.hostId.isEmpty() ? answeredPcId : config.hostId;
        s.update(UnlockProof.bytes(UnlockProof.message(pc, c.phoneId, purpose, c.challenge)));
        return client.unlock(c.challenge, UnlockProof.hex(s.sign()));
    }

    @Override
    public void woke() throws IOException {
        client.woke(false);
    }

    @Override
    public long now() {
        return android.os.SystemClock.elapsedRealtime();
    }

    @Override
    public void sleep(long ms) throws InterruptedException {
        Thread.sleep(ms);
    }
}
