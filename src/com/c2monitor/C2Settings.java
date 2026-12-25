package com.c2monitor;

import android.content.Context;
import android.content.SharedPreferences;

/** Persistent recording/export settings. */
public final class C2Settings {
    public static final String FORMAT_C2LOG = "c2log";
    public static final String FORMAT_CSV = "csv";
    public static final String COMP_NONE = "none";
    public static final String COMP_ZIP = "zip";
    public static final String COMP_TARGZ = "tar.gz";

    public static final String[] FORMAT_KEYS = {FORMAT_C2LOG, FORMAT_CSV};
    public static final String[] FORMAT_LABELS = {"二进制 C2LOG（紧凑，推荐）", "CSV 文本（可用 Excel 打开）"};
    public static final String[] COMP_KEYS = {COMP_NONE, COMP_ZIP, COMP_TARGZ};
    public static final String[] COMP_LABELS = {"不压缩", "ZIP", "TAR.GZ"};

    private final SharedPreferences sp;

    public C2Settings(Context context) {
        sp = context.getApplicationContext().getSharedPreferences("c2_settings", Context.MODE_PRIVATE);
    }

    public String getFormat() { return sp.getString("format", FORMAT_C2LOG); }
    public String getCompression() {
        String c = sp.getString("compression", COMP_NONE);
        for (String k : COMP_KEYS) if (k.equals(c)) return c;
        // 旧版本存过已移除的 zstd 选项时自动回退为不压缩
        return COMP_NONE;
    }
    public boolean isAutoSave() { return sp.getBoolean("auto_save", true); }
    /** 防抖平均：每 10 个样本算一次平均，能量/容量用帧平均值积分。 */
    public boolean isDebounce() { return sp.getBoolean("debounce_avg", true); }

    // 阈值告警（0 表示不启用该项）
    public float getOverVoltage() { return sp.getFloat("alarm_over_v", 0f); }
    public float getUnderVoltage() { return sp.getFloat("alarm_under_v", 0f); }
    public float getOverCurrent() { return sp.getFloat("alarm_over_i", 0f); }
    public float getOverPower() { return sp.getFloat("alarm_over_p", 0f); }
    public float getOverTemp() { return sp.getFloat("alarm_over_t", 0f); }
    public boolean isAlarmAutoStop() { return sp.getBoolean("alarm_auto_stop", true); }
    public boolean isAlarmEnabled() {
        return getOverVoltage() > 0 || getUnderVoltage() > 0 || getOverCurrent() > 0
                || getOverPower() > 0 || getOverTemp() > 0;
    }
    public void setAlarms(float overV, float underV, float overI, float overP, float overT, boolean autoStop) {
        sp.edit().putFloat("alarm_over_v", overV).putFloat("alarm_under_v", underV)
                .putFloat("alarm_over_i", overI).putFloat("alarm_over_p", overP)
                .putFloat("alarm_over_t", overT).putBoolean("alarm_auto_stop", autoStop).apply();
    }

    public void setFormat(String v) { sp.edit().putString("format", v).apply(); }
    public void setCompression(String v) { sp.edit().putString("compression", v).apply(); }
    public void setAutoSave(boolean v) { sp.edit().putBoolean("auto_save", v).apply(); }
    public void setDebounce(boolean v) { sp.edit().putBoolean("debounce_avg", v).apply(); }

    public static String formatShort(String format) {
        return FORMAT_CSV.equals(format) ? "CSV" : "C2LOG";
    }

    public static String compressionShort(String comp) {
        if (COMP_ZIP.equals(comp)) return "ZIP";
        if (COMP_TARGZ.equals(comp)) return "TAR.GZ";
        return "不压缩";
    }

    public String describe() {
        return formatShort(getFormat()) + " + " + compressionShort(getCompression()) + (isAutoSave() ? " · 自动保存开" : " · 自动保存关");
    }
}