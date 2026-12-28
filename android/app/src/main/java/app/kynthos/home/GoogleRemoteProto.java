package app.kynthos.home;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The little of Protocol Buffers the TV's remote service needs: varints and length-delimited
 * fields, no library. {@link Out} writes a message (call the fields in ascending order and the
 * bytes match what the official library writes), {@link Fields} reads one, and {@link #frame} /
 * {@link #readFrame} add and remove the varint length in front of every message on the wire.
 */
final class GoogleRemoteProto {
    /** No message from the TV is anywhere near this; a bigger length means the stream is corrupt. */
    static final int MAX_MESSAGE = 1 << 20;

    private static final int WIRE_VARINT = 0;
    private static final int WIRE_FIXED64 = 1;
    private static final int WIRE_BYTES = 2;
    private static final int WIRE_FIXED32 = 5;
    private static final int MAX_VARINT_BYTES = 10;

    private GoogleRemoteProto() {}

    /** Builds one message. */
    static final class Out {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        Out varint(int field, long value) {
            writeVarint(bytes, ((long) field << 3) | WIRE_VARINT);
            writeVarint(bytes, value);
            return this;
        }

        Out bytes(int field, byte[] value) {
            writeVarint(bytes, ((long) field << 3) | WIRE_BYTES);
            writeVarint(bytes, value.length);
            bytes.write(value, 0, value.length);
            return this;
        }

        Out string(int field, String value) {
            return bytes(field, value.getBytes(StandardCharsets.UTF_8));
        }

        Out message(int field, Out inner) {
            return bytes(field, inner.toBytes());
        }

        byte[] toBytes() {
            return bytes.toByteArray();
        }
    }

    /** One parsed message: every field number with the values it carried (Long or byte[]). */
    static final class Fields {
        private final Map<Integer, List<Object>> values = new HashMap<>();

        /** @throws IllegalArgumentException when the bytes are not a well formed message */
        static Fields parse(byte[] data) {
            Fields f = new Fields();
            int[] pos = {0};
            while (pos[0] < data.length) {
                long tag = readVarint(data, pos);
                int field = (int) (tag >>> 3);
                int wire = (int) (tag & 7);
                Object value;
                switch (wire) {
                    case WIRE_VARINT:
                        value = readVarint(data, pos);
                        break;
                    case WIRE_BYTES: {
                        long len = readVarint(data, pos);
                        if (len < 0 || len > data.length - pos[0]) throw new IllegalArgumentException("field runs past the end");
                        byte[] b = new byte[(int) len];
                        System.arraycopy(data, pos[0], b, 0, b.length);
                        pos[0] += b.length;
                        value = b;
                        break;
                    }
                    case WIRE_FIXED64:
                        pos[0] += 8;
                        value = null;
                        break;
                    case WIRE_FIXED32:
                        pos[0] += 4;
                        value = null;
                        break;
                    default:
                        throw new IllegalArgumentException("unknown wire type " + wire);
                }
                if (pos[0] > data.length) throw new IllegalArgumentException("field runs past the end");
                if (value != null) f.values.computeIfAbsent(field, k -> new ArrayList<>()).add(value);
            }
            return f;
        }

        boolean has(int field) {
            return values.containsKey(field);
        }

        /** The last value of a varint field, or {@code def} when it is absent or not a varint. */
        long varint(int field, long def) {
            List<Object> l = values.get(field);
            if (l == null) return def;
            Object last = l.get(l.size() - 1);
            return last instanceof Long ? (Long) last : def;
        }

        byte[] bytes(int field) {
            List<Object> l = values.get(field);
            if (l == null) return null;
            Object last = l.get(l.size() - 1);
            return last instanceof byte[] ? (byte[]) last : null;
        }

        String string(int field) {
            byte[] b = bytes(field);
            return b == null ? "" : new String(b, StandardCharsets.UTF_8);
        }

        /** The nested message at {@code field}, or null when it is absent. */
        Fields message(int field) {
            byte[] b = bytes(field);
            return b == null ? null : parse(b);
        }
    }

    /** The message with its length in front, as it goes on the wire. */
    static byte[] frame(byte[] message) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(message.length + 5);
        writeVarint(out, message.length);
        out.write(message, 0, message.length);
        return out.toByteArray();
    }

    /**
     * Reads one framed message. Returns null when the stream ended cleanly before a new message.
     * @throws IOException on a cut-off or oversized message
     */
    static byte[] readFrame(InputStream in) throws IOException {
        long len = 0;
        int shift = 0;
        for (int i = 0; i < MAX_VARINT_BYTES; i++) {
            int b = in.read();
            if (b < 0) {
                if (i == 0) return null;
                throw new IOException("cut off in the message length");
            }
            len |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                if (len < 0 || len > MAX_MESSAGE) throw new IOException("message too long: " + len);
                byte[] msg = new byte[(int) len];
                int got = 0;
                while (got < msg.length) {
                    int n = in.read(msg, got, msg.length - got);
                    if (n < 0) throw new IOException("cut off in a message");
                    got += n;
                }
                return msg;
            }
            shift += 7;
        }
        throw new IOException("bad message length");
    }

    static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0) {
            out.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        out.write((int) v);
    }

    /** Reads a varint at {@code pos[0]} and moves it past. */
    static long readVarint(byte[] data, int[] pos) {
        long result = 0;
        int shift = 0;
        for (int i = 0; i < MAX_VARINT_BYTES; i++) {
            if (pos[0] >= data.length) throw new IllegalArgumentException("varint runs past the end");
            int b = data[pos[0]++];
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return result;
            shift += 7;
        }
        throw new IllegalArgumentException("varint too long");
    }
}
