package com.c2monitor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import java.util.Locale;

/** C2 真机主界面下方三条：CAP(Ah) 紫、EN(Wh) 蓝、TIME 橙。 */
final class C2StatsView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private double ah, wh;
    private long sec;

    C2StatsView(Context c) {
        super(c);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
    }

    void update(double ah, double wh, long sec) {
        this.ah = ah; this.wh = wh; this.sec = sec;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        try {
            float W = getWidth(), H = getHeight();
            if (W < 10 || H < 10) return;
            c.drawColor(Color.parseColor("#07101D"));
            float pad = W * 0.018f, gap = H * 0.045f;
            float bh = (H - pad * 2 - gap * 2) / 3f;
            drawBar(c, pad, pad, W - pad, pad + bh, String.format(Locale.US, "%.5f", ah), "CAP", "Ah", Color.parseColor("#7C6FD1"));
            drawBar(c, pad, pad + bh + gap, W - pad, pad + 2 * bh + gap, String.format(Locale.US, "%.5f", wh), "EN", "Wh", Color.parseColor("#2A98DF"));
            long s = Math.max(0, sec);
            String tm = String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
            drawTime(c, pad, pad + 2 * (bh + gap), W - pad, pad + 2 * (bh + gap) + bh, tm, "TIME", Color.parseColor("#E29A33"));
        } catch (Throwable ignored) {}
    }

    private void drawBar(Canvas c, float x0, float y0, float x1, float y1, String value, String topUnit, String bigUnit, int bg) {
        r.set(x0, y0, x1, y1);
        p.setColor(bg);
        c.drawRoundRect(r, 5, 5, p);
        float w = x1 - x0, h = y1 - y0;
        float unitW = w * 0.14f;
        float maxW = w - unitW - w * 0.045f;
        String first = value.length() > 2 ? value.substring(0, value.length() - 2) : value;
        String tail = value.length() > 2 ? value.substring(value.length() - 2) : "";
        float big = Math.min(h * 0.78f, w * 0.20f);
        float baseY = y0 + h * 0.82f;
        tp.setTextSize(big);
        float wFirst = tp.measureText(first), wTail = tail.isEmpty() ? 0 : tp.measureText(tail) * 0.58f;
        if (wFirst + wTail > maxW) {
            big *= maxW / (wFirst + wTail);
            tp.setTextSize(big);
            wFirst = tp.measureText(first); wTail = tail.isEmpty() ? 0 : tp.measureText(tail) * 0.58f;
        }
        txt(c, first, x0 + w * 0.025f, baseY, big, Color.WHITE, Paint.Align.LEFT, maxW);
        if (!tail.isEmpty()) txt(c, tail, x0 + w * 0.025f + wFirst + 1, baseY - big * 0.36f, big * 0.58f, Color.WHITE, Paint.Align.LEFT, w * 0.2f);
        txt(c, topUnit, x1 - w * 0.025f, y0 + h * 0.28f, h * 0.21f, Color.WHITE, Paint.Align.RIGHT, unitW);
        txt(c, bigUnit, x1 - w * 0.025f, baseY, h * 0.48f, Color.WHITE, Paint.Align.RIGHT, unitW);
    }

    private void drawTime(Canvas c, float x0, float y0, float x1, float y1, String time, String topUnit, int bg) {
        r.set(x0, y0, x1, y1);
        p.setColor(bg);
        c.drawRoundRect(r, 5, 5, p);
        float w = x1 - x0, h = y1 - y0;
        float unitW = w * 0.14f;
        float maxW = w - unitW - w * 0.045f;
        float big = Math.min(h * 0.74f, w * 0.17f);
        txt(c, time, x0 + w * 0.025f, y0 + h * 0.82f, big, Color.WHITE, Paint.Align.LEFT, maxW);
        txt(c, topUnit, x1 - w * 0.025f, y0 + h * 0.30f, h * 0.21f, Color.WHITE, Paint.Align.RIGHT, unitW);
        // 右下角简单时钟图标
        float cx = x1 - w * 0.075f, cy = y0 + h * 0.68f, cr = h * 0.16f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, h * 0.035f));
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
