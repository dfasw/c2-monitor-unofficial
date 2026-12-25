package com.c2monitor;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.UUID;

/** Minimal BLE client for ATK C2 Std: handshake AF FF FF 00 00 53, then 200ms cmd=4 polling. */
public final class C2BleClient {
    public interface Listener {
        void onStatus(String text, boolean connected);
        void onDeviceFound(BluetoothDevice device, String name, int rssi);
        void onFrame(C2Frame frame);
        void onProtocolNote(String note);
        /** BLE 注册应答中的型号码：0x41=Pro、0x42=Std、0x43=Lite。 */
        void onBleModel(int modelCode);
        void onDisconnected();
    }

    private static final UUID UUID_SERVICE = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_FFF1 = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final byte[] CMD_REGISTER = new byte[]{(byte) 0xAF, (byte) 0xFF, (byte) 0xFF, 0x00, 0x00, 0x53};
    private static final byte[] CMD_REALTIME = new byte[]{(byte) 0xAF, 0x0A, 0x03, 0x04, 0x00, 0x40};

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;

    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic fff1;

    private final ByteArrayOutputStream rx = new ByteArrayOutputStream();
    private volatile boolean scanning = false;
    private volatile boolean connected = false;
    private volatile boolean writeBusy = false;
    private volatile long lastWriteAt = 0;
    private volatile boolean polling = false;
    private volatile boolean awaitingRegister = false;
    private volatile int pollIntervalMs = 200;
    private volatile boolean servicesRequested = false;
    private volatile int connectSeq = 0;
    private static final int MAX_RECONNECT = 20;
    private BluetoothDevice lastDevice;
    private volatile boolean wantConnected = false;
    private volatile int reconnectAttempts = 0;
    private volatile boolean reconnectPending = false;
    private final Runnable reconnectRunnable = new Runnable() {
        @Override public void run() {
            reconnectPending = false;
            if (!wantConnected || connected || lastDevice == null) return;
            startConnect(lastDevice, true);
        }
    };
    private volatile int lastRssi = 0;
    private volatile float latencyMs = 0f;
    private volatile boolean awaitingPollReply = false;
    private volatile long lastPollSentAt = 0;
    private volatile long pollStartAt = 0;
    private final ArrayDeque<Boolean> lossWindow = new ArrayDeque<>();
    private final Runnable rssiTick = new Runnable() {
        @Override public void run() {
            if (!connected || gatt == null) return;
            try { gatt.readRemoteRssi(); } catch (Exception ignored) {}
            main.postDelayed(this, 2000);
        }
    };
    private final Runnable connectTimeout = () -> {
        if (!connected && gatt != null) {
            status("连接超时，准备自动重连…", false);
            disconnectInternal(false);
            scheduleReconnect();
        }
    };

    private final Runnable serviceFallback = () -> {
        if (connected && !servicesRequested) requestServices();
    };

    private void requestServices() {
        if (gatt == null || servicesRequested) return;
        servicesRequested = true;
        main.removeCallbacks(serviceFallback);
        try { gatt.discoverServices(); } catch (SecurityException ignored) {}
    }

    private final Runnable registerTimeout = () -> {
        if (awaitingRegister && connected) {
            awaitingRegister = false;
            note("注册探测超时，仍然开始轮询");
            startPolling();
        }
    };

    private final Runnable pollTick = new Runnable() {
        @Override
        public void run() {
            if (!polling || !connected) return;
            if (writeBusy && SystemClock.elapsedRealtime() - lastWriteAt > 400) {
                writeBusy = false;
            }
            if (!writeBusy) {
                markPollSent();
                sendRaw(CMD_REALTIME);
            }
            main.postDelayed(this, pollIntervalMs);
        }
    };

    public C2BleClient(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        BluetoothManager bm = (BluetoothManager) this.context.getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm != null) adapter = bm.getAdapter();
    }

    public BluetoothAdapter getAdapter() { return adapter; }

    private void note(String s) { main.post(() -> listener.onProtocolNote(s)); }
    private void status(String s, boolean conn) { main.post(() -> listener.onStatus(s, conn)); }

    @SuppressLint("MissingPermission")
    public void startScan() {
        if (adapter == null || !adapter.isEnabled()) {
            status("蓝牙未开启", false);
            return;
        }
        if (scanning) return;
        try {
            scanner = adapter.getBluetoothLeScanner();
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            scanner.startScan(null, settings, scanCallback);
            scanning = true;
            status("正在扫描全部 BLE 设备…（不过滤名称）", false);
        } catch (SecurityException e) {
            status("缺少蓝牙扫描权限", false);
        }
    }

    @SuppressLint("MissingPermission")
    public void stopScan() {
        if (!scanning) return;
        try {
            if (scanner != null) scanner.stopScan(scanCallback);
        } catch (Exception ignored) {}
        scanning = false;
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            BluetoothDevice d = result.getDevice();
            String name = null;
            try { name = d.getName(); } catch (SecurityException ignored) {}
            if (name == null && result.getScanRecord() != null) name = result.getScanRecord().getDeviceName();
            int rssi = result.getRssi();
            final String fname = name;
            main.post(() -> listener.onDeviceFound(d, fname, rssi));
        }

        @Override
        public void onScanFailed(int errorCode) {
            scanning = false;
            status("扫描失败: " + errorCode, false);
        }
    };

    @SuppressLint("MissingPermission")
    public void connect(BluetoothDevice device) {
        lastDevice = device;
        wantConnected = true;
        reconnectAttempts = 0;
        reconnectPending = false;
        main.removeCallbacks(reconnectRunnable);
        startConnect(device, false);
    }

    /** 用户断开/退出时调用；自动重连期间不算手动断开。 */
    public boolean willReconnect() {
        return wantConnected && lastDevice != null;
    }

    private void scheduleReconnect() {
        if (!wantConnected || lastDevice == null || connected || reconnectPending) return;
        if (reconnectAttempts >= MAX_RECONNECT) {
            wantConnected = false;
            status("蓝牙自动重连失败，请回设备列表手动重连", false);
            main.post(() -> listener.onDisconnected());
            return;
        }
        reconnectAttempts++;
        int delay = reconnectAttempts == 1 ? 1200 : Math.min(5000, 1200 + (reconnectAttempts - 1) * 400);
        reconnectPending = true;
        status("蓝牙已断开，" + String.format(java.util.Locale.US, "%.1f", delay / 1000.0)
                + " 秒后自动重连（第 " + reconnectAttempts + "/" + MAX_RECONNECT + " 次）…", false);
        main.removeCallbacks(reconnectRunnable);
        main.postDelayed(reconnectRunnable, delay);
    }

    @SuppressLint("MissingPermission")
    private void startConnect(BluetoothDevice device, boolean retry) {
        if (!wantConnected) return;
        stopScan();
        // 彻底清掉上一次连接/轮询/超时任务，避免旧 GATT 的回调把新连接关闭
        connected = false;
        polling = false;
        awaitingRegister = false;
        writeBusy = false;
        main.removeCallbacks(pollTick);
        main.removeCallbacks(registerTimeout);
        main.removeCallbacks(connectTimeout);
        main.removeCallbacks(serviceFallback);
        closeGatt();
        resetRx();
        latencyMs = 0f;
        pollStartAt = 0;
        awaitingPollReply = false;
        lastPollSentAt = 0;
        synchronized (lossWindow) { lossWindow.clear(); }
        pollIntervalMs = 200;
        servicesRequested = false;
        final int seq = ++connectSeq;
        status((retry ? "正在自动重连（第 " + reconnectAttempts + " 次） " : "正在连接 ") + safeName(device) + " …", false);
        if (adapter == null || !adapter.isEnabled()) {
            status("蓝牙未开启", false);
            return;
        }
        // 停止扫描后给蓝牙栈一点时间释放，再发起连接
        main.postDelayed(() -> {
            if (seq != connectSeq || !wantConnected) return;
            try {
                gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
                if (gatt == null) {
                    status("连接失败：手机蓝牙栈返回空 GATT，准备重试…", false);
                    scheduleReconnect();
                    return;
                }
                main.removeCallbacks(connectTimeout);
                main.postDelayed(connectTimeout, 8000);
            } catch (SecurityException e) {
                status("缺少蓝牙连接权限", false);
            } catch (Exception e) {
                status("连接失败：" + e.getClass().getSimpleName() + "，准备重试…", false);
                scheduleReconnect();
            }
        }, retry ? 120 : 180);
    }

    private String safeName(BluetoothDevice d) {
        try { return d.getName() == null ? d.getAddress() : d.getName(); }
        catch (Exception e) { return d.getAddress(); }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (g != gatt) return;
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true;
                reconnectAttempts = 0;
                reconnectPending = false;
                main.removeCallbacks(reconnectRunnable);
                main.removeCallbacks(connectTimeout);
                servicesRequested = false;
                status("已连接，协商 MTU 517 …", true);
                main.post(() -> {
                    try {
                        if (!g.requestMtu(517)) requestServices();
                        main.postDelayed(serviceFallback, 1500);
                    } catch (SecurityException ignored) {
                        requestServices();
                    }
                });
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                boolean wasConnected = connected;
                connected = false;
                stopPolling();
                awaitingRegister = false;
                main.removeCallbacks(registerTimeout);
                main.removeCallbacks(connectTimeout);
                main.removeCallbacks(serviceFallback);
                final String msg = status != BluetoothGatt.GATT_SUCCESS
                        ? ("连接失败/断开 (GATT 状态 " + status + ")，请靠近设备重试")
                        : (wasConnected ? "已断开" : "连接失败：未建立连接");
                closeGatt(g);
                main.post(() -> {
                    listener.onDisconnected();
                    listener.onStatus(msg, false);
                });
                scheduleReconnect();
            } else {
                status("连接状态: " + newState, false);
            }
        }

        @Override
        public void onReadRemoteRssi(BluetoothGatt g, int rssi, int status) {
            if (g == gatt && status == BluetoothGatt.GATT_SUCCESS) setRssi(rssi);
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            if (g != gatt) return;
            status("MTU=" + mtu + "，发现服务 …", true);
            requestServices();
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (g != gatt) return;
            main.removeCallbacks(serviceFallback);
            if (status != BluetoothGatt.GATT_SUCCESS) {
                status("服务发现失败: " + status, true);
                return;
            }
            BluetoothGattService svc = g.getService(UUID_SERVICE);
            if (svc == null) {
                status("未找到 FFF0 服务", true);
                return;
            }
            fff1 = svc.getCharacteristic(UUID_FFF1);
            if (fff1 == null) {
                status("未找到 FFF1 特征", true);
                return;
            }
            try {
                g.setCharacteristicNotification(fff1, true);
                BluetoothGattDescriptor cccd = fff1.getDescriptor(UUID_CCCD);
                if (cccd == null) {
                    status("FFF1 缺少 CCCD", true);
                    return;
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                } else {
                    cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                    g.writeDescriptor(cccd);
                }
                status("已订阅 FFF1，等待通知开启 …", true);
            } catch (SecurityException e) {
                status("订阅通知失败: 权限不足", true);
            }
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
            if (g != gatt) return;
            if (!UUID_CCCD.equals(descriptor.getUuid())) return;
            if (status != BluetoothGatt.GATT_SUCCESS) {
                status("CCCD 写入失败: " + status, true);
                return;
            }
            awaitingRegister = true;
            status("发送注册帧 AF FF FF 00 00 53 …", true);
            sendRaw(CMD_REGISTER);
            main.removeCallbacks(registerTimeout);
            main.postDelayed(registerTimeout, 3000);
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic ch, int status) {
            if (g != gatt) return;
            if (ch != null && UUID_FFF1.equals(ch.getUuid())) {
                writeBusy = false;
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            if (g != gatt) return;
            if (Build.VERSION.SDK_INT < 33) {
                handleIncoming(ch);
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value) {
            if (g != gatt) return;
            if (ch != null && UUID_FFF1.equals(ch.getUuid()) && value != null) {
                feed(value);
            }
        }
    };

    @SuppressWarnings("deprecation")
    private void handleIncoming(BluetoothGattCharacteristic ch) {
        if (ch != null && UUID_FFF1.equals(ch.getUuid()) && ch.getValue() != null) {
            feed(ch.getValue());
        }
    }

    private void resetRx() {
        synchronized (rx) { rx.reset(); }
    }

    private void feed(byte[] value) {
        synchronized (rx) {
            rx.write(value, 0, value.length);
            byte[] all = rx.toByteArray();
            int pos = 0;
            while (pos < all.length) {
                int avail = all.length - pos;
                if ((all[pos] & 0xFF) != 0xDF) { pos++; continue; }
                if (avail < 5) break;
                int b1 = all[pos + 1] & 0xFF;
                int b2 = all[pos + 2] & 0xFF;
                int b3 = all[pos + 3] & 0xFF;
                if (!((b1 == 0x0A && b2 == 0x03) || (b1 == 0xFF && b2 == 0xFF))) { pos++; continue; }
                int len = all[pos + 4] & 0xFF;
                int total = 5 + len + 1;
                if (avail < total) break;
                byte[] frame = new byte[total];
                System.arraycopy(all, pos, frame, 0, total);
                if (!C2Frame.checksumOk(frame, total)) {
                    pos += 1;
                    continue;
                }
                pos += total;
                if (b1 == 0xFF && b2 == 0xFF) {
                    // 实际注册应答：DF FF FF 00 03 0A 03 42 D1
                    // 型号码在 frame[7]；41=Pro、42=Std、43=Lite（固件字符串判断）
                    if (len >= 3 && frame[7] >= 0x41 && frame[7] <= 0x43) {
                        int model = frame[7] & 0xFF;
                        String name = model == 0x41 ? "C2 Pro" : model == 0x42 ? "C2 Std" : "C2 Lite";
                        note("识别到表端型号：" + name + String.format("（0x%02X）", model));
                        main.post(() -> listener.onBleModel(model));
                    }
                    if (awaitingRegister) {
                        awaitingRegister = false;
                        main.removeCallbacks(registerTimeout);
                        note("收到注册应答: " + hex(frame));
                        status("注册成功，开始 200ms 轮询实时数据", true);
                        startPolling();
                    }
                } else if (b3 == 0x04) {
                    markPollReceived();
                    C2Frame f = C2Frame.parse(frame);
                    if (f != null) {
                        pollIntervalMs = f.pollIntervalMs();
                        main.post(() -> listener.onFrame(f));
                    }
                }
            }
            byte[] remain = new byte[all.length - pos];
            System.arraycopy(all, pos, remain, 0, remain.length);
            rx.reset();
            rx.write(remain, 0, remain.length);
        }
    }

    @SuppressLint("MissingPermission")
    private void sendRaw(byte[] data) {
        if (gatt == null || fff1 == null || !connected) return;
        writeBusy = true;
        lastWriteAt = SystemClock.elapsedRealtime();
        try {
            boolean ok;
            if (Build.VERSION.SDK_INT >= 33) {
                ok = gatt.writeCharacteristic(fff1, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                        == BluetoothGatt.GATT_SUCCESS;
            } else {
                fff1.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                fff1.setValue(data);
                ok = gatt.writeCharacteristic(fff1);
            }
            if (!ok) writeBusy = false;
        } catch (SecurityException e) {
            writeBusy = false;
        }
    }

    private void markPollSent() {
        synchronized (lossWindow) {
            if (awaitingPollReply && lastPollSentAt > 0) {
                lossWindow.addLast(false);
                while (lossWindow.size() > 50) lossWindow.removeFirst();
            }
        }
        awaitingPollReply = true;
        lastPollSentAt = SystemClock.elapsedRealtime();
    }

    private void markPollReceived() {
        if (!awaitingPollReply || lastPollSentAt <= 0) return;
        long rtt = SystemClock.elapsedRealtime() - lastPollSentAt;
        if (rtt >= 0 && rtt < 10000) {
            latencyMs = latencyMs <= 0 ? rtt : (latencyMs * 0.7f + rtt * 0.3f);
        }
        awaitingPollReply = false;
        synchronized (lossWindow) {
            lossWindow.addLast(true);
            while (lossWindow.size() > 50) lossWindow.removeFirst();
        }
    }

    public void setRssi(int rssi) { if (rssi < 0 && rssi > -127) lastRssi = rssi; }
    public int getRssi() { return lastRssi; }
    public float getLatencyMs() { return latencyMs; }
    public float getPacketLossPercent() {
        if (pollStartAt <= 0 || SystemClock.elapsedRealtime() - pollStartAt < 2000) return -1f;
        synchronized (lossWindow) {
            if (lossWindow.isEmpty()) return -1f;
            int lost = 0;
            for (Boolean ok : lossWindow) if (!ok) lost++;
            return lost * 100f / lossWindow.size();
        }
    }

    private void startPolling() {
        if (polling) return;
        polling = true;
        pollStartAt = SystemClock.elapsedRealtime();
        main.removeCallbacks(pollTick);
        main.removeCallbacks(rssiTick);
        main.post(pollTick);
        main.postDelayed(rssiTick, 500);
    }

    private void stopPolling() {
        polling = false;
        main.removeCallbacks(pollTick);
        main.removeCallbacks(rssiTick);
    }

    @SuppressLint("MissingPermission")
    public void disconnect() {
        wantConnected = false;
        reconnectPending = false;
        reconnectAttempts = 0;
        main.removeCallbacks(reconnectRunnable);
        disconnectInternal(true);
    }

    private void disconnectInternal(boolean sendDisconnect) {
        connectSeq++;
        connected = false;
        stopPolling();
        awaitingRegister = false;
        writeBusy = false;
        main.removeCallbacks(registerTimeout);
        main.removeCallbacks(connectTimeout);
        main.removeCallbacks(serviceFallback);
        main.removeCallbacks(pollTick);
        main.removeCallbacks(rssiTick);
        BluetoothGatt g = gatt;
        gatt = null;
        fff1 = null;
        if (g != null) {
            if (sendDisconnect) { try { g.disconnect(); } catch (Exception ignored) {} }
            try { g.close(); } catch (Exception ignored) {}
        }
    }

    @SuppressLint("MissingPermission")
    private void closeGatt() {
        BluetoothGatt g = gatt;
        gatt = null;
        fff1 = null;
        writeBusy = false;
        if (g != null) { try { g.close(); } catch (Exception ignored) {} }
    }

    private void closeGatt(BluetoothGatt g) {
        if (g != null) { try { g.close(); } catch (Exception ignored) {} }
        if (gatt == g) { gatt = null; fff1 = null; writeBusy = false; }
    }

    public static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02X ", b & 0xFF));
        return sb.toString().trim();
    }
}