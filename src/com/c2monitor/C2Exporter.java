package com.c2monitor;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** Android side of export: writes the converted/compressed recording into Download/C2Monitor. */
public final class C2Exporter {
    public static final class Result {
        public final String displayPath;
        public final String fileName;
        public final long bytes;

        Result(String displayPath, String fileName, long bytes) {
            this.displayPath = displayPath;
            this.fileName = fileName;
            this.bytes = bytes;
        }
    }

    private C2Exporter() {}

    public static Result export(Context context, File raw, String baseName, String format, String compression) throws IOException {
        if (raw == null || !raw.exists()) throw new IOException("没有可导出的记录文件");
        String fileName = C2ExportCore.exportName(baseName, format, compression);
        if (Build.VERSION.SDK_INT >= 29) {
            return exportMediaStore(context, raw, baseName, format, compression, fileName);
        }
        return exportLegacy(context, raw, baseName, format, compression, fileName);
    }

    /** 导出纯文本（USB 原始抓包、表内记录 CSV 等）到 下载/C2Monitor。 */
    public static Result exportText(Context context, String fileName, String content) throws IOException {
        return exportText(context, fileName, content, "text/plain");
    }

    public static Result exportText(Context context, String fileName, String content, String mime) throws IOException {
        byte[] data = content.getBytes("UTF-8");
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = context.getContentResolver();
            Uri uri = null;
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime == null ? "text/plain" : mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/C2Monitor");
                cv.put(MediaStore.Downloads.IS_PENDING, 1);
                uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new IOException("无法在“下载/C2Monitor”创建文件");
                OutputStream os = cr.openOutputStream(uri);
                if (os == null) throw new IOException("无法打开下载目录输出流");
                os.write(data);
                os.close();
                String actualName = fileName;
                Cursor c = cr.query(uri, new String[]{MediaStore.Downloads.DISPLAY_NAME}, null, null, null);
                if (c != null) {
                    try {
                        if (c.moveToFirst()) {
                            String s = c.getString(0);
                            if (s != null && !s.isEmpty()) actualName = s;
                        }
                    } finally { c.close(); }
                }
                cv.clear();
                cv.put(MediaStore.Downloads.IS_PENDING, 0);
                cr.update(uri, cv, null, null);
                return new Result("下载/C2Monitor/" + actualName, actualName, data.length);
            } catch (Exception | LinkageError e) {
                if (uri != null) { try { cr.delete(uri, null, null); } catch (Exception ignored) {} }
                if (e instanceof IOException) throw (IOException) e;
                throw new IOException(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
        }
        File base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (base == null) base = context.getFilesDir();
        File dir = new File(base, "C2Monitor");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建下载目录");
        File dst = new File(dir, fileName);
        FileOutputStream fos = new FileOutputStream(dst);
        try {
            fos.write(data);
            fos.close();
        } catch (IOException e) {
            try { fos.close(); } catch (Exception ignored) {}
            throw e;
        }
        return new Result(dst.getAbsolutePath(), dst.getName(), data.length);
    }

    private static Result exportMediaStore(Context context, File raw, String baseName, String format,
                                           String compression, String fileName) throws IOException {
        ContentResolver cr = context.getContentResolver();
        Uri uri = null;
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Downloads.MIME_TYPE, mimeOf(format, compression));
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/C2Monitor");
            cv.put(MediaStore.Downloads.IS_PENDING, 1);
            uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IOException("无法在“下载/C2Monitor”创建文件");
            OutputStream os = cr.openOutputStream(uri);
            if (os == null) throw new IOException("无法打开下载目录输出流");
            CountingOutputStream counter = new CountingOutputStream(os);
            C2ExportCore.exportToStream(raw, baseName, format, compression, context.getCacheDir(), counter);
            counter.close();
            long bytes = counter.count;
            String actualName = fileName;
            Cursor c = cr.query(uri, new String[]{MediaStore.Downloads.DISPLAY_NAME}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        String s = c.getString(0);
                        if (s != null && !s.isEmpty()) actualName = s;
                    }
                } finally {
                    c.close();
                }
            }
            cv.clear();
            cv.put(MediaStore.Downloads.IS_PENDING, 0);
            cr.update(uri, cv, null, null);
            return new Result("下载/C2Monitor/" + actualName, actualName, bytes);
        } catch (Exception | LinkageError e) {
            if (uri != null) {
                try { cr.delete(uri, null, null); } catch (Exception ignored) {}
            }
            if (e instanceof IOException) throw (IOException) e;
            String msg = e.getMessage();
            throw new IOException(msg == null ? e.getClass().getSimpleName() : msg);
        }
    }

    private static Result exportLegacy(Context context, File raw, String baseName, String format,
                                       String compression, String fileName) throws IOException {
        File base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (base == null) base = context.getFilesDir();
        File dir = new File(base, "C2Monitor");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建下载目录");
        File dst = new File(dir, fileName);
        if (dst.exists()) {
            int dot = fileName.indexOf('.');
            String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
            String tail = dot > 0 ? fileName.substring(dot) : "";
            int i = 2;
            while (dst.exists()) {
                dst = new File(dir, stem + "_" + i + tail);
                i++;
            }
        }
        File part = new File(dir, dst.getName() + ".part");
        FileOutputStream fos = new FileOutputStream(part);
        try {
            C2ExportCore.exportToStream(raw, baseName, format, compression, context.getCacheDir(), fos);
            fos.close();
            if (!part.renameTo(dst)) throw new IOException("保存文件失败");
            return new Result(dst.getAbsolutePath(), dst.getName(), dst.length());
        } catch (Exception | LinkageError e) {
            try { fos.close(); } catch (Exception ignored) {}
            part.delete();
            if (e instanceof IOException) throw (IOException) e;
            String msg = e.getMessage();
            throw new IOException(msg == null ? e.getClass().getSimpleName() : msg);
        }
    }

    private static String mimeOf(String format, String compression) {
        if (C2Settings.COMP_ZIP.equals(compression)) return "application/zip";
        if (C2Settings.COMP_TARGZ.equals(compression)) return "application/gzip";
        return C2Settings.FORMAT_CSV.equals(format) ? "text/csv" : "application/octet-stream";
    }

    private static final class CountingOutputStream extends FilterOutputStream {
        long count = 0;

        CountingOutputStream(OutputStream out) { super(out); }

        @Override public void write(int b) throws IOException { out.write(b); count++; }
        @Override public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); count += len; }
        @Override public void close() throws IOException { out.close(); }
    }
}