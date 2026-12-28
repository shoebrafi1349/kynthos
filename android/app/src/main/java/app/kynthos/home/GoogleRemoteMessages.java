package app.kynthos.home;

import app.kynthos.home.GoogleRemoteProto.Fields;
import app.kynthos.home.GoogleRemoteProto.Out;

/**
 * The messages of the TV's own remote protocol ("Android TV remote v2"), with the field numbers of
 * its two .proto files: the pairing messages (port 6467, wrapped in an outer message that carries a
 * protocol version and a status) and the remote messages (port 6466). Pure: bytes in, bytes out.
 */
final class GoogleRemoteMessages {
    static final int PROTOCOL_VERSION = 2;
    static final int STATUS_OK = 200;
    static final String SERVICE_NAME = "atvremote";

    // Pairing: which part of the outer message came back.
    static final int PAIR_REQUEST_ACK = 11;
    static final int PAIR_OPTIONS = 20;
    static final int PAIR_CONFIGURATION_ACK = 31;
    static final int PAIR_SECRET_ACK = 41;

    private static final int ENCODING_HEX = 3;
    private static final int SYMBOL_LENGTH = 6;
    private static final int ROLE_INPUT = 1;

    // Remote: field numbers of the outer RemoteMessage.
    static final int R_CONFIGURE = 1;
    static final int R_SET_ACTIVE = 2;
    static final int R_PING_REQUEST = 8;
    static final int R_PING_RESPONSE = 9;
    static final int R_KEY_INJECT = 10;
    static final int R_START = 40;
    static final int R_VOLUME = 50;
    static final int R_APP_LINK = 90;

    /** The key press direction that is a whole press and release. */
    static final int DIRECTION_SHORT = 3;
    /** A key held down (the TV starts a long press) and let go. */
    static final int DIRECTION_START_LONG = 1;
    static final int DIRECTION_END_LONG = 2;

    // Features the phone asks for (the TV answers with the ones it has): ping, keys, power, volume, app links.
    static final int FEATURE_PING = 1;
    static final int FEATURE_KEY = 2;
    static final int FEATURE_POWER = 32;
    static final int FEATURE_VOLUME = 64;
    static final int FEATURE_APP_LINK = 512;
    static final int WANTED_FEATURES = FEATURE_PING | FEATURE_KEY | FEATURE_POWER | FEATURE_VOLUME | FEATURE_APP_LINK;

    private GoogleRemoteMessages() {}

    // ---------------------------------------------------------------- Pairing

    private static Out outer() {
        return new Out().varint(1, PROTOCOL_VERSION).varint(2, STATUS_OK);
    }

    static byte[] pairingRequest(String clientName) {
        return outer().message(10, new Out().string(1, SERVICE_NAME).string(2, clientName)).toBytes();
    }

    private static Out encoding() {
        return new Out().varint(1, ENCODING_HEX).varint(2, SYMBOL_LENGTH);
    }

    /** "I can type a 6 character hex code." */
    static byte[] pairingOptions() {
        return outer().message(20, new Out().message(1, encoding()).varint(3, ROLE_INPUT)).toBytes();
    }

    static byte[] pairingConfiguration() {
        return outer().message(30, new Out().message(1, encoding()).varint(2, ROLE_INPUT)).toBytes();
    }

    static byte[] pairingSecret(byte[] secret) {
        return outer().message(40, new Out().bytes(1, secret)).toBytes();
    }

    /** The status of a pairing reply; 0 when the field is missing. */
    static int pairingStatus(Fields outer) {
        return (int) outer.varint(2, 0);
    }

    /** Which step a pairing reply answers: one of the PAIR_ constants, or 0. */
    static int pairingKind(Fields outer) {
        int[] kinds = {PAIR_REQUEST_ACK, PAIR_OPTIONS, PAIR_CONFIGURATION_ACK, PAIR_SECRET_ACK};
        for (int k : kinds) if (outer.has(k)) return k;
        return 0;
    }

    // ---------------------------------------------------------------- Remote

    static byte[] keyInject(int keyCode) {
        return keyInject(keyCode, DIRECTION_SHORT);
    }

    static byte[] keyInject(int keyCode, int direction) {
        return new Out().message(R_KEY_INJECT, new Out().varint(1, keyCode).varint(2, direction)).toBytes();
    }

    static byte[] appLaunch(String appLink) {
        return new Out().message(R_APP_LINK, new Out().string(1, appLink)).toBytes();
    }

    /** The reply to the TV's own configure message: the features both sides have, and who we are. */
    static byte[] configureReply(int features) {
        Out deviceInfo = new Out().varint(3, 1).string(4, "1").string(5, SERVICE_NAME).string(6, "1.0.0");
        return new Out().message(R_CONFIGURE, new Out().varint(1, features).message(2, deviceInfo)).toBytes();
    }

    static byte[] setActiveReply(int features) {
        return new Out().message(R_SET_ACTIVE, new Out().varint(1, features)).toBytes();
    }

    static byte[] pingResponse(long value) {
        return new Out().message(R_PING_RESPONSE, new Out().varint(1, value)).toBytes();
    }

    /** The features the TV offers in its configure message. */
    static int offeredFeatures(Fields msg) {
        Fields cfg = msg.message(R_CONFIGURE);
        return cfg == null ? 0 : (int) cfg.varint(1, 0);
    }

    static long pingValue(Fields msg) {
        Fields ping = msg.message(R_PING_REQUEST);
        return ping == null ? 0 : ping.varint(1, 0);
    }

    /** True or false from the TV's start message (whether it is awake); null when the message is not one. */
    static Boolean started(Fields msg) {
        Fields s = msg.message(R_START);
        return s == null ? null : s.varint(1, 0) != 0;
    }

    /** The TV's volume as sent; null when the message is not a volume message. */
    static Volume volume(Fields msg) {
        Fields v = msg.message(R_VOLUME);
        if (v == null) return null;
        return new Volume((int) v.varint(7, 0), (int) v.varint(6, 0), v.varint(8, 0) != 0);
    }

    static final class Volume {
        final int level;
        final int max;
        final boolean muted;

        Volume(int level, int max, boolean muted) {
            this.level = level;
            this.max = max;
            this.muted = muted;
        }
    }
}
