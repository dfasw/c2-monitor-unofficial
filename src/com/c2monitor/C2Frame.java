package com.c2monitor;

/** Parsed 205-byte realtime frame: DF 0A 03 04 C7 <199-byte payload> <checksum>. */
public final class C2Frame {
    public static final int HEADER_LEN = 5;

    public String protocol;
    public String maxPowerText;
    public String srcText;
    public String posText;
    public String ppsText;
    public String ppsCurrentText;
    public final int sampleRateField;
    public final float[] voltage = new float[10];
    public final float[] current = new float[10];
    public final float[] dPlus = new float[10];
    public final float[] dMinus = new float[10];
    public final float[] cc1 = new float[10];
    public final float[] cc2 = new float[10];
    public int direction;
    public int temperature;
    /** True for frames synthesized from 10 USB bulk packets (no protocol/temp fields in USB stream). */
    public final boolean usbSynthetic;

    private C2Frame(byte[] p) {
        usbSynthetic = false;
        protocol = ascii(p, 0, 10);
        maxPowerText = ascii(p, 10, 8);
        srcText = ascii(p, 18, 8);
        posText = ascii(p, 26, 8);
        ppsText = ascii(p, 34, 10);
        ppsCurrentText = ascii(p, 44, 12);
        sampleRateField = p[56] & 0xFF;

        int o = 57;
        for (int i = 0; i < 10; i++, o += 3) {
            int raw = (p[o] & 0xFF) | ((p[o + 1] & 0xFF) << 8) | ((p[o + 2] & 0xFF) << 16);
            voltage[i] = raw / 100000.0f;
        }
        for (int i = 0; i < 10; i++, o += 3) {
            int raw = (p[o] & 0xFF) | ((p[o + 1] & 0xFF) << 8) | ((p[o + 2] & 0xFF) << 16);
            current[i] = raw / 100000.0f;
        }
        o = read16Array(p, o, dPlus);
        o = read16Array(p, o, dMinus);
        o = read16Array(p, o, cc1);
        o = read16Array(p, o, cc2);
        direction = p[197] & 0xFF;
        temperature = p[198] & 0xFF;
    }

    private C2Frame(float[] v, float[] c, float[] dp, float[] dm, float[] c1, float[] c2) {
        usbSynthetic = true;
        protocol = "USB";
        maxPowerText = "";
        srcText = "";
        posText = "";
        ppsText = "";
        ppsCurrentText = "";
        sampleRateField = 20;
        System.arraycopy(v, 0, voltage, 0, 10);
        System.arraycopy(c, 0, current, 0, 10);
        System.arraycopy(dp, 0, dPlus, 0, 10);
        System.arraycopy(dm, 0, dMinus, 0, 10);
        System.arraycopy(c1, 0, cc1, 0, 10);
        System.arraycopy(c2, 0, cc2, 0, 10);
        direction = 0;
        temperature = 0;
    }

    /** Build a 10-sample frame from USB measurement packets (50 packets/s -> 5 frames/s). */
    public static C2Frame fromUsbSamples(float[] v, float[] c, float[] dp, float[] dm, float[] c1, float[] c2) {
        return new C2Frame(v, c, dp, dm, c1, c2);
    }

    /** Hybrid mode: attach the latest BLE protocol/temperature/direction to a USB measurement frame. */
    public C2Frame withBleMeta(int dir, int temp, String proto, String maxPower,
                               String src, String pos, String pps, String ppsCurrent) {
        direction = dir;
        temperature = temp;
        protocol = proto == null ? "" : proto;
        maxPowerText = maxPower == null ? "" : maxPower;
        srcText = src == null ? "" : src;
        posText = pos == null ? "" : pos;
        ppsText = pps == null ? "" : pps;
        ppsCurrentText = ppsCurrent == null ? "" : ppsCurrent;
        return this;
    }

    private static int read16Array(byte[] p, int o, float[] out) {
        for (int i = 0; i < 10; i++, o += 2) {
            out[i] = ((p[o] & 0xFF) | ((p[o + 1] & 0xFF) << 8)) / 1000.0f;
        }
        return o;
    }

    private static String ascii(byte[] p, int off, int maxLen) {
        int len = 0;
        while (len < maxLen && p[off + len] != 0) len++;
        try {
            return new String(p, off, len, "US-ASCII").trim();
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean isRealtimeHeader(byte[] d, int off) {
        return d.length - off >= HEADER_LEN
                && (d[off] & 0xFF) == 0xDF
                && (d[off + 1] & 0xFF) == 0x0A
                && (d[off + 2] & 0xFF) == 0x03
                && (d[off + 3] & 0xFF) == 0x04;
    }

    /** Returns null when invalid. */
    public static C2Frame parse(byte[] frame) {
        if (frame == null || frame.length < HEADER_LEN + 1) return null;
        if (!isRealtimeHeader(frame, 0)) return null;
        int len = frame[4] & 0xFF;
        if (len != 199 || frame.length != HEADER_LEN + len + 1) return null;
        if (!checksumOk(frame, frame.length)) return null;
        byte[] payload = new byte[len];
        System.arraycopy(frame, HEADER_LEN, payload, 0, len);
        return new C2Frame(payload);
    }

    public static boolean checksumOk(byte[] d, int len) {
        int sum = 0;
        for (int i = 0; i < len; i++) sum += d[i] & 0xFF;
        return (sum & 0xFF) == 0;
    }

    public float latestVoltage() { return voltage[9]; }
    public float latestCurrent() { return current[9]; }
    public float latestPower() { return voltage[9] * current[9]; }

    /** How often the official app polls cmd=4 for this frame's sample-rate field. */
    public int pollIntervalMs() { return sampleRateField == 20 ? 200 : 500; }

    /** Duration represented by each of the 10 samples in a frame. */
    public float sampleDtSeconds() { return pollIntervalMs() / 1000.0f / 10.0f; }
}