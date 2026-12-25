package com.c2monitor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import android.view.MotionEvent;
import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** 仿正点原子 C2 真机屏幕：主界面（电压/电流/功率/协议/CC）与协议测试页。 */
final class C2FaceView extends View {
    public static final int MODE_MAIN = 0;
    public static final int MODE_PROTO = 1;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    private int mode = MODE_MAIN;
    private float voltage, current, power, dplus, dminus, cc1, cc2, temp;
    private String protocol = "";
    private String maxPower = "";
    private String pdDetail = "";
    private String mipdDetail = "";
    private String lenovoDetail = "";
    private int direction = 0;
    private String liveKey = "";
    private final Set<String> detected = new HashSet<>();
    private String drawErr = "";
    private OnTileListener tileListener;
    private static final String[] R2 = {"qc2", "qc3"};
    private static final String[] R3A = {"qc4", "qc5", "apple"};
    private static final String[] R3B = {"bc12", "pe1", "pe2"};
    private static final String[] R2B = {"fcp", "vfcp"};
    private static final String[] R2C = {"scp", "afc"};
    private static final String[] R2D = {"vooc", "svooc"};
    private static final String[] R1 = {"ufcs"};

    interface OnTileListener { void onTile(String key, String label); }

    void setOnTileListener(OnTileListener l) { tileListener = l; }

    boolean isProtocolOn(String key) { return on(key); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (mode == MODE_PROTO && tileListener != null) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) return true;
            if (e.getAction() == MotionEvent.ACTION_UP) {
                String k = hitTile(e.getX(), e.getY());
                if (k != null) {
                    tileListener.onTile(k, labelOf(k));
                    return true;
                }
            }
        }
        return super.onTouchEvent(e);
    }

    private String labelOf(String k) {
        if ("pd".equals(k)) return "PD3.0";
        if ("qc2".equals(k)) return "QC2.0";
        if ("qc3".equals(k)) return "QC3.0";
        if ("qc4".equals(k)) return "QC4";
        if ("qc5".equals(k)) return "QC5";
        if ("apple".equals(k)) return "APPLE";
        if ("bc12".equals(k)) return "BC1.2";
        if ("pe1".equals(k)) return "PE1.1";
        if ("pe2".equals(k)) return "PE2.0";
        if ("fcp".equals(k)) return "FCP";
        if ("vfcp".equals(k)) return "VFCP";
        if ("scp".equals(k)) return "SCP";
        if ("afc".equals(k)) return "AFC";
        if ("vooc".equals(k)) return "VOOC";
        if ("svooc".equals(k)) return "SVOOC";
        if ("ufcs".equals(k)) return "UFCS";
        if ("mipd".equals(k)) return "MIPD";
        if ("lenovo".equals(k)) return "Lenovo";
        return k;
    }

    private String hitTile(float px, float py) {
        float W = getWidth(), H = getHeight();
        if (W < 10 || H < 10) return null;
        float pad = W * 0.018f, gap = H * 0.007f;
        float x0 = pad, x1 = W - pad;
        float topH = H * 0.155f;
        float rows = 7;
        float rowH = (H - pad * 2 - topH - gap * rows) / rows;
        float y = pad;
        if (py <= y + topH) return "pd";
        y += topH + gap;
        String[][] rowKeys = {R2, R3A, R3B, R2B, R2C, R2D, R1};
        for (int r = 0; r < rowKeys.length; r++) {
            if (py >= y && py <= y + rowH && px >= x0 && px <= x1) {
                int n = rowKeys[r].length;
                float g = rowH * 0.08f;
                float tw = (x1 - x0 - g * (n - 1)) / n;
                for (int i = 0; i < n; i++) {
                    float lx0 = x0 + i * (tw + g);
                    if (px >= lx0 && px <= lx0 + tw) return rowKeys[r][i];
                }
            }
            y += rowH + gap;
        }
        return null;
    }

    C2FaceView(Context c) {
        super(c);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        p.setStyle(Paint.Style.FILL);
    }

    void setMode(int m) {
        mode = m;
        invalidate();
    }

    int getMode() { return mode; }

    void updateMain(float v, float i, float pwr, float dp, float dm, float c1, float c2, float t, String proto) {
        updateMain(v, i, pwr, dp, dm, c1, c2, t, proto, 0);
    }

    void updateMain(float v, float i, float pwr, float dp, float dm, float c1, float c2, float t, String proto, int direction) {
        this.direction = direction;
        voltage = v; current = i; power = pwr; dplus = dp; dminus = dm; cc1 = c1; cc2 = c2; temp = t;
        protocol = proto == null ? "" : proto;
        String lk = keyOf(protocol);
        liveKey = lk == null ? "" : lk;
        invertInvalidate();
    }

    void updateProtocol(String proto, String mp) {
        if (proto != null && !proto.startsWith("---")) protocol = proto;
        maxPower = mp == null ? "" : mp;
        invertInvalidate();
    }

    void resetDetected() {
        detected.clear();
        pdDetail = "";
        mipdDetail = "";
        lenovoDetail = "";
        invertInvalidate();
    }

    /** 协议检测结果逐条写入：present=true 高亮，false 变暗。 */
    void noteProtocol(String text, boolean present) {
        String k = keyOf(text);
        if (k == null) return;
        String trimmed = text == null ? "" : text.trim();
        if (present) {
            detected.add(k);
            if ("pd".equals(k)) pdDetail = trimmed;
            else if ("mipd".equals(k)) mipdDetail = trimmed;
            else if ("lenovo".equals(k)) lenovoDetail = trimmed;
        } else {
            detected.remove(k);
            if ("mipd".equals(k)) mipdDetail = "";
            else if ("lenovo".equals(k)) lenovoDetail = "";
        }
        invertInvalidate();
    }

    static String keyOf(String name) {
        if (name == null) return null;
        String u = name.trim().toUpperCase(Locale.US);
        if (u.isEmpty() || u.startsWith("---")) return null;
        if (u.contains("SVOOC")) return "svooc";
        if (u.contains("VOOC")) return "vooc";
        if (u.contains("UFCS")) return "ufcs";
        if (u.contains("SCP")) return "scp";
        if (u.contains("AFC")) return "afc";
        if (u.contains("VFCP")) return "vfcp";
        if (u.contains("FCP")) return "fcp";
        if (u.contains("APPLE")) return "apple";
        if (u.contains("BC1.4") || u.contains("BC1.2") || u.contains("BC 1.2")) return "bc12";
        if (u.contains("PE2")) return "pe2";
        if (u.contains("PE1")) return "pe1";
        if (u.contains("QC5")) return "qc5";
        if (u.contains("QC4")) return "qc4";
        if (u.contains("QC3")) return "qc3";
        if (u.contains("QC2")) return "qc2";
        if (u.contains("MIPD")) return "mipd";
        if (u.contains("LENOVO")) return "lenovo";
        if (u.contains("PD")) return "pd";
        return null;
    }

    private void invertInvalidate() { invalidate(); }

    /** MIPD / Lenovo 是私有协议，显示优先级高于公版 PD；检测到它们时不再显示公版 PD。 */
    private String privateVariant() {
        if (detected.contains("mipd") || "mipd".equals(liveKey)) return "mipd";
        if (detected.contains("lenovo") || "lenovo".equals(liveKey)) return "lenovo";
        return null;
    }

    String privateProtocolKey() { return privateVariant(); }

    String privateProtocolLabel() {
        String v = privateVariant();
        return v == null ? null : labelOf(v);
    }

    private String privateDetailFor(String v) {
        String d = "mipd".equals(v) ? mipdDetail : lenovoDetail;
        if (d == null || d.isEmpty()) d = "mipd".equals(v) ? "MIPD" : "Lenovo";
        return d;
    }

    private boolean on(String key) {
        if ("pd".equals(key)) {
            return privateVariant() == null && (detected.contains("pd") || "pd".equals(liveKey));
        }
        return detected.contains(key) || key.equals(liveKey);
    }

    private int dim(int color) {
        int rr = Color.red(color), gg = Color.green(color), bb = Color.blue(color);
        return Color.rgb(12 + rr / 7, 20 + gg / 7, 32 + bb / 7);
    }

    @Override protected void onDraw(Canvas c) {
        try {
            float W = getWidth(), H = getHeight();
            if (W < 10 || H < 10) return;
            c.drawColor(Color.parseColor("#07101D"));
            p.setColor(Color.parseColor("#081426"));
            c.drawRoundRect(new RectF(0, 0, W, H), W * 0.03f, W * 0.03f, p);
            if (mode == MODE_PROTO) drawProtocolFace(c, W, H);
            else drawMainFace(c, W, H);
        } catch (Throwable t) {
            // 表盘绘制绝不能把整个 App 带崩；出错时把异常类型/原因直接画出来，并写入 face_error.txt。
            try {
                StringWriter sw = new StringWriter();
                t.printStackTrace(new PrintWriter(sw));
                drawErr = sw.toString();
                File d = getContext().getExternalFilesDir(null);
                if (d != null) {
                    PrintWriter pw = new PrintWriter(new FileOutputStream(new File(d, "face_error.txt"), false));
                    pw.println(drawErr);
                    pw.close();
                }
            } catch (Throwable ignored) {}
            try {
                c.drawColor(Color.parseColor("#081426"));
                tp.setTextSize(getWidth() * 0.055f);
                tp.setColor(Color.WHITE);
                tp.setTextAlign(Paint.Align.LEFT);
                c.drawText("表盘绘制异常", getWidth() * 0.06f, getHeight() * 0.30f, tp);
                tp.setTextSize(getWidth() * 0.038f);
                String[] lines = (drawErr == null ? "" : drawErr).split("\n");
                float yy = getHeight() * 0.38f;
                for (int i = 0; i < lines.length && i < 10; i++) {
                    c.drawText(lines[i], getWidth() * 0.06f, yy, tp);
                    yy += getWidth() * 0.048f;
                }
            } catch (Throwable ignored) {}
        }
    }

    private void drawMainFace(Canvas c, float W, float H) {
        float pad = W * 0.018f, gap = H * 0.012f;
        float x0 = pad, x1 = W - pad, y1 = H - pad;
        float topH = H * 0.205f;
        float y = pad;
        drawBar(c, x0, y, x1, y + topH, String.format(Locale.US, "%.5f", voltage), "VBUS", "V", Color.parseColor("#35CC2D"));
        y += topH + gap;
        drawBar(c, x0, y, x1, y + topH, String.format(Locale.US, "%.5f", current), direction == 1 ? "←" : "→", "A", Color.parseColor("#E75A78"));
        y += topH + gap;
        drawBar(c, x0, y, x1, y + topH, String.format(Locale.US, "%.5f", power), "PWR", "W", Color.parseColor("#1FA6E0"));
        y += topH + gap;

        float bottomH = y1 - y;
        float leftW = (x1 - x0) * 0.52f;
        float lx0 = x0, lx1 = x0 + leftW;
        float rx0 = lx1 + gap, rx1 = x1;

        // 左下：Protocols
        float hdrH = bottomH * 0.24f;
        r.set(lx0, y, lx1, y + hdrH);
        p.setColor(Color.parseColor("#49D22E"));
        c.drawRoundRect(r, 4, 4, p);
        txt(c, "Protocols", lx0 + 4, y + hdrH * 0.78f, hdrH * 0.78f, Color.WHITE, Paint.Align.LEFT, true, lx1 - lx0 - 8);

        float py = y + hdrH + (bottomH - hdrH) * 0.30f;
        String[] lines = splitProto(protocol, 2);
        float lineSize = Math.min(bottomH * 0.19f, W * 0.058f);
        txt(c, lines[0], lx0 + 3, py, lineSize, Color.parseColor("#DDEBFA"), Paint.Align.LEFT, true, lx1 - lx0 - 6);
        if (lines[1] != null) txt(c, lines[1], lx0 + 3, py + lineSize * 1.25f, lineSize, Color.parseColor("#DDEBFA"), Paint.Align.LEFT, true, lx1 - lx0 - 6);

        // 温度
        String ts = temp > 0.1f ? String.format(Locale.US, "%.0f°C", temp) : "--°C";
        float ty = y + bottomH - 6;
        txt(c, ts, lx0 + 3, ty, bottomH * 0.16f, Color.parseColor("#E6EDF7"), Paint.Align.LEFT, true, lx1 - lx0 - 6);

        // 右下：D+/D-/CC1/CC2
        String[] names = {"D+", "D-", "CC1", "CC2"};
        float[] vals = {dplus, dminus, cc1, cc2};
        int[] cols = {Color.parseColor("#2C6FA8"), Color.parseColor("#8D61B5"), Color.parseColor("#C25D92"), Color.parseColor("#2E8BBE")};
        float rowH = (bottomH - gap * 3) / 4f;
        for (int i = 0; i < 4; i++) {
            float ry0 = y + i * (rowH + gap);
            r.set(rx0, ry0, rx1, ry0 + rowH);
            p.setColor(cols[i]);
            c.drawRoundRect(r, 4, 4, p);
            txt(c, names[i], rx0 + 3, ry0 + rowH * 0.70f, rowH * 0.52f, Color.WHITE, Paint.Align.LEFT, true, (rx1 - rx0) * 0.36f);
            txt(c, String.format(Locale.US, "%.3f", vals[i]), rx1 - 3, ry0 + rowH * 0.72f, rowH * 0.62f, Color.WHITE, Paint.Align.RIGHT, true, (rx1 - rx0) * 0.62f);
        }
    }

    private void drawBar(Canvas c, float x0, float y0, float x1, float y1, String value, String topUnit, String bigUnit, int bg) {
        r.set(x0, y0, x1, y1);
        p.setColor(bg);
        c.drawRoundRect(r, 5, 5, p);
        float h = y1 - y0, w = x1 - x0;
        float unitW = w * 0.14f;
        float valMaxW = w - unitW - w * 0.04f;
        String first = value.length() > 2 ? value.substring(0, value.length() - 2) : value;
        String tail = value.length() > 2 ? value.substring(value.length() - 2) : "";
        float big = Math.min(h * 0.78f, w * 0.20f);
        float baseY = y0 + h * 0.82f;
        // fit first part
        tp.setTextSize(big);
        float wFirst = tp.measureText(first), wTail = tail.isEmpty() ? 0 : tp.measureText(tail) * 0.58f;
        if (wFirst + wTail > valMaxW) {
            float k = valMaxW / (wFirst + wTail);
            big *= k; tp.setTextSize(big);
            wFirst = tp.measureText(first); wTail = tail.isEmpty() ? 0 : tp.measureText(tail) * 0.58f;
        }
        txt(c, first, x0 + w * 0.025f, baseY, big, Color.WHITE, Paint.Align.LEFT, true, valMaxW);
        if (!tail.isEmpty()) {
            txt(c, tail, x0 + w * 0.025f + wFirst + 1, baseY - big * 0.36f, big * 0.58f, Color.WHITE, Paint.Align.LEFT, true, w * 0.2f);
        }
        txt(c, topUnit, x1 - w * 0.025f, y0 + h * 0.27f, h * 0.20f, Color.WHITE, Paint.Align.RIGHT, true, unitW);
        txt(c, bigUnit, x1 - w * 0.025f, baseY, h * 0.50f, Color.WHITE, Paint.Align.RIGHT, true, unitW);
    }

    private void drawProtocolFace(Canvas c, float W, float H) {
        float pad = W * 0.018f, gap = H * 0.007f;
        float x0 = pad, x1 = W - pad;
        float topH = H * 0.155f;
        float rows = 7;
        float rowH = (H - pad * 2 - topH - gap * rows) / rows;
        float y = pad;

        // 顶部协议大块：MIPD / Lenovo 私有协议优先于公版 PD，检测到私有协议时直接显示私有名称，不显示 PD3.0。
        String priv = privateVariant();
        boolean pdOn = priv != null || detected.contains("pd") || "pd".equals(liveKey);
        float badgeW = W * 0.135f;
        r.set(x0, y, x1 - badgeW - gap, y + topH);
        p.setColor(pdOn ? Color.parseColor("#2FD52D") : dim(Color.parseColor("#2FD52D")));
        c.drawRoundRect(r, 4, 4, p);
        String pd;
        if (priv != null) {
            pd = privateDetailFor(priv);
        } else if ("pd".equals(liveKey) && protocol != null && !protocol.isEmpty()) {
            pd = protocol;
        } else if (!pdDetail.isEmpty()) {
            pd = pdDetail;
        } else {
            pd = "PD3.0";
        }
        String upper = pd.toUpperCase(Locale.US);
        if (priv == null && !upper.contains("PD")) upper = "PD3.0  " + pd;
        txt(c, upper, x0 + 4, y + topH * 0.74f, topH * 0.60f, pdOn ? Color.WHITE : Color.parseColor("#6C7E96"), Paint.Align.LEFT, true, (x1 - x0 - badgeW - gap) - 8);

        r.set(x1 - badgeW, y, x1, y + topH);
        p.setColor(Color.parseColor("#1A0E14"));
        c.drawRoundRect(r, 4, 4, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setColor(pdOn ? Color.parseColor("#E5684F") : Color.parseColor("#5A3C38"));
        c.drawRoundRect(r, 4, 4, p);
        p.setStyle(Paint.Style.FILL);
        txt(c, "2.5", (x1 - badgeW + x1) / 2f, y + topH * 0.70f, topH * 0.55f, pdOn ? Color.parseColor("#E5684F") : Color.parseColor("#6C7E96"), Paint.Align.CENTER, true, badgeW - 8);
        y += topH + gap;

        drawRow(c, x0, x1, y, rowH, new String[]{"QC2.0", "QC3.0"}, new String[]{"qc2", "qc3"}, new int[]{Color.parseColor("#B45C79"), Color.parseColor("#D18A3C")});
        y += rowH + gap;
        drawRow(c, x0, x1, y, rowH, new String[]{"QC4", "QC5", "APPLE"}, new String[]{"qc4", "qc5", "apple"}, new int[]{Color.parseColor("#389FBD"), Color.parseColor("#4A6FC9"), Color.parseColor("#44B66B")});
        y += rowH + gap;
        drawRow(c, x0, x1, y, rowH, new String[]{"BC1.2", "PE1.0", "PE2.0"}, new String[]{"bc12", "pe1", "pe2"}, new int[]{Color.parseColor("#2C9B8E"), Color.parseColor("#2D75C4"), Color.parseColor("#7B5BC4")});
        y += rowH + gap;
        drawRow(c, x0, x1, y, rowH, new String[]{"FCP", "VFCP"}, new String[]{"fcp", "vfcp"}, new int[]{Color.parseColor("#7DC242"), Color.parseColor("#B8AD3C")});
        y += rowH + gap;
        drawRow(c, x0, x1, y, rowH, new String[]{"SCP", "AFC"}, new String[]{"scp", "afc"}, new int[]{Color.parseColor("#C76A62"), Color.parseColor("#3A98D4")});
        y += rowH + gap;
        drawRow(c, x0, x1, y, rowH, new String[]{"VOOC", "SVOOC"}, new String[]{"vooc", "svooc"}, new int[]{Color.parseColor("#2B96C1"), Color.parseColor("#C25466")});
        y += rowH + gap;
        drawRow(c, x0, x1, y, rowH, new String[]{"UFCS"}, new String[]{"ufcs"}, new int[]{Color.parseColor("#3D62D2")});
    }

    private void drawRow(Canvas c, float x0, float x1, float y0, float h, String[] labels, String[] keys, int[] cols) {
        float gap = h * 0.08f;
        int n = labels.length;
        float tw = (x1 - x0 - gap * (n - 1)) / n;
        for (int i = 0; i < n; i++) {
            float lx0 = x0 + i * (tw + gap);
            boolean lit = on(keys[i]);
            r.set(lx0, y0, lx0 + tw, y0 + h);
            p.setColor(lit ? cols[i] : dim(cols[i]));
            c.drawRoundRect(r, 4, 4, p);
            txt(c, labels[i], lx0 + tw * 0.5f, y0 + h * 0.68f, h * 0.52f, lit ? Color.WHITE : Color.parseColor("#6C7E96"), Paint.Align.CENTER, true, tw - 8);
        }
    }

    private String[] splitProto(String s, int maxLines) {
        String[] out = new String[maxLines];
        if (s == null || s.trim().isEmpty()) s = "---NA---";
        s = s.trim();
        if (s.length() <= 15) { out[0] = s; return out; }
        int mid = s.lastIndexOf(' ', 15);
        if (mid < 6) mid = 15;
        out[0] = s.substring(0, mid).trim();
        out[1] = s.substring(mid).trim();
        return out;
    }

    private void txt(Canvas c, String s, float x, float y, float size, int color, Paint.Align align, boolean bold, float maxW) {
        if (s == null) s = "";
        tp.setTextSize(size);
        tp.setColor(color);
        tp.setTextAlign(align);
        tp.setTypeface(Typeface.create(Typeface.MONOSPACE, bold ? Typeface.BOLD : Typeface.NORMAL));
        float w = tp.measureText(s);
        if (maxW > 0 && w > maxW && w > 0.01f) {
            tp.setTextSize(size * maxW / w);
        }
        c.drawText(s, x, y, tp);
    }
}
