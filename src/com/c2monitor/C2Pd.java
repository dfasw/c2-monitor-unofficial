package com.c2monitor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.zip.CRC32;

/**
 * C2 PC-USB USB-PD 诱骗辅助：解析 EE 05 16 档位回复，并从 EE 0D 3B CC 采样帧里
 * 解码 USB-PD Source_Capabilities（BMC -> 4b5b -> SOP -> CRC32）。
 * 协议参考 Techtest TTS（techtest.org/tools/TTS.html，公开的 C2 USB 抓包整理）。
 */
final class C2Pd {
    private C2Pd() {}

    // ---------- C2 命令帧 ----------
    static byte[] frame(int cmd, int... data) {
        int n = 3 + data.length + 2;
        byte[] f = new byte[n];
        f[0] = (byte) 0xEE;
        f[1] = (byte) cmd;
        f[2] = (byte) data.length;
        int sum = 0;
        for (int i = 0; i < 3; i++) sum += f[i] & 0xFF;
        for (int i = 0; i < data.length; i++) {
            f[3 + i] = (byte) data[i];
            sum += data[i] & 0xFF;
        }
        f[3 + data.length] = (byte) ((0x100 - (sum & 0xFF)) & 0xFF);
        f[4 + data.length] = (byte) 0xFF;
        return f;
    }

    static byte[] sniffCmd(boolean on) { return frame(0x0C, on ? 1 : 0, 0); }
    static byte[] queryPdCmd() { return frame(0x05, 1, 0, 0, 0, 0, 0); }
    static byte[] triggerCmd(int code) { return frame(0x05, 2, 0, code, 0, 0, 1); }

    // ---------- EE 05 16 回复 ----------
    static final class Reply {
        int[] codes = new int[0];
        int selected = -1;
        int iMaxMa;
    }

    static boolean ok(byte[] b, int n) {
        if (b == null || n < 5 || (b[0] & 0xFF) != 0xEE) return false;
        int len = b[2] & 0xFF;
        int total = len + 5;
        if (n < total) return false;
        if ((b[total - 1] & 0xFF) != 0xFF) return false;
        int sum = 0;
        for (int i = 0; i < total - 1; i++) sum += b[i] & 0xFF;
        return (sum & 0xFF) == 0;
    }

    static Reply parseReply(byte[] b, int n) {
        // 容忍个别固件校验和/尾部差异：只要帧头+长度对，就先按 EE 05 16 解析（数值范围后面还会核对）。
        if (n < 27 || (b[0] & 0xFF) != 0xEE || (b[1] & 0xFF) != 0x05 || (b[2] & 0xFF) != 0x16) return null;
        return parseReplyPayload(b, n);
    }

    /** 更宽松：命令 05 的回复即使 len 不是 0x16（或尾部有填充），只要 >=27 字节也尝试按同样偏移解析。 */
    static Reply parseReplyLoose(byte[] b, int n) {
        if (n < 27 || (b[0] & 0xFF) != 0xEE || (b[1] & 0xFF) != 0x05) return null;
        Reply r = parseReplyPayload(b, n);
        if (r == null) return null;
        // 合理性：至少有一个 2..31 的档位位；最大电流不超过 20A
        if (r.iMaxMa > 20000 || r.codes.length == 0) return null;
        return r;
    }

    private static Reply parseReplyPayload(byte[] b, int n) {
        int p = 3;
        long bits = (long) (b[p + 2] & 0xFF) | ((long) (b[p + 3] & 0xFF) << 8)
                | ((long) (b[p + 4] & 0xFF) << 16) | ((long) (b[p + 5] & 0xFF) << 24);
        Reply r = new Reply();
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < 32; i++) if (((bits >>> i) & 1) != 0) list.add(i);
        r.codes = new int[list.size()];
        for (int i = 0; i < list.size(); i++) r.codes[i] = list.get(i);
        r.iMaxMa = (b[p + 19] & 0xFF) | ((b[p + 20] & 0xFF) << 8);
        int sel = b[p + 21] & 0xFF;
        r.selected = sel == 0xFF ? -1 : sel;
        return r;
    }

    // ---------- PDO / 档位 ----------
    static final class Gear {
        int code;
        double volts;
        double iMax;
        int pos;
    }

    static final class Pdo {
        int pos;
        int kind; // 0 fixed, 1 battery, 2 variable, 3 pps, 4 epr-avs, 5 spr-avs, -1 empty/unknown
        double vMin, vMax, iMax;
    }

    /** 把 C2 的档位编号（6..27，按升序）对应到按电压升序排列的固定 PD 档位。对不上返回 null。 */
    static List<Gear> mapFixed(int[] codes, List<Pdo> fixed) {
        List<Integer> cand = new ArrayList<>();
        if (codes != null) for (int c : codes) if (c >= 6 && c < 28) cand.add(c);
        if (fixed == null || fixed.isEmpty() || cand.size() != fixed.size()) return null;
        List<Gear> out = new ArrayList<>();
        for (int i = 0; i < fixed.size(); i++) {
            Pdo p = fixed.get(i);
            Gear g = new Gear();
            g.code = cand.get(i);
            g.volts = p.vMax;
            g.iMax = p.iMax;
            g.pos = p.pos;
            out.add(g);
        }
        return out;
    }

    static List<Pdo> fixedPdos(List<Pdo> all) {
        List<Pdo> out = new ArrayList<>();
        if (all != null) for (Pdo p : all) if (p.kind == 0 && p.vMax > 0) out.add(p);
        Collections.sort(out, new Comparator<Pdo>() {
            @Override public int compare(Pdo a, Pdo b) { return Double.compare(a.vMax, b.vMax); }
        });
        return out;
    }

    // ---------- CC 采样 -> PD 报文 ----------
    static final int[] B45 = {0x1E, 0x09, 0x14, 0x15, 0x0A, 0x0B, 0x0E, 0x0F, 0x12, 0x13, 0x16, 0x17, 0x1A, 0x1B, 0x1C, 0x1D};
    static final int[] D45 = new int[32];
    static {
        for (int i = 0; i < D45.length; i++) D45[i] = -1;
        for (int i = 0; i < B45.length; i++) if (B45[i] < 32) D45[B45[i]] = i;
    }

    static final class Msg {
        int sop;
        byte[] wire;
    }

    static final class BmcDecoder {
        private final int[] runs = new int[8192];
        private int rc = 0;
        private int cur = 1, n = 0;
        private final List<Msg> out = new ArrayList<>();

        void feed(byte[] b, int off, int len) {
            boolean allFF = true;
            for (int i = 0; i < len; i++) if ((b[off + i] & 0xFF) != 0xFF) { allFF = false; break; }
            if (allFF) {
                if (n >= 12 || rc > 0) flush();
                cur = 1;
                n = 12;
                return;
            }
            for (int i = 0; i < len; i++) {
                int c = b[off + i] & 0xFF;
                for (int k = 0; k < 8; k++) {
                    int v = (c >> k) & 1;
                    if (v == cur) {
                        n++;
                    } else {
                        if (n >= 12) flush();
                        else if (rc < runs.length) runs[rc++] = n;
                        cur = v;
                        n = 1;
                    }
                }
            }
        }

        void finish() {
            if (n < 12 && rc < runs.length) runs[rc++] = n;
            flush();
        }

        private void flush() {
            if (rc > 100) {
                Msg m = packet(runs, rc);
                if (m != null) out.add(m);
                rc = 0;
            }
        }

        List<Msg> messages() { return out; }
    }

    private static int sym(byte[] bits, int len, int o) {
        if (o + 5 > len) return -1;
        return (bits[o] & 1) | ((bits[o + 1] & 1) << 1) | ((bits[o + 2] & 1) << 2)
                | ((bits[o + 3] & 1) << 3) | ((bits[o + 4] & 1) << 4);
    }

    private static Msg packet(int[] runs, int rc) {
        byte[] bits = new byte[rc * 2 + 8];
        int bl = 0;
        for (int i = 0; i < rc; ) {
            int r = runs[i];
            if (r >= 6 && r <= 10) { bits[bl++] = 0; i++; }
            else if (r >= 2 && r <= 5 && i + 1 < rc && runs[i + 1] >= 2 && runs[i + 1] <= 5) { bits[bl++] = 1; i += 2; }
            else i++;
        }
        final int K1 = 0x18, K2 = 0x11, K3 = 0x06;
        for (int off = 0; off + 24 < bl; off++) {
            int a = sym(bits, bl, off), b = sym(bits, bl, off + 5), c = sym(bits, bl, off + 10), d = sym(bits, bl, off + 15);
            int sop;
            if (a == K1 && b == K1 && c == K1 && d == K2) sop = 0;        // 1112 = SOP
            else if (a == K1 && b == K1 && c == K3 && d == K3) sop = 1;   // 1133 = SOP'
            else if (a == K1 && b == K3 && c == K1 && d == K3) sop = 2;   // 1313 = SOP''
            else continue;
            List<Integer> nib = new ArrayList<>();
            for (int j = off + 20; j + 5 <= bl; j += 5) {
                int v = sym(bits, bl, j);
                if (v == 0x0D) break;
                int dv = (v >= 0 && v < 32) ? D45[v] : -1;
                if (dv < 0) return null;
                nib.add(dv);
            }
            if ((nib.size() & 1) != 0 || nib.size() < 12) return null;
            byte[] by = new byte[nib.size() / 2];
            for (int k = 0; k < by.length; k++) by[k] = (byte) (nib.get(2 * k) | (nib.get(2 * k + 1) << 4));
            int bodyLen = by.length - 4;
            byte[] body = new byte[bodyLen];
            System.arraycopy(by, 0, body, 0, bodyLen);
            long crc = le32(by, bodyLen);
            if (crc32(body) == crc) {
                Msg m = new Msg();
                m.sop = sop;
                m.wire = body;
                return m;
            }
            return null;
        }
        return null;
    }

    // ---------- PD 报文解析 ----------
    private static int le16(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }

    private static long le32(byte[] b, int o) {
        if (o < 0 || o + 4 > b.length) return 0;
        return (b[o] & 0xFFL) | ((b[o + 1] & 0xFFL) << 8) | ((b[o + 2] & 0xFFL) << 16) | ((b[o + 3] & 0xFFL) << 24);
    }

    private static long crc32(byte[] b) {
        CRC32 c = new CRC32();
        c.update(b, 0, b.length);
        return c.getValue();
    }

    private static Pdo decodePdo(long x, int pos) {
        Pdo p = new Pdo();
        p.pos = pos;
        if (x == 0) { p.kind = -1; return p; }
        long t = (x >>> 30) & 3;
        if (t == 0) {
            p.kind = 0;
            p.vMin = p.vMax = ((x >>> 10) & 0x3FF) * 0.05;
            p.iMax = (x & 0x3FF) * 0.01;
        } else if (t == 1) {
            p.kind = 1; p.vMax = ((x >>> 20) & 0x3FF) * 0.05; p.vMin = ((x >>> 10) & 0x3FF) * 0.05;
        } else if (t == 2) {
            p.kind = 2; p.vMax = ((x >>> 20) & 0x3FF) * 0.05; p.vMin = ((x >>> 10) & 0x3FF) * 0.05; p.iMax = (x & 0x3FF) * 0.01;
        } else {
            long sub = (x >>> 28) & 3;
            if (sub == 0) { p.kind = 3; p.vMax = ((x >>> 17) & 0xFF) * 0.1; p.vMin = ((x >>> 8) & 0xFF) * 0.1; p.iMax = (x & 0x7F) * 0.05; }
            else if (sub == 1) { p.kind = 4; p.vMax = ((x >>> 17) & 0x1FF) * 0.1; p.vMin = ((x >>> 8) & 0xFF) * 0.1; }
            else if (sub == 2) { p.kind = 5; p.vMin = 9; p.vMax = 20; p.iMax = (x & 0x3FF) * 0.01; }
            else p.kind = -1;
        }
        return p;
    }

    private static List<Long> objs(byte[] wire, int num) {
        List<Long> out = new ArrayList<>();
        for (int i = 0; i < num && 2 + 4 * i + 4 <= wire.length; i++) out.add(le32(wire, 2 + 4 * i));
        return out;
    }

    /** 从收集到的 CC 采样块里解码全部 PD PDO；返回 null 表示没读到有效 Source_Capabilities。 */
    static List<Pdo> decodeCaps(List<byte[]> chunks) {
        if (chunks == null || chunks.isEmpty()) return null;
        BmcDecoder dec = new BmcDecoder();
        for (byte[] ch : chunks) dec.feed(ch, 0, Math.min(59, ch.length));
        dec.finish();

        List<Long> spr = null, epr = null;
        byte[] eprBuf = null;
        int eprFill = 0, eprSize = 0;
        for (Msg m : dec.messages()) {
            if (m.sop != 0 || m.wire.length < 2) continue;
            int h = le16(m.wire, 0);
            int msgType = h & 0x1F;
            int powerRole = (h >> 8) & 1;
            int numObj = (h >> 12) & 7;
            boolean extended = (h & 0x8000) != 0;
            if (powerRole != 1) continue;
            if (!extended && numObj > 0 && msgType == 1) {
                spr = objs(m.wire, numObj);
            } else if (extended && msgType == 17 && m.wire.length >= 4) {
                int e = le16(m.wire, 2);
                int size = e & 0x1FF;
                boolean reqChunk = (e & 0x400) != 0;
                int chunkNo = (e >> 11) & 0xF;
                if (reqChunk) continue;
                int avail = m.wire.length - 4;
                if (chunkNo == 0) {
                    eprSize = size;
                    eprBuf = new byte[size];
                    eprFill = 0;
                }
                if (eprBuf != null && chunkNo * 26 == eprFill) {
                    int take = Math.min(26, Math.min(avail, eprSize - eprFill));
                    if (take > 0) {
                        System.arraycopy(m.wire, 4, eprBuf, eprFill, take);
                        eprFill += take;
                    }
                    if (eprFill >= eprSize) {
                        epr = new ArrayList<>();
                        for (int i = 0; i + 4 <= eprSize; i += 4) epr.add(le32(eprBuf, i));
                        eprBuf = null;
                    }
                }
            }
        }
        List<Long> use = (epr != null && !epr.isEmpty()) ? epr : spr;
        if (use == null || use.isEmpty()) return null;
        List<Pdo> out = new ArrayList<>();
        int pos = 0;
        for (Long x : use) {
            pos++;
            Pdo p = decodePdo(x, pos);
            if (p.kind >= 0) out.add(p);
        }
        return out;
    }
}
