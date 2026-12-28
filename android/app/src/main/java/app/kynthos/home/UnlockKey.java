package app.kynthos.home;

import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.spec.ECGenParameterSpec;

/**
 * This phone's unlock key, one per PC. It lives in the Android Keystore, never leaves it, needs a strong fingerprint
 * (or face) for every single use, and dies when the phone's fingerprints change.
 */
final class UnlockKey {
    enum Can { YES, NO_FINGERPRINT, NOT_ON_THIS_PHONE }

    interface Answer {
        /** On the main thread: the signature the fingerprint released, or null when the person closed the question. */
        void done(Signature released, String problem);
    }

    private static final String STORE = "AndroidKeyStore";
    private static final String ALIAS = "kynthos_unlock_";

    private UnlockKey() {}

    /** Keys that ask for a strong fingerprint every time need Android 11. */
    static Can can(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Can.NOT_ON_THIS_PHONE;
        BiometricManager m = c.getSystemService(BiometricManager.class);
        int answer = m == null ? BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
                : m.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        if (answer == BiometricManager.BIOMETRIC_SUCCESS) return Can.YES;
        return answer == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ? Can.NO_FINGERPRINT : Can.NOT_ON_THIS_PHONE;
    }

    /** A signature waiting for the fingerprint, with the public key it belongs to. */
    static final class Ready {
        final Signature signature;
        final byte[] publicKey;
        /** The old key died because the phone's fingerprints changed, and this is a new one. */
        final boolean replaced;

        Ready(Signature signature, byte[] publicKey, boolean replaced) {
            this.signature = signature;
            this.publicKey = publicKey;
            this.replaced = replaced;
        }
    }

    /** Opens the key for this PC, making it the first time and again after the fingerprints changed. */
    @TargetApi(Build.VERSION_CODES.R)
    static Ready open(String pcId) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(STORE);
        store.load(null);
        String alias = ALIAS + pcId;
        boolean known = store.containsAlias(alias);
        if (known) {
            try {
                return open(store, alias, false);
            } catch (KeyPermanentlyInvalidatedException | java.security.UnrecoverableKeyException e) {
                store.deleteEntry(alias);
            }
        }
        create(alias);
        return open(store, alias, known);
    }

    private static Ready open(KeyStore store, String alias, boolean replaced) throws GeneralSecurityException {
        PrivateKey key = (PrivateKey) store.getKey(alias, null);
        Certificate certificate = store.getCertificate(alias);
        if (key == null || certificate == null) throw new java.security.UnrecoverableKeyException("no key");
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(key);
        return new Ready(s, certificate.getPublicKey().getEncoded(), replaced);
    }

    /** The number to compare with the PC's, or "" while this phone has no key yet. */
    static String checkNumber(String pcId) {
        try {
            KeyStore store = KeyStore.getInstance(STORE);
            store.load(null);
            Certificate c = store.getCertificate(ALIAS + pcId);
            return c == null ? "" : UnlockProof.checkNumber(c.getPublicKey().getEncoded());
        } catch (GeneralSecurityException | IOException e) {
            android.util.Log.w("UnlockKey", "could not read the key", e);
            return "";
        }
    }

    @TargetApi(Build.VERSION_CODES.R)
    private static void create(String alias) throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE);
        g.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true)
                .build());
        g.generateKeyPair();
    }

    /** Android's own fingerprint question. Call on the main thread. */
    @TargetApi(Build.VERSION_CODES.R)
    static void ask(Activity a, String pcName, Signature signature, CancellationSignal cancel, Answer answer) {
        BiometricPrompt prompt = new BiometricPrompt.Builder(a)
                .setTitle("Confirm your fingerprint")
                .setDescription("Kynthos needs your fingerprint before creating a one-time pass for " + pcName + ".")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButton("Cancel", a.getMainExecutor(), (d, w) -> answer.done(null, null))
                .build();
        prompt.authenticate(new BiometricPrompt.CryptoObject(signature), cancel, a.getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        BiometricPrompt.CryptoObject o = result.getCryptoObject();
                        answer.done(o == null ? null : o.getSignature(), null);
                    }

                    @Override
                    public void onAuthenticationError(int code, CharSequence text) {
                        boolean closed = code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                                || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED;
                        answer.done(null, closed || text == null ? null : text.toString());
                    }
                });
    }
}
