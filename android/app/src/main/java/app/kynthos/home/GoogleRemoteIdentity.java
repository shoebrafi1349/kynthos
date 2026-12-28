package app.kynthos.home;

import android.content.Context;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.X500NameBuilder;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * This phone's identity towards the TV: a self-signed certificate and its private key, plus the
 * TV's own certificate once the phone has seen it (pinned, so a stranger cannot pose as the TV).
 * Everything sits in files in the app's private folder, never in shared prefs and never in the
 * repo. Writes go to a ".new" sibling first and are then swapped in.
 */
final class GoogleRemoteIdentity {
    private static final String DIR = "atv_remote";
    private static final String KEY_FILE = "client.key";
    private static final String CERT_FILE = "client.crt";
    private static final String PIN_FILE = "tv.crt";
    private static final String PAIRED_FILE = "paired";
    private static final int KEY_BITS = 2048;
    private static final int VALID_YEARS = 10;
    private static final long SERIAL = 1000;

    private final File dir;
    private PrivateKey key;
    private X509Certificate cert;

    GoogleRemoteIdentity(File dir) {
        this.dir = dir;
    }

    static GoogleRemoteIdentity of(Context c) {
        return new GoogleRemoteIdentity(new File(c.getFilesDir(), DIR));
    }

    /** True once a pairing finished and the phone's certificate is still there. */
    synchronized boolean isPaired() {
        return new File(dir, PAIRED_FILE).exists() && new File(dir, KEY_FILE).exists() && new File(dir, CERT_FILE).exists();
    }

    synchronized void markPaired() throws IOException {
        write(PAIRED_FILE, new byte[]{1});
    }

    /** Makes the phone's key and certificate if they are not there yet (takes a second or two). */
    synchronized void ensureClient() throws IOException, GeneralSecurityException {
        if (new File(dir, KEY_FILE).exists() && new File(dir, CERT_FILE).exists()) return;
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(KEY_BITS);
        KeyPair pair = gen.generateKeyPair();
        byte[] certDer = selfSigned(pair);
        delete(PAIRED_FILE);
        write(KEY_FILE, pair.getPrivate().getEncoded());
        write(CERT_FILE, certDer);
        key = null;
        cert = null;
    }

    private static byte[] selfSigned(KeyPair pair) throws IOException, GeneralSecurityException {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, -1);
        Date from = cal.getTime();
        cal.add(Calendar.YEAR, VALID_YEARS);
        Date to = cal.getTime();
        X500Name name = new X500NameBuilder(BCStyle.INSTANCE).addRDN(BCStyle.CN, "Kynthos").build();
        X509v3CertificateBuilder builder = new X509v3CertificateBuilder(name, BigInteger.valueOf(SERIAL), from, to, Locale.ENGLISH,
                name, SubjectPublicKeyInfo.getInstance(pair.getPublic().getEncoded()));
        builder.addExtension(Extension.basicConstraints, false, new BasicConstraints(0));
        builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(new GeneralName(GeneralName.dNSName, "kynthos")));
        try {
            ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA").build(pair.getPrivate());
            return builder.build(signer).getEncoded();
        } catch (org.bouncycastle.operator.OperatorCreationException e) {
            throw new GeneralSecurityException(e);
        }
    }

    synchronized PrivateKey key() throws IOException, GeneralSecurityException {
        if (key == null) key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(read(KEY_FILE)));
        return key;
    }

    synchronized X509Certificate cert() throws IOException, GeneralSecurityException {
        if (cert == null) cert = parse(read(CERT_FILE));
        return cert;
    }

    static X509Certificate parse(byte[] der) throws GeneralSecurityException {
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
    }

    /** The TV's certificate as first seen on the control connection, or null before that. */
    synchronized byte[] pinned() {
        try {
            return new File(dir, PIN_FILE).exists() ? read(PIN_FILE) : null;
        } catch (IOException e) {
            return null;
        }
    }

    synchronized void savePin(byte[] der) throws IOException {
        write(PIN_FILE, der);
    }

    synchronized void forgetPin() {
        delete(PIN_FILE);
    }

    /** Forgets that the phone is paired (the certificate stays, so the next pairing is quick). */
    synchronized void forgetPaired() {
        delete(PAIRED_FILE);
        delete(PIN_FILE);
    }

    private byte[] read(String name) throws IOException {
        File f = new File(dir, name);
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int got = 0;
            while (got < b.length) {
                int n = in.read(b, got, b.length - got);
                if (n < 0) throw new IOException("short read of " + name);
                got += n;
            }
        }
        return b;
    }

    private void write(String name, byte[] data) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot make " + dir);
        File fresh = new File(dir, name + ".new");
        try (FileOutputStream out = new FileOutputStream(fresh)) {
            out.write(data);
            out.getFD().sync();
        }
        File target = new File(dir, name);
        if (!fresh.renameTo(target)) {
            // Some file systems will not rename over an existing file.
            if (target.exists() && !target.delete()) throw new IOException("cannot replace " + name);
            if (!fresh.renameTo(target)) throw new IOException("cannot save " + name);
        }
    }

    private void delete(String name) {
        File f = new File(dir, name);
        if (f.exists() && !f.delete()) f.deleteOnExit();
    }
}
