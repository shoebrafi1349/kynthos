package app.kynthos.home;

import app.kynthos.home.GoogleRemoteProto.Fields;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * The control connection to the TV (port 6466): opens it, answers the TV's setup messages and its
 * pings, remembers whether the TV is awake, and sends keys and app links. One connection is kept
 * open between presses (a new TLS session for every key would be slow) and closed again after a
 * minute and a half without use. Methods that talk are blocking: call them off the main thread.
 */
final class GoogleRemoteLink {
    static final int PORT = 6466;
    /** Normally 4 s; the relay fallback shortens it to 800 ms so a phone that is away gives up on the home path quickly. */
    static volatile int connectMs = 4000;
    private static final int READY_MS = 6000;
    /** The TV pings every 5 seconds, so a quiet socket this long is dead. */
    private static final int READ_MS = 8000;
    private static final long DEAD_MS = 25000;
    private static final long IDLE_CLOSE_MS = 90000;

    /** The TV did not accept this phone's certificate: the phone has to be paired again. */
    static final class PairingNeeded extends IOException {
        PairingNeeded(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final GoogleRemoteIdentity identity;
    private final Object writeLock = new Object();
    private SSLSocket socket;
    private OutputStream out;
    private String host = "";
    private int features;
    private volatile boolean ready;
    private volatile boolean on;
    private volatile GoogleRemoteMessages.Volume volume;
    private volatile long lastUse;
    private volatile long lastRead;

    GoogleRemoteLink(GoogleRemoteIdentity identity) {
        this.identity = identity;
    }

    boolean isOn() {
        return on;
    }

    GoogleRemoteMessages.Volume volume() {
        return volume;
    }

    /** Makes sure there is a live connection to {@code address} that has finished its setup. */
    synchronized void connect(String address) throws IOException {
        if (ready && socket != null && !socket.isClosed() && address.equals(host)) {
            lastUse = System.currentTimeMillis();
            return;
        }
        close();
        host = address;
        SSLSocket s;
        try {
            s = GoogleRemoteTls.open(identity, address, PORT, connectMs, READY_MS, true);
        } catch (SSLException e) {
            throw new PairingNeeded("The TV did not accept the connection", e);
        } catch (GeneralSecurityException e) {
            throw new IOException("Could not set up the secure connection", e);
        }
        socket = s;
        out = s.getOutputStream();
        features = 0;
        on = false;
        lastRead = System.currentTimeMillis();
        try {
            waitUntilReady(s.getInputStream());
        } catch (IOException e) {
            close();
            throw e;
        }
        lastUse = System.currentTimeMillis();
        s.setSoTimeout(READ_MS);
        Thread t = new Thread(() -> readLoop(s), "kynthos-tv-remote");
        t.setDaemon(true);
        t.start();
    }

    private void waitUntilReady(InputStream in) throws IOException {
        long deadline = System.currentTimeMillis() + READY_MS;
        while (!ready) {
            if (System.currentTimeMillis() > deadline) throw new SocketTimeoutException("The TV did not finish setting up");
            byte[] raw;
            try {
                raw = GoogleRemoteProto.readFrame(in);
            } catch (SSLException e) {
                throw new PairingNeeded("The TV did not accept the connection", e);
            }
            if (raw == null) throw new IOException("The TV closed the connection");
            handle(raw);
        }
    }

    private void readLoop(SSLSocket s) {
        try {
            InputStream in = s.getInputStream();
            while (!s.isClosed()) {
                try {
                    byte[] raw = GoogleRemoteProto.readFrame(in);
                    if (raw == null) break;
                    lastRead = System.currentTimeMillis();
                    handle(raw);
                } catch (SocketTimeoutException quiet) {
                    long now = System.currentTimeMillis();
                    if (now - lastRead > DEAD_MS || now - lastUse > IDLE_CLOSE_MS) break;
                }
            }
        } catch (IOException ignored) {
            // The connection ended; the next press opens a new one.
        } finally {
            closeIfCurrent(s);
        }
    }

    /** Answers the TV's housekeeping messages and notes its state. */
    private void handle(byte[] raw) throws IOException {
        Fields msg;
        try {
            msg = Fields.parse(raw);
        } catch (IllegalArgumentException e) {
            return;
        }
        if (msg.has(GoogleRemoteMessages.R_CONFIGURE)) {
            features = GoogleRemoteMessages.offeredFeatures(msg) & GoogleRemoteMessages.WANTED_FEATURES;
            send(GoogleRemoteMessages.configureReply(features));
        } else if (msg.has(GoogleRemoteMessages.R_SET_ACTIVE)) {
            send(GoogleRemoteMessages.setActiveReply(features));
        } else if (msg.has(GoogleRemoteMessages.R_PING_REQUEST)) {
            send(GoogleRemoteMessages.pingResponse(GoogleRemoteMessages.pingValue(msg)));
        } else if (msg.has(GoogleRemoteMessages.R_START)) {
            Boolean started = GoogleRemoteMessages.started(msg);
            on = started != null && started;
            ready = true;
        } else if (msg.has(GoogleRemoteMessages.R_VOLUME)) {
            volume = GoogleRemoteMessages.volume(msg);
        }
    }

    void sendKey(int keyCode) throws IOException {
        lastUse = System.currentTimeMillis();
        send(GoogleRemoteMessages.keyInject(keyCode));
    }

    /** Key down or key up on its own: a real long press, which the TV treats as holding the key. */
    void sendKeyHold(int keyCode, boolean down) throws IOException {
        lastUse = System.currentTimeMillis();
        send(GoogleRemoteMessages.keyInject(keyCode, down
                ? GoogleRemoteMessages.DIRECTION_START_LONG : GoogleRemoteMessages.DIRECTION_END_LONG));
    }

    void launch(String appLink) throws IOException {
        lastUse = System.currentTimeMillis();
        send(GoogleRemoteMessages.appLaunch(appLink));
    }

    private void send(byte[] message) throws IOException {
        OutputStream o = out;
        if (o == null) throw new IOException("Not connected");
        synchronized (writeLock) {
            o.write(GoogleRemoteProto.frame(message));
            o.flush();
        }
    }

    synchronized void close() {
        closeSocket(socket);
        socket = null;
        out = null;
        ready = false;
    }

    private synchronized void closeIfCurrent(SSLSocket s) {
        if (socket == s) {
            socket = null;
            out = null;
            ready = false;
        }
        closeSocket(s);
    }

    private static void closeSocket(SSLSocket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
            // Nothing left to clean up.
        }
    }
}
