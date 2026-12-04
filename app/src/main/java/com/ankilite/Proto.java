package com.ankilite;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Minimal protobuf reader, enough for Anki's notetype/template/media messages. */
final class Proto {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final byte[] b;
    private int p;
    private final int end;
    int tag;
    int wire;

    Proto(byte[] b) {
        this.b = b;
        this.p = 0;
        this.end = b == null ? 0 : b.length;
    }

    boolean next() {
        if (b == null || p >= end) return false;
        long k = readVarint();
        tag = (int) (k >>> 3);
        wire = (int) (k & 7);
        return true;
    }

    long readVarint() {
        long r = 0;
        int s = 0;
        while (true) {
            int x = b[p++] & 0xff;
            r |= (long) (x & 0x7f) << s;
            if (x < 0x80) return r;
            s += 7;
        }
    }

    byte[] readBytes() {
        int n = (int) readVarint();
        byte[] o = Arrays.copyOfRange(b, p, p + n);
        p += n;
        return o;
    }

    void skip() {
        switch (wire) {
            case 0: readVarint(); break;
            case 1: p += 8; break;
            case 2: { int n = (int) readVarint(); p += n; break; }
            case 5: p += 4; break;
            default: throw new IllegalStateException("Unsupported protobuf wire type " + wire);
        }
    }

    static long varint(byte[] msg, int field, long def) {
        Proto r = new Proto(msg);
        long v = def;
        while (r.next()) {
            if (r.tag == field && r.wire == 0) v = r.readVarint();
            else r.skip();
        }
        return v;
    }

    static String str(byte[] msg, int field, String def) {
        Proto r = new Proto(msg);
        String v = def;
        while (r.next()) {
            if (r.tag == field && r.wire == 2) v = new String(r.readBytes(), UTF8);
            else r.skip();
        }
        return v;
    }

    static List<byte[]> repeated(byte[] msg, int field) {
        Proto r = new Proto(msg);
        List<byte[]> out = new ArrayList<>();
        while (r.next()) {
            if (r.tag == field && r.wire == 2) out.add(r.readBytes());
            else r.skip();
        }
        return out;
    }
}
