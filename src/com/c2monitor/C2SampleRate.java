package com.c2monitor;

/**
 * C2 表端采样率（USB 0x03 / 0x0B）。
 *
 * 0x03 请求：EE 03 02 01 <index> <checksum> FF
 *   data[0] = 1 表示更新档位，data[1] = 档位 0..6；
 *   表端执行 0x54BD6 应用采样率并保存配置，同时通过 0x52748 主动回一帧：
 *   EE 03 04 <flag> <index> <sps_lo> <sps_hi> <checksum> FF
 *   因此 App 可以直接用这帧回报确认实际生效档位。
 * 0x0B 请求：EE 0B 00 07 FF
 *   让表端按当前档位重新应用采样状态，也会再次触发上面的 0x03 回报帧。
 */
final class C2SampleRate {
    static final int MIN_INDEX = 0;
    static final int MAX_INDEX = 6;

    static final int[] SPS = {2, 4, 20, 50, 200, 500, 1000};
    static final int[] PERIOD_MS = {500, 250, 50, 20, 5, 2, 1};
    private static final String[] NAMES = {"2 SPS", "4 SPS", "20 SPS", "50 SPS",
            "200 SPS", "500 SPS", "1 KSPS"};

    private C2SampleRate() {}

    static boolean isValid(int index) {
        return index >= MIN_INDEX && index <= MAX_INDEX;
    }

    /** 返回 0x03 设置采样率命令；index 超出 0..6 时返回 null。 */
    static byte[] setCommand(int index) {
        if (!isValid(index)) return null;
        return C2Pd.frame(0x03, 1, index);
    }

    /** 返回 0x0B 重新应用当前采样率的命令。 */
    static byte[] reloadCommand() {
        return C2Pd.frame(0x0B);
    }

    static String name(int index) {
        return isValid(index) ? NAMES[index] : "未知档位";
    }

    static String detail(int index) {
        if (!isValid(index)) return "未知档位";
        return NAMES[index] + "（周期 " + PERIOD_MS[index] + " ms）";
    }
}