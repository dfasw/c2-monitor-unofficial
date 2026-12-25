package com.c2monitor;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.HashMap;
import java.util.Locale;

/**
 * USB host mode for C2's "PC-USB In" port (VID 0x2E88, PID 0xC2C2, vendor class,
 * bulk OUT 0x01 / IN 0x82, 64-byte packets).
 *
 * Frame: EE <cmd> <len> <data...> <checksum> FF, padded with zeros to 64 bytes.
 * checksum = (0x100 - sum(EE..data)) & 0xFF.
 * Start measurement: EE 04 02 01 00 0B FF -> 50 packets/s, each with 1 sample:
 *   data[0..2]   VBUS uint24 LE / 100000 V
 *   data[12..14] current int24 LE / 100000 A
 *   data[24..25] D+ uint16 LE mV
 *   data[32..33] D- uint16 LE mV
 *   data[40..41] CC1 uint16 LE mV (assignment per published capture)
 *   data[48..49] CC2 uint16 LE mV
 * Listener receives every packet immediately via onSample (for 50 Hz UI updates); every 10
 * packets are grouped into one 10-sample C2Frame for the recorder.
 */
public final class C2UsbClient {
    public interface Listener {
        void onStatus(String text, boolean connected);
        /** Called for every valid measurement packet (50 packets/s) so the UI can update live. */
        void onSample(float voltage, float current, float dPlus, float dMinus, float cc1, float cc2);
        /** Called every 10 packets with a 10-sample frame; used for recording. */
        void onFrame(C2Frame f);
        /** One protocol-detection result (cmd 0x06), e.g. "SCP: ..." or "SCP: not exist!". */
        void onProtocolResult(int index, boolean present, String text);
        /** Debug: a non-measurement packet seen during detection that could not be parsed. */
        void onProtocolRaw(String hex);
        /** 其它非测量包（如 EE 05 16 档位回复、EE 0D 3B CC 采样），用于 PD 触发。 */
        void onAuxPacket(byte[] packet, int length);
        void onDisconnected();
    }

    public static final int VID = 0x2E88;
    public static final int PID = 0xC2C2;
    private static final String ACTION_PERM = "com.c2monitor.USB_PERMISSION";
    private static final byte[] CMD_INFO = C2UsbProtocol.infoCommand();
    private static final byte[] CMD_START = {(byte) 0xEE, 0x04, 0x02, 0x01, 0x00, 0x0B, (byte) 0xFF};
    private static final byte[] CMD_DETECT = C2UsbProtocol.detectCommand();
    private static final long DETECT_WINDOW_MS = 90000;

    private final Context ctx;
    private final UsbManager usbManager;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private UsbDevice currentDevice;
    private UsbDeviceConnection connection;
    private UsbInterface usbInterface;
    private UsbEndpoint epIn, epOut;
    private volatile boolean running = false;
    private volatile boolean detecting = false;
    private volatile long detectStartedAt = 0;
    private volatile long auxBusyUntil = 0;
    private Thread worker;

    // USB 原始抓包（用于 E-Marker / 未知命令排查）
    private volatile boolean captureOn = false;
    private final Object capLock = new Object();
    private final StringBuilder capBuf = new StringBuilder();
    private volatile long capStartMs = 0;
    private volatile long capSkipped = 0;
    private volatile long capFrames = 0;

    private final float[] vBuf = new float[10];
    private final float[] cBuf = new float[10];
    private final float[] dpBuf = new float[10];
    private final float[] dmBuf = new float[10];
    private final float[] c1Buf = new float[10];
    private final float[] c2Buf = new float[10];
    private int sampleCount = 0;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_PERM.equals(action)) {
                UsbDevice d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                boolean ok = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                if (ok && d != null) {
                    openDevice(d);
                } else {
                    postStatus("USB 权限被拒绝（系统弹窗里请点“确定”）", false);
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (d != null && currentDevice != null && d.getDeviceId() == currentDevice.getDeviceId()) {
                    currentDevice = null;
                    if (running) disconnectInternal("USB 设备已拔出", true);
                    else postStatus("USB 设备已拔出", false);
                }
            }
        }
    };

    public C2UsbClient(Context context, Listener listener) {
        this.ctx = context.getApplicationContext();
        this.listener = listener;
        this.usbManager = (UsbManager) this.ctx.getSystemService(Context.USB_SERVICE);
        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_PERM);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            this.ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            this.ctx.registerReceiver(receiver, f);
        }
    }

    private void postStatus(String text, boolean connected) {
        main.post(() -> { if (listener != null) listener.onStatus(text, connected); });
    }

    public boolean hasDevice() {
        return findDevice() != null;
    }

    private UsbDevice findDevice() {
        if (usbManager == null) return null;
        HashMap<String, UsbDevice> list = usbManager.getDeviceList();
        if (list == null) return null;
        for (UsbDevice d : list.values()) {
            if (d.getVendorId() == VID && d.getProductId() == PID) return d;
        }
        return null;
    }

    public void connect() {
        if (usbManager == null) {
            postStatus("此手机没有 USB Host 支持", false);
            return;
        }
        UsbDevice d = findDevice();
        if (d == null) {
            postStatus("未发现 C2 USB 设备：请用数据线接 C2 的 PC-USB IN 口（手机需支持 OTG，线要能传数据）", false);
            return;
        }
        currentDevice = d;
        if (!usbManager.hasPermission(d)) {
            postStatus("等待授权访问 C2 USB 设备…", false);
            Intent perm = new Intent(ACTION_PERM).setPackage(ctx.getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, perm,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            usbManager.requestPermission(d, pi);
        } else {
            openDevice(d);
        }
    }

    private UsbEndpoint findEndpoint(UsbInterface it, int direction) {
        for (int i = 0; i < it.getEndpointCount(); i++) {
            UsbEndpoint e = it.getEndpoint(i);
            if (e.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK && e.getDirection() == direction) return e;
        }
        return null;
    }

    private void openDevice(UsbDevice dev) {
        stopWorkerQuietly();
        currentDevice = dev;
        UsbInterface target = null;
        UsbEndpoint in = null, out = null;
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface it = dev.getInterface(i);
            UsbEndpoint ei = findEndpoint(it, UsbConstants.USB_DIR_IN);
            UsbEndpoint eo = findEndpoint(it, UsbConstants.USB_DIR_OUT);
            if (ei != null && eo != null) {
                target = it; in = ei; out = eo;
                break;
            }
        }
        if (target == null) {
            postStatus("C2 USB 设备没有可用的批量收发端点", false);
            return;
        }
        UsbDeviceConnection c = usbManager.openDevice(dev);
        if (c == null) {
            postStatus("无法打开 USB 设备：可能被官方上位机/其他 App 占用", false);
            return;
        }
        if (!c.claimInterface(target, true)) {
            try { c.close(); } catch (Exception ignored) {}
            postStatus("无法占用 C2 USB 接口", false);
            return;
        }
        connection = c;
        usbInterface = target;
        epIn = in;
        epOut = out;
        sampleCount = 0;
        detecting = false;
        detectStartedAt = 0;
        running = true;
        final UsbDeviceConnection fc = c;
        final UsbEndpoint fout = out, fin = in;
        worker = new Thread(() -> readLoop(fc, fout, fin), "c2-usb");
        worker.start();
    }

    private boolean send(UsbDeviceConnection c, UsbEndpoint out, byte[] frame) {
        try {
            captureFrame("TX", frame, frame.length);
            int r = c.bulkTransfer(out, C2UsbProtocol.padCommand(frame), 64, 500);
            return r >= 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** 开始记录 USB 原始帧；0x04 实时测量流会被计数但不写入，避免文件过大。 */
    public boolean startRawCapture() {
        if (!isConnected()) return false;
        synchronized (capLock) {
            capBuf.setLength(0);
            capBuf.append("# C2 USB raw capture\n");
            capBuf.append("# relative_ms direction hex_bytes\n");
        }
        capSkipped = 0;
        capFrames = 0;
        capStartMs = SystemClock.elapsedRealtime();
        captureOn = true;
        return true;
    }

    public boolean isRawCapturing() { return captureOn; }

    public String stopRawCapture() {
        captureOn = false;
        synchronized (capLock) {
            if (capBuf.length() == 0) capBuf.append("# C2 USB raw capture\n");
            capBuf.append("# captured_frames=").append(capFrames)
                    .append(" skipped_0x04=").append(capSkipped).append("\n");
            return capBuf.toString();
        }
    }

    private static String capHex(byte[] d, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n && i < 64; i++) sb.append(String.format(Locale.US, "%02X ", d[i] & 0xFF));
        return sb.toString().trim();
    }

    private void captureFrame(String dir, byte[] d, int n) {
        if (!captureOn || d == null || n < 2) return;
        int cmd = d[1] & 0xFF;
        int len = n > 2 ? (d[2] & 0xFF) : -1;
        if (cmd == 0x04 && len == 0x39) {
            capSkipped++;
            return;
        }
        synchronized (capLock) {
            if (capBuf.length() > 2_500_000) return;
            capBuf.append(String.format(Locale.US, "%6d %s %s\n",
                    SystemClock.elapsedRealtime() - capStartMs, dir, capHex(d, n)));
            capFrames++;
        }
    }

    private void readLoop(UsbDeviceConnection c, UsbEndpoint out, UsbEndpoint in) {
        try {
            send(c, out, CMD_INFO);
            Thread.sleep(80);
            if (!running) return;
            if (!send(c, out, CMD_START)) {
                finishWithError("USB 启动采集命令发送失败（请检查数据线/接口）");
                return;
            }
            main.post(() -> {
                if (running && listener != null) listener.onStatus("USB 已连接，开始接收实时数据（50 包/秒）", true);
            });
            byte[] buf = new byte[64];
            int bad = 0;
            boolean gotData = false;
            while (running) {
                int n;
                try {
                    n = c.bulkTransfer(in, buf, buf.length, 500);
                } catch (Exception e) {
                    n = -1;
                }
                if (n > 0) {
                    bad = 0;
                    gotData = true;
                    captureFrame("RX", buf, n);
                    handlePacket(buf, n);
                } else if (!running) {
                    break;
                } else if ((detecting && System.currentTimeMillis() - detectStartedAt < DETECT_WINDOW_MS)
                        || System.currentTimeMillis() < auxBusyUntil) {
                    // Protocol detection / PD 读档 / 触发会短暂暂停测量流。
                } else {
                    bad++;
                    if (bad >= 12) {
                        finishWithError(gotData ? "USB 数据接收超时，连接已停止"
                                : "USB 已打开但没收到测量数据（请确认接的是 PC-USB IN 口且固件支持）");
                        return;
                    }
                }
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            if (running) finishWithError("USB 通信异常：" + e.getClass().getSimpleName());
        }
    }

    private static boolean strictOk(byte[] buf, int n, int idx, boolean present, String text) {
        C2UsbProtocol.ProtocolResult strict = C2UsbProtocol.parseProtocolResult(buf, n);
        return strict != null && strict.text.equals(text);
    }

    private static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, 64); i++) sb.append(String.format("%02X ", b[i] & 0xFF));
        return sb.toString().trim();
    }

    private void handlePacket(byte[] buf, int n) {
        C2UsbProtocol.Sample s = C2UsbProtocol.parseMeasurement(buf, n);
        if (s == null) {
            C2UsbProtocol.ProtocolResult pr = C2UsbProtocol.parseProtocolResult(buf, n);
            if (pr == null && detecting) pr = C2UsbProtocol.parseProtocolResultLenient(buf, n);
            if (pr != null) {
                final int idx = pr.index;
                final boolean present = pr.present;
                final String text = pr.text;
                final boolean lenient = !strictOk(buf, n, idx, present, text);
                final String raw = ((buf[0] & 0xFF) == 0xEE && (buf[1] & 0xFF) == 0x06 && lenient) ? hex(buf, n) : null;
                main.post(() -> {
                    if (running && listener != null) {
                        if (raw != null) listener.onProtocolRaw(raw);
                        listener.onProtocolResult(idx, present, text);
                    }
                });
            } else if ((buf[0] & 0xFF) == 0xEE) {
                if (detecting && (buf[1] & 0xFF) != 0x04) {
                    final String raw = hex(buf, n);
                    main.post(() -> {
                        if (running && listener != null) listener.onProtocolRaw(raw);
                    });
                }
                final byte[] copy = java.util.Arrays.copyOf(buf, 64);
                final int flen = n;
                main.post(() -> {
                    if (running && listener != null) listener.onAuxPacket(copy, flen);
                });
            }
            return;
        }
        final float sv = s.voltage, si = s.current, sdp = s.dPlus, sdm = s.dMinus, sc1 = s.cc1, sc2 = s.cc2;
        main.post(() -> {
            if (running && listener != null) listener.onSample(sv, si, sdp, sdm, sc1, sc2);
        });
        vBuf[sampleCount] = sv;
        cBuf[sampleCount] = si;
        dpBuf[sampleCount] = sdp;
        dmBuf[sampleCount] = sdm;
        c1Buf[sampleCount] = sc1;
        c2Buf[sampleCount] = sc2;
        sampleCount++;
        if (sampleCount == 10) {
            sampleCount = 0;
            final C2Frame f = C2Frame.fromUsbSamples(vBuf.clone(), cBuf.clone(), dpBuf.clone(),
                    dmBuf.clone(), c1Buf.clone(), c2Buf.clone());
            main.post(() -> { if (running && listener != null) listener.onFrame(f); });
        }
    }

    public boolean isConnected() {
        return running && connection != null && epOut != null;
    }

    /** Send the official USB protocol-detection command; results arrive via onProtocolResult. */
    public boolean startProtocolDetect() {
        UsbDeviceConnection c = connection;
        UsbEndpoint out = epOut;
        if (!running || c == null || out == null) return false;
        boolean ok = send(c, out, CMD_DETECT);
        if (ok) {
            detecting = true;
            detectStartedAt = System.currentTimeMillis();
        }
        return ok;
    }

    /** 发送任意合法命令帧（64 字节自动补齐）；用于 PD 读档、触发、恢复 5V。 */
    public boolean sendCommand(byte[] frame) {
        UsbDeviceConnection c = connection;
        UsbEndpoint out = epOut;
        if (!running || c == null || out == null || frame == null) return false;
        return send(c, out, frame);
    }

    /** 告诉读线程：接下来 ms 毫秒内设备可能不推测量流，不要判超时。 */
    public void setAuxBusy(long ms) {
        long until = System.currentTimeMillis() + ms;
        if (until > auxBusyUntil) auxBusyUntil = until;
    }

    /** After protocol detection, ask C2 to restart the measurement stream and resume normal timeout handling. */
    public boolean restartMeasurement() {
        detecting = false;
        detectStartedAt = 0;
        auxBusyUntil = 0;
        UsbDeviceConnection c = connection;
        UsbEndpoint out = epOut;
        if (!running || c == null || out == null) return false;
        return send(c, out, CMD_START);
    }

    private void closeQuietly() {
        UsbDeviceConnection c = connection;
        UsbInterface it = usbInterface;
        connection = null;
        usbInterface = null;
        epIn = null;
        epOut = null;
        if (c != null) {
            try { if (it != null) c.releaseInterface(it); } catch (Exception ignored) {}
            try { c.close(); } catch (Exception ignored) {}
        }
    }

    private void stopWorkerQuietly() {
        running = false;
        detecting = false;
        auxBusyUntil = 0;
        captureOn = false;
        closeQuietly();
        Thread t = worker;
        worker = null;
        if (t != null && t != Thread.currentThread()) {
            try { t.join(600); } catch (InterruptedException ignored) {}
        }
    }

    public void disconnect() {
        disconnectInternal("USB 已断开", true);
    }

    private void disconnectInternal(String msg, boolean notify) {
        boolean was = running;
        stopWorkerQuietly();
        if (was && notify) {
            main.post(() -> {
                if (listener != null) {
                    listener.onStatus(msg, false);
                    listener.onDisconnected();
                }
            });
        }
    }

    private void finishWithError(String msg) {
        boolean was = running;
        running = false;
        detecting = false;
        auxBusyUntil = 0;
        closeQuietly();
        if (was) {
            main.post(() -> {
                if (listener != null) {
                    listener.onStatus(msg, false);
                    listener.onDisconnected();
                }
            });
        }
    }

    /** Call from Activity.onDestroy. */
    public void release() {
        stopWorkerQuietly();
        try { ctx.unregisterReceiver(receiver); } catch (Exception ignored) {}
    }
}