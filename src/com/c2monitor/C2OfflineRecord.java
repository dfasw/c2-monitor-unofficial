package com.c2monitor;

import java.util.Locale;

/**
 * C2 表内离线记录（USB 0x08 组信息 + 0x09 分块数据）的纯 Java 解析与拼包。
 *
 * 0x08 回复（21 字节数据，EE 08 15 ... checksum FF）：
 *   [3]    有效组数
 *   [4]    组索引 0/1
 *   [5..8] 采样间隔 ms（u32 LE）
 *   [9..12] 记录时长 s（u32 LE）
 *   [13..14] 点数（u16 LE）
 *   [15..18] 容量 Ah（float32 LE）
 *   [19..22] 能量 Wh（float32 LE）
 *   [23]   模式位
 *
 * 0x09 请求（数据长度 4）：EE 09 04 00 <组索引> <字数 u16 LE> checksum FF
 *   （固件读 frame[4] 为组索引、frame[5:7] 为字数；字数 = 点数，即字节数 / 4）。
 * 0x09 回复：EE 09 <len> <原始数据 len 字节> checksum FF，按 54/56 字节分块，无额外头部。
 * 每点 4 字节：电压 mV（u16 LE）、电流 mA（u16 LE）。
 *
 * 0x0A 请求（数据长度 2）：EE 0A 02 00 <组号> checksum FF；组号 0=第1组，1=第2组，2=全部。
 *   （固件读 frame[4] 为组号，frame[3] 保留为 0；清除后表端会回显请求帧作为 ACK。）
 */
final class C2OfflineRecord {
    static final int MAX_POINTS = 10000;
    static final int META_LEN = 21;

    private C2OfflineRecord() {}

    static final class Group {
        int groupCount;
        int index;
        int intervalMs;
        long durationSec;
        int points;
        float capacityAh;
        float energyWh;
        int mode;
        String rawMetaHex = "";

        int totalBytes() { return points * 4; }
        int chunkCount(int chunkSize) { return chunkSize <= 0 ? 0 : (totalBytes() + chunkSize - 1) / chunkSize; }
    }

    static final class Stats {
        int points;
        float minV, maxV, avgV;
        float minI, maxI, avgI;
        float minP, maxP, avgP;
        int clipped;
    }

    /** 解析一帧 0x08 组信息；格式或校验和不对返回 null。 */
    static Group parseMeta(byte[] buf, int n) {
        if (buf == null || n < META_LEN + 5) return null;
        if ((buf[0] & 0xFF) != 0xEE || (buf[1] & 0xFF) != 0x08) return null;
        if ((buf[2] & 0xFF) != META_LEN) return null;
        if (!C2Pd.ok(buf, n)) return null;

        Group g = new Group();
        g.groupCount = buf[3] & 0xFF;
        g.index = buf[4] & 0xFF;
        g.intervalMs = (int) u32(buf, 5);
        g.durationSec = u32(buf, 9) & 0xFFFFFFFFL;
        g.points = u16(buf, 13);
        g.capacityAh = Float.intBitsToFloat((int) u32(buf, 15));
        g.energyWh = Float.intBitsToFloat((int) u32(buf, 19));
        g.mode = buf[23] & 0xFF;
        g.rawMetaHex = hex(buf, 3 + META_LEN + 2);
        if (g.groupCount < 1 || g.groupCount > 2) return null;
        if (g.index > 1) return null;
        if (g.points < 1 || g.points > MAX_POINTS) return null;
        if (g.intervalMs < 0 || g.intervalMs > 3_600_000) return null;
        if (Float.isNaN(g.capacityAh) || Float.isInfinite(g.capacityAh)) g.capacityAh = 0f;
        if (Float.isNaN(g.energyWh) || Float.isInfinite(g.energyWh)) g.energyWh = 0f;
        return g;
    }

    static byte[] metaCommand() {
        return C2Pd.frame(0x08);
    }

    static byte[] dataCommand(int group, int words) {
        if (group < 0 || group > 1) return null;
        if (words < 1 || words > MAX_POINTS) return null;
        return C2Pd.frame(0x09, 0, group & 0xFF, words & 0xFF, (words >>> 8) & 0xFF);
    }

    /** 清空表内记录：target 0=第1组，1=第2组，2=全部。破坏性命令，调用前必须二次确认。 */
    static byte[] clearCommand(int target) {
        if (target < 0 || target > 2) return null;
        return C2Pd.frame(0x0A, 0, target & 0xFF);
    }

    static String clearTargetName(int target) {
        if (target == 0) return "第 1 组";
        if (target == 1) return "第 2 组";
        return "全部记录（第 1 组 + 第 2 组）";
    }

    /** 把 0x09 分块依次拼成完整记录；忽略非法/重复/超额分块。 */
    static final class Assembler {
        final Group group;
        final int expectedBytes;
        final byte[] data;
        int received;
        int chunks;
        int invalidChunks;

        Assembler(Group group) {
            if (group == null) throw new IllegalArgumentException("group == null");
            this.group = group;
            this.expectedBytes = group.totalBytes();
            this.data = new byte[expectedBytes];
        }

        boolean isDone() { return received >= expectedBytes; }

        int progressPercent() {
            if (expectedBytes <= 0) return 100;
            return Math.min(100, (int) ((long) received * 100 / expectedBytes));
        }

        /** 返回本次有效追加的字节数；非法帧返回 0。超额的尾块只取还缺的部分。 */
        int addChunk(byte[] buf, int n) {
            if (isDone() || buf == null || n < 5) return 0;
            if ((buf[0] & 0xFF) != 0xEE || (buf[1] & 0xFF) != 0x09) return 0;
            int len = buf[2] & 0xFF;
            if (len < 1 || len > 56) { invalidChunks++; return 0; }
            if (n < 3 + len + 2) { invalidChunks++; return 0; }
            if (!C2Pd.ok(buf, n)) { invalidChunks++; return 0; }
            int take = Math.min(len, expectedBytes - received);
            System.arraycopy(buf, 3, data, received, take);
            received += take;
            chunks++;
            return take;
        }
    }

    static float voltage(byte[] data, int index) {
        return u16(data, index * 4) / 1000f;
    }

    static float current(byte[] data, int index) {
        return u16(data, index * 4 + 2) / 1000f;
    }

    static float power(byte[] data, int index) {
        return voltage(data, index) * current(data, index);
    }

    static Stats computeStats(byte[] data, int points) {
        Stats s = new Stats();
        if (data == null) return s;
        int n = Math.min(points, data.length / 4);
        s.points = n;
        if (n <= 0) return s;
        s.minV = s.minI = s.minP = Float.MAX_VALUE;
        s.maxV = s.maxI = s.maxP = -Float.MAX_VALUE;
        double sumV = 0, sumI = 0, sumP = 0;
        for (int i = 0; i < n; i++) {
            float v = voltage(data, i), c = current(data, i), p = v * c;
            if (v < s.minV) s.minV = v;
            if (v > s.maxV) s.maxV = v;
            if (c < s.minI) s.minI = c;
            if (c > s.maxI) s.maxI = c;
            if (p < s.minP) s.minP = p;
            if (p > s.maxP) s.maxP = p;
            sumV += v;
            sumI += c;
            sumP += p;
        }
        s.avgV = (float) (sumV / n);
        s.avgI = (float) (sumI / n);
        s.avgP = (float) (sumP / n);
        return s;
    }

    /** UTF-8 带 BOM 的 CSV，中文表头，方便 Excel 直接打开。 */
    static String toCsv(Group group, byte[] data) {
        int points = group == null ? 0 : Math.min(group.points, data == null ? 0 : data.length / 4);
        int intervalMs = group == null ? 0 : group.intervalMs;
        StringBuilder sb = new StringBuilder(points * 40 + 96);
        sb.append('\uFEFF');
        sb.append("序号,时间(s),电压(V),电流(A),功率(W)\r\n");
        for (int i = 0; i < points; i++) {
            float v = voltage(data, i), c = current(data, i);
            sb.append(i).append(',')
                    .append(String.format(Locale.US, "%.3f", i * intervalMs / 1000.0)).append(',')
                    .append(String.format(Locale.US, "%.3f", v)).append(',')
                    .append(String.format(Locale.US, "%.3f", c)).append(',')
                    .append(String.format(Locale.US, "%.4f", v * c)).append("\r\n");
        }
        return sb.toString();
    }

    static String metaSummary(Group g) {
        return String.format(Locale.US,
                "第 %d 组（共 %d 组）：%d 点｜间隔 %d ms｜时长 %.1f s\n"
                        + "  容量 %.4f Ah｜能量 %.4f Wh｜模式位 %d（0x%02X）\n"
                        + "  0x08 原始：%s",
                g.index + 1, g.groupCount, g.points, g.intervalMs, (double) g.durationSec,
                g.capacityAh, g.energyWh, g.mode, g.mode, g.rawMetaHex);
    }

    static String dataSummary(Group g, byte[] data) {
        Stats s = computeStats(data, g.points);
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US,
                "第 %d 组读取完成：%d 点 / %d 字节\n"
                        + "电压 %.3f ~ %.3f V，平均 %.3f V\n"
                        + "电流 %.3f ~ %.3f A，平均 %.3f A\n"
                        + "功率 %.3f ~ %.3f W，平均 %.3f W\n",
                g.index + 1, s.points, g.totalBytes(),
                s.minV, s.maxV, s.avgV, s.minI, s.maxI, s.avgI, s.minP, s.maxP, s.avgP));
        int previewPts = Math.min(4, s.points);
        sb.append("原始前 ").append(previewPts).append(" 点（每点 4 字节：电压mV + 电流mA）：\n  ")
                .append(hex(data, previewPts * 4)).append("\n");
        sb.append("格式：每点 2×u16 LE，电压=mV/1000，电流=mA/1000。");
        return sb.toString();
    }

    static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        int end = Math.min(n, b == null ? 0 : b.length);
        for (int i = 0; i < end; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(Locale.US, "%02X", b[i] & 0xFF));
        }
        return sb.toString();
    }

    private static int u16(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] b, int o) {
        return (b[o] & 0xFFL) | ((b[o + 1] & 0xFFL) << 8)
                | ((b[o + 2] & 0xFFL) << 16) | ((b[o + 3] & 0xFFL) << 24);
    }
}