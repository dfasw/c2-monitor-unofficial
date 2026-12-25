package com.c2monitor;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Pure-Java export core for C2LOG recordings. Turns the internal raw .c2log into:
 *   C2LOG or CSV, then optionally compressed as ZIP / TAR.GZ.
 */
public final class C2ExportCore {
    public static final int RECORD_BYTES_V1 = 152;
    public static final int RECORD_BYTES_V2 = 208;
    public static final int RECORD_BYTES = RECORD_BYTES_V2;
    private static final int HEADER_BYTES = 20;
    private static final byte[] MAGIC = new byte[]{'C', '2', 'L', 'O', 'G', '0', '0', '1'};

    private C2ExportCore() {}

    public static String baseExtension(String format) {
        return C2Settings.FORMAT_CSV.equals(format) ? "csv" : "c2log";
    }

    public static String compressionSuffix(String compression) {
        if (C2Settings.COMP_ZIP.equals(compression)) return ".zip";
        if (C2Settings.COMP_TARGZ.equals(compression)) return ".tar.gz";
        return "";
    }

    /** File name inside the archive / plain output name, e.g. c2_20261224_190000.csv */
    public static String innerName(String baseName, String format) {
        return baseName + "." + baseExtension(format);
    }

    /** Final download name, e.g. c2_20261224_190000.c2log.zip */
    public static String exportName(String baseName, String format, String compression) {
        return innerName(baseName, format) + compressionSuffix(compression);
    }

    /**
     * Export raw c2log to the given destination stream. The stream is NOT closed by the caller-side
     * requirement; wrapper streams may close it (all wrappers here do or finish cleanly).
     */
    public static void exportToStream(File raw, String baseName, String format, String compression,
                                      File tmpDir, OutputStream dest) throws IOException {
        File source = raw;
        File csvTmp = null;
        try {
            if (C2Settings.FORMAT_CSV.equals(format)) {
                if (!tmpDir.exists()) tmpDir.mkdirs();
                csvTmp = new File(tmpDir, "export_" + System.nanoTime() + ".csv");
                writeCsv(raw, csvTmp);
                source = csvTmp;
            }
            String inner = innerName(baseName, format);
            if (C2Settings.COMP_ZIP.equals(compression)) {
                ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(dest, 16384));
                ZipEntry entry = new ZipEntry(inner);
                entry.setTime(raw.lastModified());
                zos.putNextEntry(entry);
                copy(source, zos);
                zos.closeEntry();
                zos.finish();
                zos.flush();
            } else if (C2Settings.COMP_TARGZ.equals(compression)) {
                GZIPOutputStream gz = new GZIPOutputStream(dest, 16384);
                writeTar(gz, inner, source);
                gz.finish();
                gz.flush();
            } else {
                copy(source, dest);
                dest.flush();
            }
        } finally {
            if (csvTmp != null) csvTmp.delete();
        }
    }

    private static void copy(File src, OutputStream out) throws IOException {
        InputStream in = new FileInputStream(src);
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
        }
    }

    private static final class CsvState {
        long sampleIndex = 0;
        long startAtMs = 0;
        double ampHours = 0.0;
        double wattHours = 0.0;
    }

    /** 兼容旧记录：没有 samplePeriodMs 时按 50ms/帧估算；优先用相邻帧时间戳算真实帧时长。 */
    private static long nominalFrameMs(byte[] r) {
        int sampleMs = r[11] & 0xFF;
        if (sampleMs > 0) return sampleMs * 10L;
        return 50L;
    }

    /** Convert raw C2LOG (v1 or v2) to UTF-8 CSV (one row per sample, official C2 order) with BOM for Excel. */
    public static void writeCsv(File raw, File csv) throws IOException {
        InputStream in = new FileInputStream(raw);
        BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(csv), StandardCharsets.UTF_8), 32768);
        try {
            byte[] header = new byte[HEADER_BYTES];
            int hn = readUpTo(in, header, 0, HEADER_BYTES);
            if (hn < HEADER_BYTES || !startsWith(header)) throw new IOException("不是有效的 C2LOG 文件");
            int version = getInt(header, 8);
            if (version < 1 || version > 2) throw new IOException("不支持的 C2LOG 版本: " + version);
            int recordSize = version >= 2 ? RECORD_BYTES_V2 : RECORD_BYTES_V1;

            w.write('\uFEFF');
            long created = getLong(header, 12);
            w.write("样本索引,秒数(s),电流(A),电压(V),功率(W),D+(V),D-(V),C1(V),C2(V),电阻(R),能量(Wh),容量(Ah),帧平均电流(A),帧平均电压(V),帧平均功率(W),时间戳(ms),温度(℃),协议,协议详情\n");

            byte[] r = new byte[recordSize];
            byte[] pending = null;
            long pendingTs = 0;
            long lastFrameDtMs = 0;
            CsvState st = new CsvState();
            st.startAtMs = created;
            StringBuilder sb = new StringBuilder(260);
            int n;
            while ((n = readUpTo(in, r, 0, recordSize)) == recordSize) {
                long ts = getLong(r, 0);
                if (pending == null) {
                    pending = r.clone();
                    pendingTs = ts;
                    if (st.startAtMs <= 0) st.startAtMs = ts;
                    continue;
                }
                long dtMs = ts - pendingTs;
                if (dtMs <= 0 || dtMs > 5000) dtMs = nominalFrameMs(pending);
                emitFrame(pending, version, dtMs, st, w, sb);
                lastFrameDtMs = dtMs;
                pending = r.clone();
                pendingTs = ts;
            }
            if (pending != null) {
                long dtMs = lastFrameDtMs > 0 ? lastFrameDtMs : nominalFrameMs(pending);
                emitFrame(pending, version, dtMs, st, w, sb);
            }
        } finally {
            try { w.close(); } catch (IOException ignored) {}
            try { in.close(); } catch (IOException ignored) {}
        }
    }

    private static void emitFrame(byte[] r, int version, long frameDtMs, CsvState st,
                                  BufferedWriter w, StringBuilder sb) throws IOException {
        long ts = getLong(r, 0);
        int temp = r[10] & 0xFF;
        long[] v = new long[10];
        long[] c = new long[10];
        long[] dp = new long[10];
        long[] dm = new long[10];
        long[] cc1 = new long[10];
        long[] cc2 = new long[10];
        for (int k = 0; k < 10; k++) v[k] = getU24(r, 12 + 3 * k);
        for (int k = 0; k < 10; k++) c[k] = getU24(r, 42 + 3 * k);
        for (int k = 0; k < 10; k++) dp[k] = getU16(r, 72 + 2 * k);
        for (int k = 0; k < 10; k++) dm[k] = getU16(r, 92 + 2 * k);
        for (int k = 0; k < 10; k++) cc1[k] = getU16(r, 112 + 2 * k);
        for (int k = 0; k < 10; k++) cc2[k] = getU16(r, 132 + 2 * k);
        String protocol = "", maxPower = "", src = "", pos = "", pps = "", ppsCur = "";
        if (version >= 2) {
            protocol = getAscii(r, 152, 10);
            maxPower = getAscii(r, 162, 8);
            src = getAscii(r, 170, 8);
            pos = getAscii(r, 178, 8);
            pps = getAscii(r, 186, 10);
            ppsCur = getAscii(r, 196, 12);
        }
        StringBuilder detail = new StringBuilder();
        if (!maxPower.isEmpty()) detail.append(maxPower);
        if (!src.isEmpty()) { if (detail.length() > 0) detail.append(' '); detail.append(src); }
        if (!pos.isEmpty()) { if (detail.length() > 0) detail.append(' '); detail.append(pos); }
        if (!pps.isEmpty()) { if (detail.length() > 0) detail.append(' '); detail.append(pps); }
        if (!ppsCur.isEmpty()) { if (detail.length() > 0) detail.append(' '); detail.append(ppsCur); }
        String protoField = csvField(protocol);
        String detailField = csvField(detail.toString());

        // 防抖：整帧 10 个样本求平均，能量/容量只用帧平均值 × 真实帧时长积分，避免逐点抖动被累加放大。
        double meanV = 0, meanI = 0, meanP = 0;
        for (int k = 0; k < 10; k++) {
            double fv = v[k] / 100000.0;
            double fi = c[k] / 100000.0;
            meanV += fv;
            meanI += fi;
            meanP += fv * fi;
        }
        meanV /= 10.0;
        meanI /= 10.0;
        meanP /= 10.0;
        double frameSec = frameDtMs / 1000.0;
        double perWh = Math.abs(meanP) * frameSec / 3600.0 / 10.0;
        double perAh = Math.abs(meanI) * frameSec / 3600.0 / 10.0;

        for (int k = 0; k < 10; k++) {
            double fv = v[k] / 100000.0;
            double fi = c[k] / 100000.0;
            double p = fv * fi;
            double resistance;
            if (Math.abs(fi) < 1e-9) {
                resistance = 999999.0;
            } else {
                resistance = Math.abs(fv / fi);
                if (resistance > 999999.0 || Double.isNaN(resistance)) resistance = 999999.0;
            }
            st.wattHours += perWh;
            st.ampHours += perAh;
            sb.setLength(0);
            sb.append(st.sampleIndex++).append(',');
            double elapsedSec = st.startAtMs > 0 ? Math.max(0.0, (ts - st.startAtMs) / 1000.0) : 0.0;
            appendScaled(sb, Math.round(elapsedSec * 1000.0), 3); sb.append(',');
            appendScaled(sb, c[k], 5); sb.append(',');
            appendScaled(sb, v[k], 5); sb.append(',');
            appendScaled(sb, Math.round(p * 100000.0), 5); sb.append(',');
            appendScaled(sb, dp[k], 3); sb.append(',');
            appendScaled(sb, dm[k], 3); sb.append(',');
            appendScaled(sb, cc1[k], 3); sb.append(',');
            appendScaled(sb, cc2[k], 3); sb.append(',');
            if (resistance >= 999999.0) sb.append("999999.0");
            else appendScaled(sb, Math.round(resistance * 1000.0), 3);
            sb.append(',');
            appendScaled(sb, Math.round(st.wattHours * 100000.0), 5); sb.append(',');
            appendScaled(sb, Math.round(st.ampHours * 100000.0), 5); sb.append(',');
            appendScaled(sb, Math.round(meanI * 100000.0), 5); sb.append(',');
            appendScaled(sb, Math.round(meanV * 100000.0), 5); sb.append(',');
            appendScaled(sb, Math.round(meanP * 100000.0), 5); sb.append(',');
            sb.append(ts).append(',');
            sb.append(temp).append(',');
            sb.append(protoField).append(',');
            sb.append(detailField);
            sb.append('\n');
            w.write(sb.toString());
        }
    }

    private static String csvField(String s) {
        if (s == null) return "";
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            return '"' + s.replace("\"", "\"\"") + '"';
        }
        return s;
    }

    private static String getAscii(byte[] b, int off, int len) {
        int n = 0;
        while (n < len && b[off + n] != 0) n++;
        try {
            return new String(b, off, n, StandardCharsets.US_ASCII).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean startsWith(byte[] h) {
        for (int i = 0; i < 8; i++) if (h[i] != MAGIC[i]) return false;
        return true;
    }

    private static int readUpTo(InputStream in, byte[] b, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(b, off + total, len - total);
            if (n < 0) break;
            total += n;
        }
        return total;
    }

    private static void appendScaled(StringBuilder sb, long value, int decimals) {
        long div = 1;
        for (int i = 0; i < decimals; i++) div *= 10;
        if (value < 0) { sb.append('-'); value = -value; }
        sb.append(value / div).append('.');
        String frac = Long.toString(value % div);
        for (int i = frac.length(); i < decimals; i++) sb.append('0');
        sb.append(frac);
    }

    // ---------- tar (ustar) writer ----------

    private static void writeTar(OutputStream out, String name, File file) throws IOException {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        if (nameBytes.length > 100) throw new IOException("文件名过长，无法写入 tar: " + name);
        byte[] h = new byte[512];
        System.arraycopy(nameBytes, 0, h, 0, nameBytes.length);
        putAscii(h, 100, "0000644");
        putAscii(h, 108, "0000000");
        putAscii(h, 116, "0000000");
        putOctal12(h, 124, file.length());
        putOctal12(h, 136, Math.max(0, file.lastModified() / 1000L));
        for (int i = 148; i < 156; i++) h[i] = ' ';
        h[156] = '0';
        putAscii(h, 257, "ustar");
        putAscii(h, 263, "00");
        putAscii(h, 265, "user");
        putAscii(h, 297, "user");
        int sum = 0;
        for (byte b : h) sum += b & 0xFF;
        String chk = String.format(Locale.US, "%06o", sum);
        for (int i = 0; i < 6; i++) h[148 + i] = (byte) chk.charAt(i);
        h[154] = 0;
        h[155] = ' ';
        out.write(h);
        InputStream in = new FileInputStream(file);
        long written = 0;
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); written += n; }
        } finally {
            in.close();
        }
        int pad = (int) ((512 - (written % 512)) % 512);
        if (pad > 0) out.write(new byte[pad]);
        out.write(new byte[1024]);
    }

    private static void putAscii(byte[] b, int off, String s) {
        byte[] sBytes = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(sBytes, 0, b, off, sBytes.length);
        b[off + sBytes.length] = 0;
    }

    private static void putOctal12(byte[] b, int off, long v) {
        if (v < 0) v = 0;
        for (int i = 10; i >= 0; i--) {
            b[off + i] = (byte) ('0' + (v & 7));
            v >>= 3;
        }
        b[off + 11] = 0;
    }

    // ---------- little/big endian readers ----------

    private static int getU16(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }

    private static long getU24(byte[] b, int o) {
        return (b[o] & 0xFFL) | ((b[o + 1] & 0xFFL) << 8) | ((b[o + 2] & 0xFFL) << 16);
    }

    private static int getInt(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static long getLong(byte[] b, int o) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (b[o + i] & 0xFFL);
        return v;
    }
}