package com.c2monitor;

/** Pure-Java parser for C2 PC-USB bulk packets (64 bytes, EE &lt;cmd&gt; &lt;len&gt; ... checksum FF). */
final class C2UsbProtocol {
    static final class Sample {
        float voltage;
        float current;
        float dPlus;
        float dMinus;
        float cc1;
        float cc2;
    }

    /** One protocol-detection result frame: EE 06 3A <index> <01/00> <ASCII text> <checksum> FF. */
    static final class ProtocolResult {
        int index;
        boolean present;
        String text;
    }

    private C2UsbProtocol() {}

    /** Returns a parsed measurement sample, or null for other/status/invalid packets. */
    static Sample parseMeasurement(byte[] buf, int n) {
        if (buf == null || n < 5) return null;
        if ((buf[0] & 0xFF) != 0xEE) return null;
        int cmd = buf[1] & 0xFF;
        int len = buf[2] & 0xFF;
        if (len > 57 || 3 + len + 2 > n) return null;
        int sum = 0;
        for (int i = 0; i < 3 + len + 1; i++) sum += buf[i] & 0xFF;
        if ((sum & 0xFF) != 0) return null;
        if ((buf[3 + len + 1] & 0xFF) != 0xFF) return null;
        if (cmd != 0x04 || len != 0x39) return null;

        int o = 3;
        long vRaw = (buf[o] & 0xFFL) | ((buf[o + 1] & 0xFFL) << 8) | ((buf[o + 2] & 0xFFL) << 16);
        int cRaw = (buf[o + 12] & 0xFF) | ((buf[o + 13] & 0xFF) << 8) | ((buf[o + 14] & 0xFF) << 16);
        if ((cRaw & 0x800000) != 0) cRaw |= 0xFF000000;
        Sample s = new Sample();
        s.voltage = vRaw / 100000.0f;
        s.current = cRaw / 100000.0f;
        s.dPlus = ((buf[o + 24] & 0xFF) | ((buf[o + 25] & 0xFF) << 8)) / 1000.0f;
        s.dMinus = ((buf[o + 32] & 0xFF) | ((buf[o + 33] & 0xFF) << 8)) / 1000.0f;
        s.cc1 = ((buf[o + 40] & 0xFF) | ((buf[o + 41] & 0xFF) << 8)) / 1000.0f;
        s.cc2 = ((buf[o + 48] & 0xFF) | ((buf[o + 49] & 0xFF) << 8)) / 1000.0f;
        return s;
    }

    /** Parse a frame returned by the USB protocol-detection command (cmd 0x06). */
    static ProtocolResult parseProtocolResult(byte[] buf, int n) {
        if (buf == null || n < 6) return null;
        if ((buf[0] & 0xFF) != 0xEE) return null;
        int cmd = buf[1] & 0xFF;
        int len = buf[2] & 0xFF;
        if (cmd != 0x06 || len < 2 || len > 61) return null;
        if (3 + len + 2 > n) return null;
        int sum = 0;
        for (int i = 0; i < 3 + len + 1; i++) sum += buf[i] & 0xFF;
        if ((sum & 0xFF) != 0) return null;
        if ((buf[3 + len + 1] & 0xFF) != 0xFF) return null;

        ProtocolResult r = new ProtocolResult();
        r.index = buf[3] & 0xFF;
        r.present = (buf[4] & 0xFF) != 0;
        int start = 5, end = 3 + len;
        while (end > start && (buf[end - 1] == 0 || (buf[end - 1] & 0xFF) == 0xFF)) end--;
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            int c = buf[i] & 0xFF;
            if (c == 0) break;
            if (c >= 0x20 && c <= 0x7E) sb.append((char) c);
        }
        r.text = sb.toString().trim();
        return r;
    }

    /**
     * Fallback for cmd 0x06 result frames that fail the strict length/checksum check:
     * still decode idx/present/ASCII text so a single odd frame does not hide a protocol.
     */
    static ProtocolResult parseProtocolResultLenient(byte[] buf, int n) {
        if (buf == null || n < 8) return null;
        if ((buf[0] & 0xFF) != 0xEE || (buf[1] & 0xFF) != 0x06) return null;
        ProtocolResult r = new ProtocolResult();
        r.index = buf[3] & 0xFF;
        r.present = (buf[4] & 0xFF) != 0;
        int end = Math.min(n, 61);
        StringBuilder sb = new StringBuilder();
        for (int i = 5; i < end; i++) {
            int c = buf[i] & 0xFF;
            if (c == 0) break;
            if (c >= 0x20 && c <= 0x7E) sb.append((char) c);
        }
        r.text = sb.toString().trim();
        return r.text.isEmpty() ? null : r;
    }

    /** Build a valid 64-byte command packet from a meaningful frame. */
    static byte[] padCommand(byte[] frame) {
        byte[] buf = new byte[64];
        System.arraycopy(frame, 0, buf, 0, Math.min(frame.length, 64));
        return buf;
    }

    static byte[] startCommand() {
        return new byte[]{(byte) 0xEE, 0x04, 0x02, 0x01, 0x00, 0x0B, (byte) 0xFF};
    }

    /** USB protocol detection command (about 1 minute, switches/negotiates the power supply). */
    static byte[] detectCommand() {
        return new byte[]{(byte) 0xEE, 0x06, 0x04, 0x01, 0x00, 0x00, 0x00, 0x07, (byte) 0xFF};
    }

    /** Read-only device info / status snapshot (cmd 0x01); the official PC app also sends this at startup. */
    static byte[] infoCommand() {
        return new byte[]{(byte) 0xEE, 0x01, 0x02, 0x00, 0x00, 0x0F, (byte) 0xFF};
    }

    /** Read-only ping / ACK probe (cmd 0x20). */
    static byte[] pingCommand() {
        return C2Pd.frame(0x20, 0);
    }
}