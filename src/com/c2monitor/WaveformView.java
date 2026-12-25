package com.c2monitor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

/** Three stacked rolling charts: voltage, current, power. */
public final class WaveformView extends View {
    private static final int CAP = 1800; // USB 防抖后约 20 点/秒 -> 约 90 秒
    /** 曲线窗口固定显示最近 20 秒，横向按时间滚动，不再把全部历史压缩到一屏。 */
    private static final long WINDOW_MS = 20000L;
    private final long[] ts = new long[CAP];
    private final float[] vs = new float[CAP];
    private final float[] is = new float[CAP];
    private int count = 0;
    private int head = 0;

    private final Paint bg = new Paint();
    private final Paint grid = new Paint();
    private final Paint text = new Paint();
    private final Paint label = new Paint();
    private final Paint line = new Paint();
    private final Path path = new Path();
    private final float d;

    public WaveformView(Context c, AttributeSet a) {
        super(c, a);
        d = getResources().getDisplayMetrics().density;
        bg.setColor(Color.parseColor("#0E1626"));
        bg.setStyle(Paint.Style.FILL);
        grid.setColor(Color.parseColor("#22314A"));
        grid.setStrokeWidth(1 * d);
        text.setColor(Color.parseColor("#8FA3BF"));
        text.setTextSize(10 * d);
        text.setAntiAlias(true);
        label.setColor(Color.parseColor("#E6EDF7"));
        label.setTextSize(13 * d);
        label.setAntiAlias(true);
        label.setTypeface(Typeface.MONOSPACE);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(2 * d);
        line.setAntiAlias(true);
        line.setStrokeJoin(Paint.Join.ROUND);
    }

    /** Append one debounced point (USB: 10-sample average every ~50ms; BLE: one frame average every 200/500ms). */
    public void addSample(float v, float cur) {
        addSample(System.currentTimeMillis(), v, cur);
    }

    public void addSample(long timestampMs, float v, float cur) {
        synchronized (this) {
            ts[head] = timestampMs;
            vs[head] = v;
            is[head] = cur;
            head = (head + 1) % CAP;
            if (count < CAP) count++;
        }
    }

    public void addSamples(float[] v, float[] cur) {
        long now = System.currentTimeMillis();
        synchronized (this) {
            for (int k = 0; k < v.length; k++) {
                ts[head] = now;
                vs[head] = v[k];
                is[head] = cur[k];
                head = (head + 1) % CAP;
                if (count < CAP) count++;
            }
        }
    }

    /** Redraw on the UI refresh interval; samples themselves are always buffered. */
    public void redraw() { postInvalidate(); }

    public void clear() {
        synchronized (this) { count = 0; head = 0; }
        postInvalidate();
    }

    private float get(int channel, int logicalIdx) {
        int start = (head - count + CAP) % CAP;
        int idx = (start + logicalIdx) % CAP;
        if (channel == 0) return vs[idx];
        if (channel == 1) return is[idx];
        return vs[idx] * is[idx];
    }

    private long getTs(int logicalIdx) {
        int start = (head - count + CAP) % CAP;
        return ts[(start + logicalIdx) % CAP];
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        canvas.drawRect(0, 0, w, h, bg);
        if (w <= 0 || h <= 0) return;

        int n;
        long latestTs;
        int firstVisible;
        synchronized (this) {
            n = count;
            latestTs = n > 0 ? getTs(n - 1) : 0;
            firstVisible = 0;
            long cutoff = latestTs - WINDOW_MS;
            while (firstVisible < n - 1 && getTs(firstVisible) < cutoff) firstVisible++;
        }
        int visible = n - firstVisible;
        float plotLeft = 34 * d;
        float plotRight = w - 10 * d;
        float plotW = Math.max(1f, plotRight - plotLeft);
        int laneH = h / 3;
        String[] names = {"电压 V", "电流 A", "功率 W"};
        String[] units = {"V", "A", "W"};
        int[] colors = {Color.parseColor("#38BDF8"), Color.parseColor("#FB923C"), Color.parseColor("#34D399")};
        for (int lane = 0; lane < 3; lane++) {
            int top = lane * laneH;
            int bottom = top + laneH;
            int padTop = top + (int) (24 * d);
            int padBottom = bottom - (int) (8 * d);
            for (int g = 1; g < 4; g++) {
                float y = padTop + (padBottom - padTop) * g / 4f;
                canvas.drawLine(0, y, w, y, grid);
            }
            for (int g = 1; g < 4; g++) {
                float x = w * g / 4f;
                canvas.drawLine(x, padTop, x, padBottom, grid);
            }
            float min = Float.MAX_VALUE, max = -Float.MAX_VALUE, last = 0;
            if (visible > 0) {
                for (int i = firstVisible; i < n; i++) {
                    float val = get(lane, i);
                    if (val < min) min = val;
                    if (val > max) max = val;
                    if (i == n - 1) last = val;
                }
            } else {
                min = 0; max = 1;
            }
            float span = max - min;
            if (span < 1e-6f) {
                float pad = Math.max(Math.abs(max) * 0.05f, lane == 0 ? 0.1f : (lane == 1 ? 0.05f : 0.5f));
                min -= pad; max += pad; span = max - min;
            } else {
                float pad = span * 0.08f;
                min -= pad; max += pad; span = max - min;
            }
            label.setColor(colors[lane]);
            canvas.drawText(names[lane], 10 * d, top + 17 * d, label);
            text.setColor(Color.parseColor("#C7D3E6"));
            String live = n > 0 ? String.format("%.5f %s", last, units[lane]) : "--";
            float tw = text.measureText(live);
            canvas.drawText(live, w - tw - 10 * d, top + 17 * d, text);
            text.setColor(Color.parseColor("#7E93B0"));
            canvas.drawText(String.format("%.3f", max), 6 * d, padTop + 10 * d, text);
            canvas.drawText(String.format("%.3f", min), 6 * d, padBottom, text);

            if (visible > 1) {
                path.reset();
                int maxPts = 900;
                int step = Math.max(1, visible / maxPts);
                boolean first = true;
                for (int i = firstVisible; i < n; i += step) {
                    // 固定 20 秒时间窗：最新点在右边，越旧越靠左，整条曲线随时间向左滚动。
                    float x = plotRight - (latestTs - getTs(i)) / (float) WINDOW_MS * plotW;
                    if (x < plotLeft) continue;
                    float val = get(lane, i);
                    float y = padBottom - (val - min) / span * (padBottom - padTop);
                    if (first) { path.moveTo(x, y); first = false; }
                    else path.lineTo(x, y);
                }
                // Always include the newest point at the right edge.
                float y = padBottom - (last - min) / span * (padBottom - padTop);
                path.lineTo(plotRight, y);
                line.setColor(colors[lane]);
                canvas.drawPath(path, line);
            }
            if (lane > 0) canvas.drawLine(0, top, w, top, grid);
        }
    }
}