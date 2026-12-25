package com.c2monitor;

import android.content.Context;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Date;
import java.util.Locale;

/**
 * Internal raw recorder (always C2LOG v2 binary, fast and compact). The raw file is
 * converted/compressed to the user's chosen format only when exporting.
 * Header: "C2LOG001" + int version(2) + long createdAtMs  (20 bytes)
 * Record: long ts(8) + rate(1) + direction(1) + temp(1) + samplePeriodMs(1)
 *         + 10x24-bit V + 10x24-bit I + 4x10x16-bit (D+, D-, CC1, CC2)
 *         + protocol(10) + maxPower(8) + SRC(8) + POS(8) + PPS(10) + PPS current(12) = 208 bytes.
 * v1 recordings (152-byte records) are still readable by the exporter.
 */
public final class C2Recorder {
    private static final byte[] MAGIC = new byte[]{'C', '2', 'L', 'O', 'G', '0', '0', '1'};
    public static final int RECORD_BYTES = 208;

    private final Context context;
    private File dir;
    private File currentFile;
    private BufferedOutputStream out;
    private boolean recording = false;
    private long recordCount = 0;
    private long startAt = 0;

    public C2Recorder(Context context) {
        this.context = context.getApplicationContext();
    }

    public synchronized boolean isRecording() { return recording; }
    public synchronized long getRecordCount() { return recordCount; }
    public synchronized File getCurrentFile() { return currentFile; }
    public synchronized long getStartAt() { return startAt; }

    public synchronized long getCurrentSize() {
        return currentFile != null && currentFile.exists() ? currentFile.length() : 0;
    }

    /** Base name without extension, used for the exported file. */
    public synchronized String getBaseName() {
        if (currentFile == null) return "c2_record";
        String n = currentFile.getName();
        return n.endsWith(".c2log") ? n.substring(0, n.length() - 6) : n;
    }

    /** 列出内部目录里保存的所有 c2log 原始记录，新的排在前面。 */
    public List<File> listFiles() {
        List<File> out = new ArrayList<>();
        File base = context.getExternalFilesDir(null);
        if (base == null) base = context.getFilesDir();
        File d = new File(base, "records");
        File[] fs = d.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.isFile() && f.getName().endsWith(".c2log") && f.length() >= 20) out.add(f);
            }
        }
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) { return Long.compare(b.lastModified(), a.lastModified()); }
        });
        return out;
    }

    public static long frameCountOf(File f) {
        if (f == null) return 0;
        return Math.max(0, (f.length() - 20) / RECORD_BYTES);
    }

    /** 从原始文件首尾两帧的时间戳算总记录时长（毫秒）。 */
    public static long durationMsOf(File f) {
        if (f == null || !f.isFile()) return 0;
        long len = f.length();
        long frames = (len - 20) / RECORD_BYTES;
        if (frames < 2) return 0;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            raf.seek(20);
            long t0 = readLongLE(raf);
            raf.seek(20 + (frames - 1) * RECORD_BYTES);
            long t1 = readLongLE(raf);
            return Math.max(0, t1 - t0);
        } catch (IOException e) {
            return 0;
        } finally {
            try { if (raf != null) raf.close(); } catch (IOException ignored) {}
        }
    }

    private static long readLongLE(RandomAccessFile raf) throws IOException {
        long v = 0;
        for (int i = 0; i < 8; i++) v |= ((long) (raf.read() & 0xFF)) << (8 * i);
        return v;
    }

    public synchronized boolean start() {
        if (recording) return true;
        try {
            File base = context.getExternalFilesDir(null);
            if (base == null) base = context.getFilesDir();
            dir = new File(base, "records");
            if (!dir.exists() && !dir.mkdirs()) return false;
            String name = "c2_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".c2log";
            currentFile = new File(dir, name);
            out = new BufferedOutputStream(new FileOutputStream(currentFile), 8192);
            startAt = System.currentTimeMillis();
            recordCount = 0;
            byte[] header = new byte[20];
            System.arraycopy(MAGIC, 0, header, 0, 8);
            putInt(header, 8, 2);
            putLong(header, 12, startAt);
            out.write(header);
            out.flush();
            recording = true;
            return true;
        } catch (IOException e) {
            recording = false;
            closeQuietly();
            return false;
        }
    }

    /** Called on the UI thread for every received realtime frame. */
    public synchronized void write(long timestampMs, C2Frame f) {
        if (!recording || out == null) return;
        byte[] r = new byte[RECORD_BYTES];
        int o = 0;
        putLong(r, o, timestampMs); o += 8;
        r[o++] = (byte) f.sampleRateField;
        r[o++] = (byte) f.direction;
        r[o++] = (byte) f.temperature;
        r[o++] = (byte) (f.usbSynthetic ? 5 : Math.max(1, Math.round(f.sampleDtSeconds() * 1000f)));
        for (int k = 0; k < 10; k++, o += 3) putU24(r, o, Math.round(f.voltage[k] * 100000.0));
        for (int k = 0; k < 10; k++, o += 3) putU24(r, o, Math.round(f.current[k] * 100000.0));
        for (int k = 0; k < 10; k++, o += 2) putU16(r, o, Math.round(f.dPlus[k] * 1000.0));
        for (int k = 0; k < 10; k++, o += 2) putU16(r, o, Math.round(f.dMinus[k] * 1000.0));
        for (int k = 0; k < 10; k++, o += 2) putU16(r, o, Math.round(f.cc1[k] * 1000.0));
        for (int k = 0; k < 10; k++, o += 2) putU16(r, o, Math.round(f.cc2[k] * 1000.0));
        o = putAscii(r, o, f.protocol, 10);
        o = putAscii(r, o, f.maxPowerText, 8);
        o = putAscii(r, o, f.srcText, 8);
        o = putAscii(r, o, f.posText, 8);
        o = putAscii(r, o, f.ppsText, 10);
        o = putAscii(r, o, f.ppsCurrentText, 12);
        try {
            out.write(r);
            recordCount++;
            if ((recordCount & 7) == 0) out.flush();
        } catch (IOException ignored) {
        }
    }

    /** Make sure all complete records are visible on disk before exporting a snapshot. */
    public synchronized void flushNow() {
        if (out != null) {
            try { out.flush(); } catch (IOException ignored) {}
        }
    }

    public synchronized File stop() {
        if (!recording) return currentFile;
        recording = false;
        try {
            if (out != null) { out.flush(); out.close(); }
        } catch (IOException ignored) {}
        out = null;
        return currentFile;
    }

    private void closeQuietly() {
        try { if (out != null) out.close(); } catch (IOException ignored) {}
        out = null;
    }

    private static int putAscii(byte[] b, int o, String s, int len) {
        for (int i = 0; i < len; i++) {
            char c = (s != null && i < s.length()) ? s.charAt(i) : 0;
            b[o + i] = (byte) (c >= 0x20 && c <= 0x7E ? c : 0);
        }
        return o + len;
    }

    private static void putU24(byte[] b, int o, long v) {
        if (v < 0) v = 0;
        if (v > 0xFFFFFFL) v = 0xFFFFFFL;
        b[o] = (byte) (v & 0xFF);
        b[o + 1] = (byte) ((v >> 8) & 0xFF);
        b[o + 2] = (byte) ((v >> 16) & 0xFF);
    }

    private static void putU16(byte[] b, int o, long v) {
        if (v < 0) v = 0;
        if (v > 0xFFFFL) v = 0xFFFFL;
        b[o] = (byte) (v & 0xFF);
        b[o + 1] = (byte) ((v >> 8) & 0xFF);
    }

    private static void putInt(byte[] b, int o, int v) {
        b[o] = (byte) (v >>> 24); b[o + 1] = (byte) (v >>> 16);
        b[o + 2] = (byte) (v >>> 8); b[o + 3] = (byte) v;
    }

    private static void putLong(byte[] b, int o, long v) {
        for (int i = 7; i >= 0; i--) { b[o + i] = (byte) (v & 0xFF); v >>>= 8; }
    }
}