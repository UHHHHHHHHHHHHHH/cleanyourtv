package com.gathin.tvremote;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** The few protobuf wire-format pieces the Android TV Remote protocol needs, without the protobuf library. */
final class Proto {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    Proto varint(int field, long value) {
        writeVarint(out, (long) field << 3);
        writeVarint(out, value);
        return this;
    }

    Proto bytes(int field, byte[] value) {
        writeVarint(out, (long) field << 3 | 2);
        writeVarint(out, value.length);
        out.write(value, 0, value.length);
        return this;
    }

    Proto string(int field, String value) {
        return bytes(field, value.getBytes(StandardCharsets.UTF_8));
    }

    Proto message(int field, Proto value) {
        return bytes(field, value.toBytes());
    }

    byte[] toBytes() {
        return out.toByteArray();
    }

    /** Sends this as one message, behind its length as a varint. */
    void send(OutputStream to) throws IOException {
        byte[] body = toBytes();
        ByteArrayOutputStream framed = new ByteArrayOutputStream(body.length + 5);
        writeVarint(framed, body.length);
        framed.write(body, 0, body.length);
        to.write(framed.toByteArray());
        to.flush();
    }

    static byte[] receive(InputStream in) throws IOException {
        int length = (int) readVarint(in);
        if (length < 0 || length > 1 << 20) throw new IOException("message of " + length + " bytes");
        byte[] body = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(body, read, length - read);
            if (n < 0) throw new EOFException();
            read += n;
        }
        return body;
    }

    private static void writeVarint(ByteArrayOutputStream to, long value) {
        while ((value & ~0x7FL) != 0) {
            to.write((int) (value & 0x7F) | 0x80);
            value >>>= 7;
        }
        to.write((int) value);
    }

    private static long readVarint(InputStream in) throws IOException {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            int b = in.read();
            if (b < 0) throw new EOFException();
            value |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return value;
        }
        throw new IOException("varint too long");
    }

    /** Reads the fields of one message: varints as their value, length-delimited ones as their bytes. */
    static final class Reader {
        private final byte[] data;
        private int at;
        int field;
        long value;
        byte[] bytes;

        Reader(byte[] data) {
            this.data = data;
        }

        boolean next() {
            if (at >= data.length) return false;
            long tag = varint();
            field = (int) (tag >>> 3);
            bytes = null;
            switch ((int) (tag & 7)) {
                case 0: value = varint(); break;
                case 1: at += 8; break;
                case 2: {
                    int length = (int) varint();
                    bytes = new byte[length];
                    System.arraycopy(data, at, bytes, 0, length);
                    at += length;
                    break;
                }
                case 5: at += 4; break;
                default: at = data.length; return false;
            }
            return true;
        }

        static long first(byte[] message, int field, long fallback) {
            if (message == null) return fallback;
            Reader r = new Reader(message);
            while (r.next()) if (r.field == field && r.bytes == null) return r.value;
            return fallback;
        }

        private long varint() {
            long v = 0;
            for (int shift = 0; shift < 64 && at < data.length; shift += 7) {
                int b = data[at++] & 0xFF;
                v |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
            }
            return v;
        }
    }
}
