package com.c2monitor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/** 仿 C2 安卓 App“C2 USB测试仪”主界面顶部数据区。 */
final class C2OfficialView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    private float v, i, pwr, dp, dm, c1, c2, temp;
    private int direction = 0;
    private float latencyMs = 0f, lossPct = -1f;
    private int rssi = 0;
    private long recordBytes = 0;
    private static final int POW_CAP = 300;
    private final long[] powTs = new long[POW_CAP];
    private final float[] powVals = new float[POW_CAP];
    private int powCount = 0, powHead = 0;
    private long lastPowAddAt = 0;
    private final Path powPath = new Path();
    private final RectF powHit = new RectF();
    private OnPowerChartClickListener powerChartListener;
    interface OnPowerChartClickListener { void onPowerChartClick(); }

    void setOnPowerChartClickListener(OnPowerChartClickListener l) { this.powerChartListener = l; }
    private double ah, wh;
    private long sec;
    private double maxI, maxP;
    private String protocol = "---NA---";
    private String maxPower = "---NA---";
    private String extra = "";

    C2OfficialView(Context c) {
        super(c);
        tp.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
    }

    void update(float v, float i, float pwr, float dp, float dm, float c1, float c2, float temp,
                double ah, double wh, long sec, double maxI, double maxP,
                String protocol, String maxPower, String extra, int direction,
                float latencyMs, int rssi, float lossPct, long recordBytes) {
        this.v = v; this.i = i; this.pwr = pwr; this.dp = dp; this.dm = dm; this.c1 = c1; this.c2 = c2; this.temp = temp;
        this.ah = ah; this.wh = wh; this.sec = sec; this.maxI = maxI; this.maxP = maxP;
        this.protocol = protocol == null ? "" : protocol;
        this.maxPower = maxPower == null ? "" : maxPower;
        this.extra = extra == null ? "" : extra;
        this.direction = direction;
        this.latencyMs = latencyMs;
        this.rssi = rssi;
        this.lossPct = lossPct;
        this.recordBytes = recordBytes;
        long now = System.currentTimeMillis();
        if (now - lastPowAddAt >= 100) {
            lastPowAddAt = now;
            powTs[powHead] = now;
            powVals[powHead] = Float.isNaN(pwr) ? 0f : Math.max(0f, pwr);
            powHead = (powHead + 1) % POW_CAP;
            if (powCount < POW_CAP) powCount++;
        }
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_DOWN) return true;
        if (e.getAction() == MotionEvent.ACTION_UP) {
            if (powHit.contains(e.getX(), e.getY())) {
                performClick();
                if (powerChartListener != null) powerChartListener.onPowerChartClick();
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    @Override protected void onDraw(Canvas c) {
        try {
            float W = getWidth(), H = getHeight();
            if (W < 10 || H < 10) return;
            c.drawColor(Color.parseColor("#0A0E14"));
            float pad = W * 0.018f, gap = W * 0.014f;
            float topH = H * 0.11f;
            float y = pad;
            drawStatus(c, pad, y, W - pad, y + topH);
            y += topH + gap;

            float mainH = H * 0.45f;
            float leftW = (W - pad * 2 - gap) * 0.52f;
            float lx1 = pad + leftW;
            float rx0 = lx1 + gap, rx1 = W - pad;
            float barG = gap * 0.7f;
            float bh = (mainH - barG * 2) / 3f;
            drawBar(c, pad, y, lx1, y + bh, String.format(Locale.US, "%.5f", v), "VBUS", "V", Color.parseColor("#3FAF65"));
            drawBar(c, pad, y + bh + barG, lx1, y + 2 * bh + barG, String.format(Locale.US, "%.5f", i), direction == 1 ? "←" : "→", "A", Color.parseColor("#D95370"));
            drawBar(c, pad, y + 2 * (bh + barG), lx1, y + mainH, String.format(Locale.US, "%.5f", pwr), "PWR", "W", Color.parseColor("#2E9CDB"));
            drawProtocolCard(c, rx0, y, rx1, y + mainH);
            y += mainH + gap;

            float botH = H - pad - y;
            float halfW = (W - pad * 2 - gap) * 0.48f;
            float lbh = (botH - barG) / 2f;
            drawBar(c, pad, y, pad + halfW, y + lbh, String.format(Locale.US, "%.5f", ah), "", "Ah", Color.parseColor("#8B2BE2"));
            drawBar(c, pad, y + lbh + barG, pad + halfW, y + botH, String.format(Locale.US, "%.5f", wh), "", "Wh", Color.parseColor("#1F4FE0"));
            float tx0 = pad + halfW + gap;
            drawTime(c, tx0, y, W - pad, y + botH * 0.46f);
            float by0 = y + botH * 0.52f;
            drawRecordBlock(c, tx0, by0, W - pad, y + botH, recordBytes);
        } catch (Throwable ignored) {}
    }

    private void drawStatus(Canvas c, float x0, float y0, float x1, float y1) {
        r.set(x0, y0, x1, y1);
        p.setColor(Color.parseColor("#14181F"));
        c.drawRoundRect(r, 8, 8, p);
        float h = y1 - y0, w = x1 - x0;
        // 左侧温度
        txt(c, temp > 0.1f ? String.format(Locale.US, "%.0f°C", temp) : "--°C", x0 + w * 0.03f, y0 + h * 0.68f, h * 0.46f, Color.WHITE, Paint.Align.LEFT, w * 0.20f);
        // 右侧三个指标：延迟 / 信号 / 丢包
        float mx = x0 + w * 0.24f;
        float cw = (x1 - mx - w * 0.02f) / 3f;
        String lat = latencyMs > 0 ? String.format(Locale.US, "%.0fms", latencyMs) : "--";
        String sig = rssi < 0 ? String.format(Locale.US, "%ddBm", rssi) : "--";
        String loss = lossPct >= 0 ? String.format(Locale.US, "%.1f%%", lossPct) : "--";
        drawMetric(c, mx, y0, mx + cw, y1, "延迟", lat);
        drawMetric(c, mx + cw, y0, mx + 2 * cw, y1, "信号", sig);
        drawMetric(c, mx + 2 * cw, y0, x1 - w * 0.02f, y1, "丢包", loss);
    }

    private void drawMetric(Canvas c, float x0, float y0, float x1, float y1, String label, String value) {
        float h = y1 - y0, w = x1 - x0, cx = (x0 + x1) / 2f;
        txt(c, label, cx, y0 + h * 0.36f, h * 0.22f, Color.parseColor("#8C99A8"), Paint.Align.CENTER, w * 0.90f);
        txt(c, value, cx, y0 + h * 0.80f, h * 0.34f, Color.WHITE, Paint.Align.CENTER, w * 0.90f);
    }

    private void drawProtocolCard(Canvas c, float x0, float y0, float x1, float y1) {
        float w = x1 - x0, h = y1 - y0;
        r.set(x0, y0, x1, y1);
        p.setColor(Color.parseColor("#15191F"));
        c.drawRoundRect(r, 8, 8, p);
        String proto = protocol.trim();
        if (proto.isEmpty() || proto.startsWith("---") || proto.startsWith("USB")) proto = "---NA---";
        String name = proto, detail = "";
        int sp = proto.indexOf(' ');
        if (sp > 0) { name = proto.substring(0, sp); detail = proto.substring(sp).trim(); }
        txt(c, name, x0 + w * 0.07f, y0 + h * 0.20f, h * 0.17f, Color.WHITE, Paint.Align.LEFT, w * 0.86f);
        txt(c, (maxPower == null || maxPower.isEmpty() || maxPower.startsWith("---")) ? "---NA---" : maxPower,
                x0 + w * 0.07f, y0 + h * 0.34f, h * 0.12f, Color.WHITE, Paint.Align.LEFT, w * 0.86f);
        if (!detail.isEmpty()) txt(c, detail, x0 + w * 0.07f, y0 + h * 0.45f, h * 0.12f, Color.WHITE, Paint.Align.LEFT, w * 0.86f);

        // 下方改为实时功率小曲线（原 D+/CC1/D-/CC2 位置）
        float bx = x0 + w * 0.05f, bw = w * 0.90f;
        float by = y0 + h * 0.53f, bh = h * 0.42f;
        powHit.set(bx, by, bx + bw, by + bh);
        drawPowerChart(c, bx, by, bx + bw, by + bh);
    }

    private void drawPowerChart(Canvas c, float x0, float y0, float x1, float y1) {
        float w = x1 - x0, h = y1 - y0;
        r.set(x0, y0, x1, y1);
        p.setColor(Color.parseColor("#0D141C"));
        c.drawRoundRect(r, 5, 5, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, h * 0.018f));
        p.setColor(Color.parseColor("#253246"));
        c.drawRoundRect(r, 5, 5, p);
        p.setStyle(Paint.Style.FILL);
        txt(c, "功率 W", x0 + w * 0.04f, y0 + h * 0.23f, h * 0.15f, Color.parseColor("#8FA6C2"), Paint.Align.LEFT, w * 0.35f);
        if (powCount < 2) {
            txt(c, "等待数据", (x0 + x1) / 2f, y0 + h * 0.68f, h * 0.18f, Color.parseColor("#5E7188"), Paint.Align.CENTER, w * 0.85f);
            return;
        }
        // 取最近 20 秒
        long now = powTs[(powHead - 1 + POW_CAP) % POW_CAP];
        long cutoff = now - 20000L;
        int start = (powHead - powCount + POW_CAP) % POW_CAP;
        int visible = 0;
        float min = Float.MAX_VALUE, max = -Float.MAX_VALUE, last = 0;
        for (int k = 0; k < powCount; k++) {
            int idx = (start + k) % POW_CAP;
            if (powTs[idx] < cutoff) continue;
            float v = powVals[idx];
            if (v < min) min = v;
            if (v > max) max = v;
            last = v;
            visible++;
        }
        if (visible < 2) return;
        if (max - min < 0.05f) { max += 0.5f; min = Math.max(0f, min - 0.5f); }
        else { float pad = (max - min) * 0.12f; max += pad; min = Math.max(0f, min - pad); }
        float top = y0 + h * 0.30f, bottom = y1 - h * 0.09f;
        float span = Math.max(0.01f, max - min);
        // 两条参考横线
        p.setColor(Color.parseColor("#1C2A3C"));
        p.setStrokeWidth(1f);
        c.drawLine(x0 + w * 0.03f, top, x1 - w * 0.03f, top, p);
        c.drawLine(x0 + w * 0.03f, bottom, x1 - w * 0.03f, bottom, p);
        powPath.reset();
        boolean first = true;
        int drawn = 0;
        for (int k = 0; k < powCount; k++) {
            int idx = (start + k) % POW_CAP;
            if (powTs[idx] < cutoff) continue;
            float px = x0 + w * 0.03f + (x1 - x0) * 0.94f * drawn / Math.max(1, visible - 1);
            float py = bottom - (powVals[idx] - min) / span * (bottom - top);
            if (first) { powPath.moveTo(px, py); first = false; }
            else powPath.lineTo(px, py);
            drawn++;
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, h * 0.045f));
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(Color.parseColor("#35B6F0"));
        c.drawPath(powPath, p);
        p.setStyle(Paint.Style.FILL);
        txt(c, String.format(Locale.US, "%.1f", last), x1 - w * 0.04f, y0 + h * 0.23f, h * 0.15f, Color.parseColor("#7DD3FC"), Paint.Align.RIGHT, w * 0.30f);
    }

    private void drawMini(Canvas c, float x0, float y0, float x1, float y1, String label, float val, int bg) {
        r.set(x0, y0, x1, y1);
        p.setColor(bg);
        c.drawRoundRect(r, 3, 3, p);
        float h = y1 - y0, w = x1 - x0;
        txt(c, label, x0 + w * 0.06f, y0 + h * 0.68f, h * 0.45f, Color.WHITE, Paint.Align.LEFT, w * 0.36f);
        txt(c, String.format(Locale.US, "%.3f", val), x1 - w * 0.06f, y0 + h * 0.70f, h * 0.56f, Color.WHITE, Paint.Align.RIGHT, w * 0.60f);
    }

    private void drawBar(Canvas c, float x0, float y0, float x1, float y1, String value, String topUnit, String bigUnit, int bg) {
        r.set(x0, y0, x1, y1);
        p.setColor(bg);
        c.drawRoundRect(r, 6, 6, p);
        float w = x1 - x0, h = y1 - y0;
        float unitW = w * 0.15f;
        float maxW = w - unitW - w * 0.035f;
        float big = Math.min(h * 0.72f, w * 0.205f);
        float baseY = y0 + h * 0.82f;
        txt(c, value, x0 + w * 0.03f, baseY, big, Color.WHITE, Paint.Align.LEFT, maxW);
        if (topUnit != null && !topUnit.isEmpty()) txt(c, topUnit, x1 - w * 0.025f, y0 + h * 0.29f, h * 0.19f, Color.WHITE, Paint.Align.RIGHT, unitW);
        txt(c, bigUnit, x1 - w * 0.025f, baseY, h * 0.46f, Color.WHITE, Paint.Align.RIGHT, unitW);
    }

    /** 积木块样式显示当前记录文件大小（C2LOG 原始大小）。 */
    private void drawRecordBlock(Canvas c, float x0, float y0, float x1, float y1, long bytes) {
        float w = x1 - x0, h = y1 - y0;
        float studH = Math.max(2f, h * 0.10f), studW = w * 0.10f;
        // 顶部积木凸点
        p.setColor(Color.parseColor("#2C9E72"));
        for (int i = 0; i < 3; i++) {
            float sx = x0 + w * (0.10f + i * 0.13f);
            r.set(sx, y0, sx + studW, y0 + studH * 1.25f);
            c.drawRoundRect(r, studH * 0.5f, studH * 0.5f, p);
        }
        r.set(x0, y0 + studH, x1, y1);
        p.setColor(Color.parseColor("#123326"));
        c.drawRoundRect(r, 6, 6, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, h * 0.035f));
        p.setColor(Color.parseColor("#3FAF65"));
        c.drawRoundRect(r, 6, 6, p);
        p.setStyle(Paint.Style.FILL);
        txt(c, "记录大小", x0 + w * 0.05f, y0 + h * 0.50f, h * 0.22f, Color.parseColor("#9AD6B4"), Paint.Align.LEFT, w * 0.34f);
        txt(c, formatBytes(bytes), x1 - w * 0.05f, y0 + h * 0.86f, h * 0.40f, Color.WHITE, Paint.Align.RIGHT, w * 0.58f);
    }

    private static String formatBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        return String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0));
    }

    private void drawTime(Canvas c, float x0, float y0, float x1, float y1) {
        r.set(x0, y0, x1, y1);
        p.setColor(Color.parseColor("#F39A0A"));
        c.drawRoundRect(r, 6, 6, p);
        float w = x1 - x0, h = y1 - y0;
        long s = Math.max(0, sec);
        String tm = String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
        float unitW = w * 0.18f;
        txt(c, tm, x0 + w * 0.04f, y0 + h * 0.78f, h * 0.66f, Color.WHITE, Paint.Align.LEFT, w - unitW - w * 0.05f);
        float cx = x1 - w * 0.11f, cy = y0 + h * 0.5f, cr = h * 0.30f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, h * 0.06f));
        p.setColor(Color.WHITE);
        c.drawCircle(cx, cy, cr, p);
        c.drawLine(cx, cy, cx, cy - cr * 0.55f, p);
        c.drawLine(cx, cy, cx + cr * 0.45f, cy + cr * 0.1f, p);
        p.setStyle(Paint.Style.FILL);
    }

    private void txt(Canvas c, String s, float x, float y, float size, int color, Paint.Align align, float maxW) {
        if (s == null) s = "";
        tp.setTextSize(size);
        tp.setColor(color);
        tp.setTextAlign(align);
        float w = tp.measureText(s);
        if (maxW > 0 && w > maxW && w > 0.01f) tp.setTextSize(size * maxW / w);
        c.drawText(s, x, y, tp);
    }
}
