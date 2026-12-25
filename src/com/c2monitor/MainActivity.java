package com.c2monitor;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothDevice;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class MainActivity extends Activity implements C2BleClient.Listener {
    private static final int REQ_PERM = 100;
    private static final int C_BG = Color.parseColor("#0B1220");
    private static final int C_CARD = Color.parseColor("#131C2E");
    private static final int C_CARD2 = Color.parseColor("#0E1626");
    private static final int C_TEXT = Color.parseColor("#E6EDF7");
    private static final int C_MUTED = Color.parseColor("#8FA3BF");
    private static final int C_CYAN = Color.parseColor("#22D3EE");
    private static final int C_BLUE = Color.parseColor("#38BDF8");
    private static final int C_ORANGE = Color.parseColor("#FB923C");
    private static final int C_GREEN = Color.parseColor("#34D399");
    private static final int C_RED = Color.parseColor("#F87171");

    private float d;
    private float uiScale = 1f;
    private static final float REF_WIDTH_DP = 360f;
    private static final float REF_HEIGHT_DP = 640f;
    private static final float MIN_UI_SCALE = 0.78f;
    private static final float MAX_UI_SCALE = 1.08f;
    private C2BleClient ble;
    private C2UsbClient usbClient;
    private String activeSource = "none"; // none / ble / usb / hybrid
    private boolean hybridUsbReady = false;
    private boolean hybridBleConnecting = false;
    private boolean hybridBleReady = false;
    private long hybridBleFrameAt = 0;
    // Latest BLE metadata used for USB frames recorded in hybrid mode (=> C2LOG v2 / CSV protocol + temperature).
    private int hybridTemp = 0;
    private int hybridDirection = 0;
    private String hybridProtocol = "", hybridMaxPower = "", hybridSrc = "", hybridPos = "", hybridPps = "", hybridPpsCurrent = "";
    private AlertDialog detectDialog;
    private TextView detectMsg;
    private final StringBuilder detectLines = new StringBuilder();
    private boolean detectDone = true;
    private int detectRawCount = 0;
    private final java.util.Set<String> detectSeen = new java.util.HashSet<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private FrameLayout root;
    private LinearLayout scanPage;
    private ScrollView monitorPage;
    private TextView scanStatus;
    private TextView monitorStatus;
    private ListView deviceList;
    private final Map<String, DeviceItem> devices = new LinkedHashMap<>();
    private ArrayAdapter<String> deviceAdapter;
    private final List<String> deviceRows = new ArrayList<>();
    private final List<String> deviceAddrs = new ArrayList<>();

    private TextView tvVolt, tvCurr, tvPower, tvAh, tvWh, tvTemp;
    private TextView tvProtocol, tvPorts, tvDirection, tvElapsed, tvLog, tvRecord, tvAlarm;
    private Button alarmBtn, pdTrigBtn, faceMainBtn, faceProtoBtn;
    private C2FaceView faceView;
    private C2OfficialView officialView;
    private C2StatsView statsView;
    private float maxCurrentSeen = 0f, maxPowerSeen = 0f;
    private final Map<String, String> protocolDetailTexts = new LinkedHashMap<>();
    private boolean alarmLatched = false;
    // PD 固定档诱骗（C2 命令 05/0C；参考 Techtest TTS 从官方上位机 USB 抓包整理出的格式）
    private final List<byte[]> pdChunks = new ArrayList<>();
    private C2Pd.Reply pdReply;
    private String pdLast05Hex = "";
    private List<C2Pd.Gear> pdGears;
    private final List<byte[]> pd05Frames = new ArrayList<>();
    private int pdQuerySent = 0;
    private List<C2Pd.Pdo> pdAllPdos;
    private boolean pdShowDetailAfterScan = false;
    private C2Pd.Gear pdActive;
    private boolean pdScanning = false;
    private int pdGen = 0;
    private float lastUsbVolt = 0f;
    private WaveformView waveform;
    private C2Recorder recorder;
    private C2Settings settings;
    private Button refreshBtn, recordBtn, saveBtn, debounceBtn;
    private String lastExportPath = null;
    private long lastExportBytes = 0;
    private static final long[] REFRESH_OPTIONS = {16, 50, 100, 200, 500, 1000, 2000, 5000};
    private long uiIntervalMs = 16;
    private long lastRecordInfoAt = 0;
    private int refreshIndex = 0;
    private long lastUiRefresh = 0;
    private boolean debounceOn = true;
    private long usbBlockStartAt = 0;
    private long lastUsbBlockStartAt = 0;
    private int usbBlockCount = 0;
    private double usbSumV = 0, usbSumI = 0, usbSumP = 0;
    private float usbAvgV = 0, usbAvgI = 0, usbAvgP = 0;
    private long lastUsbSampleAt = 0;
    private long lastWaveRedraw = 0;
    private static final long WAVE_REDRAW_MS = 100; // 曲线最多 10Hz 重绘，避免每 16ms 刷一次
    private boolean deviceConnected = false;

    private double totalAh = 0;
    private double totalWh = 0;
    private long firstFrameAt = 0;
    private long recordStartAt = 0;
    private android.os.PowerManager.WakeLock recordWakeLock;
    private long recordElapsedSec = 0;
    private long frameCount = 0;
    private final List<String> notes = new ArrayList<>();
    private boolean monitorShown = false;

    private final Runnable scanHint = () -> {
        if (!monitorShown && deviceRows.isEmpty()) {
            scanStatus.setText("扫描 7 秒仍为 0 台：请打开手机“定位”开关，并在系统设置里允许本 App 使用“位置信息”，然后点“重新扫描”。");
        }
    };

    private void startScanAll() {
        if ("usb".equals(activeSource) || "hybrid".equals(activeSource)) return;
        scanStatus.setText("正在扫描全部 BLE 设备…（不过滤名称）");
        ui.removeCallbacks(scanHint);
        ui.postDelayed(scanHint, 7000);
        ble.startScan();
    }

    private static final class DeviceItem {
        BluetoothDevice device;
        String name;
        int rssi;
        long lastSeen;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        d = dm.density;
        float widthDp = dm.widthPixels / d;
        float heightDp = dm.heightPixels / d;
        uiScale = Math.max(MIN_UI_SCALE, Math.min(MAX_UI_SCALE,
                Math.min(widthDp / REF_WIDTH_DP, heightDp / REF_HEIGHT_DP)));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ble = new C2BleClient(this, this);
        recorder = new C2Recorder(this);
        settings = new C2Settings(this);
        debounceOn = settings.isDebounce();
        usbClient = new C2UsbClient(this, new C2UsbClient.Listener() {
            @Override
            public void onStatus(String text, boolean connected) {
                if ("hybrid".equals(activeSource)) {
                    if (connected && text.contains("已连接")) {
                        hybridUsbReady = true;
                        deviceConnected = true;
                        refreshHybridStatus(null);
                        if (!monitorShown) showMonitorPage();
                    } else if (!connected && !text.contains("等待授权")) {
                        abortHybrid("USB 连接失败：" + text);
                    } else {
                        refreshHybridStatus(text);
                    }
                    return;
                }
                if (!"usb".equals(activeSource)) return;
                applyConnectionStatus(text, connected);
            }

            @Override
            public void onSample(float voltage, float current, float dPlus, float dMinus, float cc1, float cc2) {
                if (!"usb".equals(activeSource) && !"hybrid".equals(activeSource)) return;
                MainActivity.this.onUsbSample(voltage, current, dPlus, dMinus, cc1, cc2);
            }

            @Override
            public void onFrame(C2Frame f) {
                if (!"usb".equals(activeSource) && !"hybrid".equals(activeSource)) return;
                // Every 10 USB packets: only feed the recorder; the UI already got each sample.
                if (!recorder.isRecording()) return;
                if ("hybrid".equals(activeSource)) {
                    f.withBleMeta(hybridDirection, hybridTemp, hybridProtocol, hybridMaxPower,
                            hybridSrc, hybridPos, hybridPps, hybridPpsCurrent);
                }
                recorder.write(System.currentTimeMillis(), f);
            }

            @Override
            public void onProtocolResult(int index, boolean present, String text) {
                MainActivity.this.onProtocolResult(index, present, text);
            }

            @Override
            public void onProtocolRaw(String hex) {
                MainActivity.this.onProtocolRaw(hex);
            }

            @Override
            public void onAuxPacket(byte[] packet, int length) {
                MainActivity.this.onAuxPacket(packet, length);
            }

            @Override
            public void onDisconnected() {
                resetPdState();
                if ("hybrid".equals(activeSource)) {
                    abortHybrid("USB 已断开，混合模式结束");
                    return;
                }
                if (!"usb".equals(activeSource)) return;
                deviceConnected = false;
                if (recorder.isRecording()) stopRecording();
            }
        });
        installCrashLogger();
        buildUi();
        setupEdgeToEdge();
        ensurePermissions();
        showLastCrashIfAny();
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(getIntent().getAction())) {
            root.post(this::connectUsb);
        }
    }

    private int dp(float v) { return Math.round(v * d * uiScale); }

    private float sp(float v) { return v * uiScale; }

    /**
     * 全面屏 / Android 15 edge-to-edge 适配：
     * 让背景延伸到状态栏和导航栏下方，再把内容区域安全地缩进到系统栏和刘海下方。
     */
    private void setupEdgeToEdge() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            android.view.WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                // 深色背景始终使用浅色状态栏图标
                controller.setSystemBarsAppearance(0,
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        }
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
        }

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int left, top, right, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = safe.left;
                top = safe.top;
                right = safe.right;
                bottom = safe.bottom;
            } else {
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
                if (Build.VERSION.SDK_INT >= 28) {
                    android.view.DisplayCutout cutout = insets.getDisplayCutout();
                    if (cutout != null) {
                        left = Math.max(left, cutout.getSafeInsetLeft());
                        top = Math.max(top, cutout.getSafeInsetTop());
                        right = Math.max(right, cutout.getSafeInsetRight());
                        bottom = Math.max(bottom, cutout.getSafeInsetBottom());
                    }
                }
            }
            v.setPadding(left, top, right, bottom);
            return insets;
        });
        root.requestApplyInsets();
    }

    private GradientDrawable round(int fill, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable roundStroke(int fill, float radiusDp, int strokeColor) {
        GradientDrawable g = round(fill, radiusDp);
        g.setStroke(dp(1), strokeColor);
        return g;
    }

    private TextView tv(String text, float spValue, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp(spValue));
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);
        return t;
    }

    private Button button(String text, int bg, int fg) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(sp(14));
        b.setTextColor(fg);
        b.setAllCaps(false);
        b.setBackground(round(bg, 10));
        // 小屏按比例缩放后，取消系统按钮默认最小宽度，避免一行按钮被撑出屏幕。
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(16), dp(9), dp(16), dp(9));
        b.setMinHeight(dp(42));
        b.setStateListAnimator(null);
        return b;
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(C_BG);
        buildScanPage();
        buildMonitorPage();
        root.addView(scanPage);
        root.addView(monitorPage);
        monitorPage.setVisibility(View.GONE);
        setContentView(root);
    }

    private void buildScanPage() {
        scanPage = new LinearLayout(this);
        scanPage.setOrientation(LinearLayout.VERTICAL);
        scanPage.setBackgroundColor(C_BG);
        scanPage.setPadding(dp(18), dp(26), dp(18), dp(16));

        TextView title = tv("C2 Monitor", 28, C_TEXT, true);
        scanPage.addView(title);
        TextView sub = tv("正点原子 C2 Std 蓝牙实时上位机 · 列出全部 BLE 设备", 13, C_MUTED, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(4);
        scanPage.addView(sub, lp);

        scanStatus = tv("准备就绪", 13, C_CYAN, false);
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        scanPage.addView(scanStatus, lp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        scanPage.addView(row, lp);

        Button rescan = button("重新扫描", Color.parseColor("#1A2A44"), C_CYAN);
        rescan.setOnClickListener(v -> {
            pdRestoreBeforeExit();
            activeSource = "none";
            usbClient.disconnect();
            devices.clear();
            refreshDeviceList();
            ble.stopScan();
            startScanAll();
        });
        row.addView(rescan);

        Button disconnect = button("断开重连", Color.parseColor("#1A2A44"), C_MUTED);
        disconnect.setOnClickListener(v -> ble.disconnect());
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(-2, -2);
        lp2.leftMargin = dp(10);
        row.addView(disconnect, lp2);

        Button scanSettings = button("设置", Color.parseColor("#1A2A44"), C_CYAN);
        scanSettings.setOnClickListener(v -> showSettingsDialog());
        lp2 = new LinearLayout.LayoutParams(-2, -2);
        lp2.leftMargin = dp(10);
        row.addView(scanSettings, lp2);

        LinearLayout usbRow = new LinearLayout(this);
        usbRow.setOrientation(LinearLayout.HORIZONTAL);
        Button usbConnect = button("USB 数据线连接", Color.parseColor("#173A2E"), C_GREEN);
        usbConnect.setOnClickListener(v -> connectUsb());
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(0, -2, 1f);
        usbRow.addView(usbConnect, ulp);
        Button hybridConnect = button("USB+蓝牙 混合", Color.parseColor("#1A2A44"), C_CYAN);
        hybridConnect.setOnClickListener(v -> connectUsbHybrid());
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, -2, 1f);
        hlp.leftMargin = dp(8);
        usbRow.addView(hybridConnect, hlp);
        lp2 = new LinearLayout.LayoutParams(-1, -2);
        lp2.topMargin = dp(8);
        scanPage.addView(usbRow, lp2);

        Button logQuery = button("C2LOG 文件查询", Color.parseColor("#1A2A44"), C_CYAN);
        logQuery.setOnClickListener(v -> showC2LogList());
        LinearLayout.LayoutParams lqlp = new LinearLayout.LayoutParams(-1, -2);
        lqlp.topMargin = dp(8);
        scanPage.addView(logQuery, lqlp);

        deviceAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, deviceRows) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView t = (TextView) super.getView(position, convertView, parent);
                t.setTextColor(C_TEXT);
                t.setTextSize(sp(15));
                t.setPadding(dp(14), dp(12), dp(14), dp(12));
                return t;
            }
        };
        deviceList = new ListView(this);
        deviceList.setAdapter(deviceAdapter);
        deviceList.setDivider(null);
        deviceList.setDividerHeight(dp(8));
        deviceList.setSelector(android.R.color.transparent);
        lp = new LinearLayout.LayoutParams(-1, 0, 1f);
        lp.topMargin = dp(10);
        scanPage.addView(deviceList, lp);
        deviceList.setOnItemClickListener((parent, view, position, id) -> {
            String addr = deviceAddrs.get(position);
            DeviceItem it = devices.get(addr);
            if (it != null) {
                pdRestoreBeforeExit();
                activeSource = "ble";
                usbClient.disconnect();
                scanStatus.setText("正在连接 " + it.name + " …（若 8 秒无响应会自动提示重试）");
                ble.setRssi(it.rssi);
                ble.connect(it.device);
            }
        });

        TextView tip = tv("蓝牙：连接 → MTU 517 → 订阅 FFF1 → 注册 → 200ms 轮询\nUSB：数据线接 C2 的 PC-USB IN 口 → 点上方按钮（手机需支持 OTG）", 11, C_MUTED, false);
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        scanPage.addView(tip, lp);
    }

    private void buildMonitorPage() {
        monitorPage = new ScrollView(this);
        monitorPage.setBackgroundColor(C_BG);
        monitorPage.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(22), dp(14), dp(20));
        monitorPage.addView(content);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = tv("C2 实时监测", 22, C_TEXT, true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        Button monitorSettings = button("设置", Color.parseColor("#1A2A44"), C_CYAN);
        monitorSettings.setOnClickListener(v -> showSettingsDialog());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.rightMargin = dp(8);
        header.addView(monitorSettings, slp);
        Button back = button("设备列表", Color.parseColor("#1A2A44"), C_CYAN);
        back.setOnClickListener(v -> {
            pdRestoreBeforeExit();
            activeSource = "none";
            usbClient.disconnect();
            ble.disconnect();
            showScanPage();
        });
        header.addView(back);
        content.addView(header);

        monitorStatus = tv("等待连接", 12, C_MUTED, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        content.addView(monitorStatus, lp);

        // 原来这些 TextView 供数据更新用，不直接显示；界面改成仿 C2 真机表盘。
        tvVolt = tv("", 20, C_BLUE, true);
        tvCurr = tv("", 20, C_ORANGE, true);
        tvPower = tv("", 20, C_GREEN, true);
        tvAh = tv("", 12, C_MUTED, false);
        tvWh = tv("", 12, C_MUTED, false);
        tvTemp = tv("", 12, C_MUTED, false);
        tvProtocol = tv("", 12, C_MUTED, false);
        tvPorts = tv("", 12, C_MUTED, false);
        tvDirection = tv("方向 --   ·   采样 --   ·   时长 00:00", 12, C_MUTED, false);
        tvElapsed = tv("已接收 0 帧", 11, Color.parseColor("#6E819B"), false);

        tvAlarm = tv("告警：未开启", 12, C_MUTED, false);
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        content.addView(tvAlarm, lp);

        // 仿官方 APP 主界面
        officialView = new C2OfficialView(this);
        lp = new LinearLayout.LayoutParams(-1, dp(292));
        lp.topMargin = dp(8);
        content.addView(officialView, lp);
        officialView.setOnPowerChartClickListener(this::showWaveformDialog);

        // 协议测试页（默认隐藏，点“协议测试页”切换）
        faceView = new C2FaceView(this);
        faceView.setOnClickListener(v -> setFaceMode(faceView.getMode() == C2FaceView.MODE_MAIN ? C2FaceView.MODE_PROTO : C2FaceView.MODE_MAIN));
        lp = new LinearLayout.LayoutParams(-1, dp(345));
        lp.topMargin = dp(8);
        content.addView(faceView, lp);
        faceView.setVisibility(View.GONE);
        faceView.setOnTileListener((key, label) -> onProtocolTileClick(key, label));
        statsView = null;

        LinearLayout faceBtns = new LinearLayout(this);
        faceBtns.setOrientation(LinearLayout.HORIZONTAL);
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        content.addView(faceBtns, lp);
        faceMainBtn = button("官方主界面", Color.parseColor("#173A2E"), C_GREEN);
        faceMainBtn.setOnClickListener(v -> setFaceMode(C2FaceView.MODE_MAIN));
        faceBtns.addView(faceMainBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        faceProtoBtn = button("协议测试页", Color.parseColor("#1A2A44"), C_MUTED);
        faceProtoBtn.setOnClickListener(v -> setFaceMode(C2FaceView.MODE_PROTO));
        lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.leftMargin = dp(8);
        faceBtns.addView(faceProtoBtn, lp);
        setFaceMode(C2FaceView.MODE_MAIN);

        Button pdDetailBtn = button("查看 PD 详细档位（Fixed / PPS）", Color.parseColor("#1A2A44"), C_CYAN);
        pdDetailBtn.setOnClickListener(v -> promptPdDetail());
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        content.addView(pdDetailBtn, lp);

        // 方向/采样档位/时长/接收样本数这两行状态不显示在监测页（数据仍内部更新）
        tvDirection = tv("", 12, C_MUTED, false);
        tvElapsed = tv("", 11, Color.parseColor("#6E819B"), false);

        // buttons
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        content.addView(btns, lp);
        Button reset = button("清零容量 / 波形", Color.parseColor("#1A2A44"), C_CYAN);
        reset.setOnClickListener(v -> resetStats());
        btns.addView(reset, new LinearLayout.LayoutParams(0, -2, 1f));


        LinearLayout btns2 = new LinearLayout(this);
        btns2.setOrientation(LinearLayout.HORIZONTAL);
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        content.addView(btns2, lp);

        recordBtn = button("开始记录", Color.parseColor("#173A2E"), C_GREEN);
        recordBtn.setOnClickListener(v -> toggleRecording());
        btns2.addView(recordBtn, new LinearLayout.LayoutParams(0, -2, 1f));


        Button detectBtn = button("USB 协议检测（约 1 分钟）", Color.parseColor("#1A2A44"), C_CYAN);
        detectBtn.setOnClickListener(v -> promptProtocolDetect());
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        content.addView(detectBtn, lp);

        pdTrigBtn = button("PD 固定档触发（诱骗）", Color.parseColor("#2A1A2E"), C_ORANGE);
        pdTrigBtn.setOnClickListener(v -> onPdButtonClick());
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        content.addView(pdTrigBtn, lp);
        updatePdBtn();

        tvRecord = tv("", 11, Color.parseColor("#7E93B0"), false);

        // 波形不再常驻在页面底部，点击主界面小功率曲线时弹窗查看
        waveform = new WaveformView(this, null);
        waveform.setBackground(round(C_CARD2, 14));
        waveform.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(420)));

        tvLog = tv("", 10, Color.parseColor("#6E819B"), false);
    }

    private TextView addValueCard(LinearLayout parent, String name, String unit, int color, int index) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(C_CARD, 14));
        box.setPadding(dp(9), dp(11), dp(9), dp(11));
        TextView label = tv(name, 12, color, true);
        box.addView(label);
        TextView val = tv("--", 22, C_TEXT, true);
        val.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(7);
        box.addView(val, lp);
        TextView u = tv(unit, 11, C_MUTED, false);
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(1);
        box.addView(u, lp);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(0, -2, 1f);
        if (index > 0) boxLp.leftMargin = dp(8);
        parent.addView(box, boxLp);
        return val;
    }

    private TextView addSmallCard(LinearLayout parent, String name, String unit, int index) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(C_CARD, 14));
        box.setPadding(dp(12), dp(9), dp(12), dp(9));
        TextView label = tv(name + " / " + unit, 11, C_MUTED, false);
        box.addView(label);
        TextView val = tv("--", 17, C_TEXT, true);
        val.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(4);
        box.addView(val, lp);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(0, -2, 1f);
        if (index > 0) boxLp.leftMargin = dp(8);
        parent.addView(box, boxLp);
        return val;
    }

    private void ensurePermissions() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            need.add("android.permission.POST_NOTIFICATIONS");
        }
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission("android.permission.BLUETOOTH_SCAN") != PackageManager.PERMISSION_GRANTED)
                need.add("android.permission.BLUETOOTH_SCAN");
            if (checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != PackageManager.PERMISSION_GRANTED)
                need.add("android.permission.BLUETOOTH_CONNECT");
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                need.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
        } else {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                need.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (need.isEmpty()) {
            startScanAll();
        } else {
            requestPermissions(need.toArray(new String[0]), REQ_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM) {
            boolean ok = grantResults.length > 0;
            for (int i = 0; i < permissions.length && i < grantResults.length; i++) {
                // 通知权限被拒不影响扫描和监测，只是后台保活通知不显示
                if ("android.permission.POST_NOTIFICATIONS".equals(permissions[i])) continue;
                if (grantResults[i] != PackageManager.PERMISSION_GRANTED) ok = false;
            }
            if (ok) startScanAll();
            else scanStatus.setText("缺少蓝牙/附近设备或位置权限，无法扫描。请到系统设置里授予本 App “附近设备”和“位置信息”权限。");
        }
    }

    /** Experimental: USB supplies 50 Hz V/I/Ah/Wh, BLE supplies protocol, temperature and direction. */
    private void connectUsbHybrid() {
        if (recorder.isRecording()) stopRecording();
        // Tear down old connections while activeSource is neutral, then start both after callbacks drain.
        activeSource = "none";
        hybridUsbReady = false;
        hybridBleConnecting = false;
        hybridBleReady = false;
        hybridBleFrameAt = 0;
        clearHybridMeta();
        ble.stopScan();
        ble.disconnect();
        usbClient.disconnect();
        scanStatus.setText("混合模式：准备连接 USB + 蓝牙…");
        monitorStatus.setText("混合模式：准备连接 USB + 蓝牙…");
        ui.postDelayed(this::beginHybridConnect, 180);
    }

    private void beginHybridConnect() {
        if ("ble".equals(activeSource) || "usb".equals(activeSource)) return;
        activeSource = "hybrid";
        hybridUsbReady = false;
        hybridBleConnecting = false;
        hybridBleReady = false;
        hybridBleFrameAt = 0;
        clearHybridMeta();
        refreshHybridStatus(null);
        usbClient.connect();
        ble.startScan();
        ui.removeCallbacks(hybridNoFrameHint);
        ui.postDelayed(hybridNoFrameHint, 3500);
    }

    private void abortHybrid(String msg) {
        activeSource = "none";
        hybridUsbReady = false;
        hybridBleConnecting = false;
        hybridBleReady = false;
        hybridBleFrameAt = 0;
        deviceConnected = false;
        ui.removeCallbacks(detectIdle);
        detectDone = true;
        ble.stopScan();
        ble.disconnect();
        usbClient.disconnect();
        scanStatus.setText(msg);
        monitorStatus.setText(msg);
        if (recorder.isRecording()) stopRecording();
    }

    private void refreshHybridStatus(String extra) {
        String s = "混合模式（实验）：" + (hybridUsbReady ? "USB 已连" : "USB 连接中")
                + " · " + (hybridBleReady ? "蓝牙已连" : (hybridBleConnecting ? "蓝牙连接中…" : "蓝牙未连"));
        if (extra != null && !extra.isEmpty()) s = s + "\n" + extra;
        scanStatus.setText(s);
        monitorStatus.setText(s);
    }

    private void clearHybridMeta() {
        hybridTemp = 0;
        hybridDirection = 0;
        hybridProtocol = "";
        hybridMaxPower = "";
        hybridSrc = "";
        hybridPos = "";
        hybridPps = "";
        hybridPpsCurrent = "";
        hybridGearText = "";
    }

    private void clearHybridBleFields() {
        clearHybridMeta();
        if (tvTemp == null) return;
        tvTemp.setText("--");
        if ("hybrid".equals(activeSource)) {
            tvProtocol.setText("蓝牙未连接 · 协议信息不可用");
            long base = firstFrameAt == 0 ? System.currentTimeMillis() : firstFrameAt;
            long sec = Math.max(0, (System.currentTimeMillis() - base) / 1000);
            tvDirection.setText(String.format(Locale.US, "方向 --   ·   时长 %02d:%02d", sec / 60, sec % 60));
        }
    }

    private final Runnable hybridNoFrameHint = () -> {
        if ("hybrid".equals(activeSource) && hybridBleReady && hybridBleFrameAt == 0) {
            refreshHybridStatus("蓝牙已注册但 3 秒没收到实时帧：可能固件不支持 USB 与 BLE 同时推流");
        }
    };

    private void showC2LogList() {
        final ArrayList<File> files = new ArrayList<>(recorder.listFiles());
        if (files.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("C2LOG 文件查询")
                    .setMessage("还没有保存的 c2log 记录。\n开始记录后会在内部目录生成 c2log 原始文件。")
                    .setPositiveButton("知道了", null).show();
            return;
        }
        String[] rows = new String[files.size()];
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        for (int i = 0; i < files.size(); i++) {
            File f = files.get(i);
            long frames = C2Recorder.frameCountOf(f);
            boolean active = recorder.isRecording() && f.equals(recorder.getCurrentFile());
            rows[i] = f.getName() + (active ? "  （正在记录）" : "") + "\n"
                    + df.format(new Date(f.lastModified())) + " · 时长 " + durationText(C2Recorder.durationMsOf(f))
                    + " · " + frames + " 帧 · " + sizeText(f.length());
        }
        ListView lv = new ListView(this);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, rows) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView t = (TextView) super.getView(position, convertView, parent);
                t.setTextColor(C_TEXT); t.setTextSize(sp(14));
                t.setPadding(dp(16), dp(12), dp(16), dp(12));
                return t;
            }
        };
        lv.setAdapter(ad);
        lv.setDivider(null);
        lv.setDividerHeight(dp(6));
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("C2LOG 文件（" + files.size() + " 个）")
                .setView(lv)
                .setNegativeButton("关闭", null)
                .create();
        lv.setOnItemClickListener((parent, view, position, id) -> {
            File f = files.get(position);
            if (recorder.isRecording() && f.equals(recorder.getCurrentFile())) {
                Toast.makeText(this, "该文件正在记录中，请先停止记录再导出", Toast.LENGTH_LONG).show();
                return;
            }
            itemActions(f);
        });
        dlg.show();
    }

    private String durationText(long ms) {
        long sec = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60);
    }

    private void itemActions(File f) {
        long frames = C2Recorder.frameCountOf(f);
        String info = f.getName() + "\n时长 " + durationText(C2Recorder.durationMsOf(f)) + " · " + frames + " 帧 · " + sizeText(f.length());
        new AlertDialog.Builder(this)
                .setTitle("C2LOG 文件")
                .setMessage(info)
                .setPositiveButton("导出", (d, w) -> confirmExportLog(f))
                .setNeutralButton("删除", (d, w) -> confirmDeleteLog(f))
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteLog(File f) {
        new AlertDialog.Builder(this)
                .setTitle("删除 c2log")
                .setMessage("确定删除 " + f.getName() + " ？\n删除后无法恢复（已导出的 CSV 等不受影响）。")
                .setPositiveButton("删除", (d, w) -> {
                    if (f.delete()) {
                        Toast.makeText(this, "已删除 " + f.getName(), Toast.LENGTH_SHORT).show();
                        showC2LogList();
                    } else {
                        Toast.makeText(this, "删除失败", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmExportLog(File f) {
        long frames = C2Recorder.frameCountOf(f);
        new AlertDialog.Builder(this)
                .setTitle("导出 c2log")
                .setMessage(f.getName() + "\n" + frames + " 帧 · " + sizeText(f.length())
                        + "\n\n按当前设置导出：" + settings.describe())
                .setPositiveButton("导出", (d, w) -> exportLogFile(f))
                .setNegativeButton("取消", null)
                .show();
    }

    private void exportLogFile(File f) {
        final String base = f.getName().endsWith(".c2log") ? f.getName().substring(0, f.getName().length() - 6) : f.getName();
        final String fmt = settings.getFormat();
        final String comp = settings.getCompression();
        new Thread(() -> {
            try {
                C2Exporter.Result r = C2Exporter.export(this, f, base, fmt, comp);
                runOnUiThread(() -> Toast.makeText(this, "已导出 " + C2Recorder.frameCountOf(f) + " 帧 · " + sizeText(r.bytes) + "\n" + r.displayPath, Toast.LENGTH_LONG).show());
            } catch (Exception | LinkageError e) {
                String m = e.getMessage(); if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
                final String msg = m;
                runOnUiThread(() -> Toast.makeText(this, "导出失败：" + msg, Toast.LENGTH_LONG).show());
            }
        }, "c2-export-log").start();
    }

    private void connectUsb() {
        if (recorder.isRecording()) stopRecording();
        activeSource = "usb";
        ble.stopScan();
        ble.disconnect();
        scanStatus.setText("正在查找 C2 USB 设备…");
        monitorStatus.setText("正在查找 C2 USB 设备…");
        usbClient.connect();
    }

    private void applyConnectionStatus(String text, boolean connected) {
        deviceConnected = connected;
        scanStatus.setText(text);
        monitorStatus.setText(text);
        if (connected || text.contains("正在连接")) {
            if (!monitorShown && text.contains("已连接")) showMonitorPage();
        }
    }

    @Override
    public void onStatus(String text, boolean connected) {
        if ("usb".equals(activeSource)) return;
        if ("hybrid".equals(activeSource)) {
            if (text.contains("注册成功")) {
                hybridBleReady = true;
                hybridBleConnecting = false;
                refreshHybridStatus("BLE 协议/温度已接入");
                ui.removeCallbacks(hybridNoFrameHint);
                ui.postDelayed(hybridNoFrameHint, 3000);
            } else if (text.contains("已断开")) {
                hybridBleReady = false;
                hybridBleConnecting = false;
                clearHybridBleFields();
                refreshHybridStatus("蓝牙已断开，仅 USB 继续（协议/温度不可用）");
            } else if (text.contains("失败") || text.contains("无法") || text.contains("缺少")
                    || text.contains("未开启") || text.contains("拒绝")) {
                hybridBleConnecting = false;
                refreshHybridStatus("蓝牙：" + text + "（仅 USB 继续）");
            } else {
                refreshHybridStatus(null);
            }
            return;
        }
        applyConnectionStatus(text, connected);
    }

    @Override
    public void onDeviceFound(BluetoothDevice device, String name, int rssi) {
        if ("hybrid".equals(activeSource)) {
            boolean looksC2 = name != null && name.toUpperCase(Locale.US).contains("C2");
            if (looksC2 && !hybridBleConnecting && !hybridBleReady) {
                hybridBleConnecting = true;
                refreshHybridStatus("发现 " + name.trim() + "，正在连接蓝牙…");
                ble.setRssi(rssi);
                ble.connect(device);
            }
            return;
        }
        String addr = device.getAddress();
        DeviceItem it = devices.get(addr);
        if (it == null) {
            it = new DeviceItem();
            it.device = device;
            devices.put(addr, it);
        }
        it.name = (name == null || name.trim().isEmpty()) ? "(未命名)" : name.trim();
        it.rssi = rssi;
        it.lastSeen = System.currentTimeMillis();
        refreshDeviceList();
        scanStatus.setText("正在扫描全部 BLE 设备… 已发现 " + deviceRows.size() + " 台（含未命名设备）");
    }

    private void refreshDeviceList() {
        List<DeviceItem> list = new ArrayList<>(devices.values());
        Collections.sort(list, (a, b) -> Integer.compare(b.rssi, a.rssi));
        deviceRows.clear();
        deviceAddrs.clear();
        for (DeviceItem it : list) {
            String tag = it.name.startsWith("C2") || it.name.contains("BLE") ? "★ " : "";
            deviceRows.add(String.format(Locale.US, "%s%s   %d dBm\n%s", tag, it.name, it.rssi, it.device.getAddress()));
            deviceAddrs.add(it.device.getAddress());
        }
        deviceAdapter.notifyDataSetChanged();
    }

    private void showMonitorPage() {
        monitorShown = true;
        monitorPage.setVisibility(View.VISIBLE);
        scanPage.setVisibility(View.GONE);
        C2MonitorService.start(this, 0, 0, 0, "", "");
    }

    private void showScanPage() {
        C2MonitorService.stop(this);
        activeSource = "none";
        usbClient.disconnect();
        ble.disconnect();
        monitorShown = false;
        monitorPage.setVisibility(View.GONE);
        scanPage.setVisibility(View.VISIBLE);
        scanStatus.setText("已断开，点击设备或重新扫描");
        startScanAll();
    }

    @Override
    public void onFrame(C2Frame f) {
        if ("hybrid".equals(activeSource)) {
            onHybridBleFrame(f);
            return;
        }
        if ("usb".equals(activeSource) && !f.usbSynthetic) return;
        long now = System.currentTimeMillis();
        if (firstFrameAt == 0) firstFrameAt = now;
        frameCount++;
        if (recorder.isRecording()) recorder.write(now, f);
        // 防抖：用这一帧 10 个样本的平均值积分，帧时长按协议 200ms/500ms。
        double sumV = 0, sumI = 0, sumP = 0;
        for (int k = 0; k < 10; k++) {
            sumV += f.voltage[k];
            sumI += f.current[k];
            sumP += (double) f.voltage[k] * f.current[k];
        }
        double avgV = sumV / 10.0, avgI = sumI / 10.0, avgP = sumP / 10.0;
        float frameDt = f.sampleDtSeconds() * 10f;
        totalAh += Math.abs(avgI) * frameDt / 3600.0;
        totalWh += Math.abs(avgP) * frameDt / 3600.0;
        // 曲线只画这一帧 10 点的平均，不画原始 10 点，避免抖动。
        waveform.addSample(now, (float) avgV, (float) avgI);
        if (lastUiRefresh == 0 || now - lastUiRefresh >= uiIntervalMs) {
            lastUiRefresh = now;
            updateReadouts(f, now);
        }
    }

    /** Hybrid mode: BLE frames only provide protocol, temperature and direction; USB owns V/I/Ah/Wh. */
    private void onHybridBleFrame(C2Frame f) {
        long now = System.currentTimeMillis();
        hybridBleFrameAt = now;
        hybridTemp = f.temperature;
        hybridDirection = f.direction;
        hybridProtocol = f.protocol;
        hybridMaxPower = f.maxPowerText;
        hybridSrc = f.srcText;
        hybridPos = f.posText;
        hybridPps = f.ppsText;
        hybridPpsCurrent = f.ppsCurrentText;
        hybridGearText = activeGearText(f, lastUsbVolt);
        if (!hybridBleReady) {
            hybridBleReady = true;
            hybridBleConnecting = false;
            refreshHybridStatus("BLE 协议/温度已接入");
        }
        tvProtocol.setText(String.format(Locale.US, "%s  ·  %s  ·  %s  %s  ·  PPS %s %s",
                blankDash(f.protocol), blankDash(f.maxPowerText), f.srcText, f.posText,
                blankDash(f.ppsText), blankDash(f.ppsCurrentText)));
        tvTemp.setText(f.temperature + "");
        long base = firstFrameAt == 0 ? now : firstFrameAt;
        long sec = Math.max(0, (now - base) / 1000);
        tvDirection.setText(String.format(Locale.US, "方向 %s   ·   蓝牙采样档位 %d   ·   时长 %02d:%02d",
                f.direction == 0 ? "C2R(00)" : "C2L(01)", f.sampleRateField, sec / 60, sec % 60));
    }

    private void resetUsbBlock() {
        usbBlockStartAt = 0;
        lastUsbBlockStartAt = 0;
        usbBlockCount = 0;
        usbSumV = usbSumI = usbSumP = 0;
        usbAvgV = usbAvgI = usbAvgP = 0;
        lastUsbSampleAt = 0;
    }

    private void updateDebounceButton() {
        if (debounceBtn != null) debounceBtn.setText("防抖平均：" + (debounceOn ? "开（10 点平均）" : "关（原始值）"));
    }

    /** USB mode: one packet = one sample (~200 samples/s); accumulate with block average and real elapsed time. */
    private void onUsbSample(float v, float i, float dp, float dm, float c1, float c2) {
        long now = System.currentTimeMillis();
        lastUsbVolt = v;
        if (firstFrameAt == 0) firstFrameAt = now;
        frameCount++;
        // 重新采样：每 10 个样本为一组，算一组平均值。曲线永远只画这组平均值（防抖）。
        if (usbBlockCount == 0) usbBlockStartAt = now;
        usbSumV += v;
        usbSumI += i;
        usbSumP += (double) v * i;
        usbBlockCount++;
        if (!debounceOn) {
            long dtMs = lastUsbSampleAt == 0 ? 5 : now - lastUsbSampleAt;
            if (dtMs < 1 || dtMs > 100) dtMs = 5;
            totalAh += Math.abs((double) i) * (dtMs / 1000.0) / 3600.0;
            totalWh += Math.abs((double) v * i) * (dtMs / 1000.0) / 3600.0;
        }
        boolean blockDone = false;
        if (usbBlockCount >= 10) {
            blockDone = true;
            long dtMs = lastUsbBlockStartAt == 0 ? 50 : usbBlockStartAt - lastUsbBlockStartAt;
            if (dtMs < 10 || dtMs > 500) dtMs = 50;
            lastUsbBlockStartAt = usbBlockStartAt;
            usbAvgV = (float) (usbSumV / 10.0);
            usbAvgI = (float) (usbSumI / 10.0);
            usbAvgP = (float) (usbSumP / 10.0);
            if (debounceOn) {
                totalAh += Math.abs((double) usbAvgI) * (dtMs / 1000.0) / 3600.0;
                totalWh += Math.abs((double) usbAvgP) * (dtMs / 1000.0) / 3600.0;
            }
            // 曲线用 10 点平均后的值，USB 下约 20 个点/秒（50ms 一个点），不再塞原始 200 点/秒的抖动。
            waveform.addSample(now, usbAvgV, usbAvgI);
            usbBlockCount = 0;
            usbSumV = usbSumI = usbSumP = 0;
        }
        lastUsbSampleAt = now;
        // 防抖关闭时仍在每 10 个样本（约 50ms）才刷新一次界面，避免 16ms 原始值狂跳；
        // 只是显示值改用当前原始值，不再做平均。
        if (!debounceOn) {
            if (blockDone) {
                lastUiRefresh = now;
                updateUsbReadouts(v, i, dp, dm, c1, c2, now);
            }
        } else if (lastUiRefresh == 0 || now - lastUiRefresh >= uiIntervalMs) {
            lastUiRefresh = now;
            updateUsbReadouts(v, i, dp, dm, c1, c2, now);
        }
    }

    private void showWaveformDialog() {
        if (waveform == null || isFinishing()) return;
        ViewParent parent = waveform.getParent();
        if (parent instanceof android.view.ViewGroup) ((android.view.ViewGroup) parent).removeView(waveform);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int waveH = Math.min(dp(420), Math.max(dp(180), Math.round(screenH * 0.56f)));
        waveform.setLayoutParams(new LinearLayout.LayoutParams(-1, waveH));
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("实时波形（最近 20 秒滚动 · 10 点平均）")
                .setView(waveform)
                .setPositiveButton("关闭", null)
                .create();
        dlg.setOnDismissListener(d -> {
            ViewParent p = waveform.getParent();
            if (p instanceof android.view.ViewGroup) ((android.view.ViewGroup) p).removeView(waveform);
        });
        dlg.show();
        waveform.redraw();
    }

    private void redrawWaveIfDue(long now) {
        if (now - lastWaveRedraw >= WAVE_REDRAW_MS) {
            lastWaveRedraw = now;
            waveform.redraw();
        }
    }

    private long displayElapsedSec(long now) {
        if (recorder.isRecording() && recordStartAt > 0) {
            return Math.max(0, (now - recordStartAt) / 1000);
        }
        return recordElapsedSec;
    }

    private void updateUsbReadouts(float rawV, float rawI, float dp, float dm, float c1, float c2, long now) {
        boolean useAvg = debounceOn && usbAvgV != 0f;
        float v = useAvg ? usbAvgV : rawV;
        float i = useAvg ? usbAvgI : rawI;
        tvVolt.setText(String.format(Locale.US, "%.5f", v));
        tvCurr.setText(String.format(Locale.US, "%.5f", i));
        float pShown = useAvg ? usbAvgP : v * i;
        tvPower.setText(String.format(Locale.US, "%.4f", pShown));
        int tempShown = "hybrid".equals(activeSource) ? hybridTemp : 0;
        checkAlarms(v, i, pShown, tempShown);
        tvAh.setText(String.format(Locale.US, "%.4f", totalAh));
        tvWh.setText(String.format(Locale.US, "%.3f", totalWh));
        boolean hybrid = "hybrid".equals(activeSource);
        if (!hybrid) {
            tvTemp.setText("--");
            tvProtocol.setText("USB 直连  ·  约 200 样本/秒  ·  单包实时更新");
            long sec = Math.max(0, (now - firstFrameAt) / 1000);
            tvDirection.setText(String.format(Locale.US, "方向 --   ·   采样率约 200SPS   ·   时长 %02d:%02d",
                    sec / 60, sec % 60));
            tvElapsed.setText("已接收 " + frameCount + " 个样本（USB 约 200 样本/秒） · 界面刷新 " + freqLabel());
        } else {
            // Protocol/temperature/direction are owned by the BLE callback in hybrid mode.
            tvElapsed.setText("已接收 " + frameCount + " 个样本（USB 约 200 样本/秒 + BLE 5 帧/秒） · 界面刷新 " + freqLabel());
        }
        tvPorts.setText(String.format(Locale.US, "D+ %.3f V   D- %.3f V   CC1 %.3f V   CC2 %.3f V",
                dp, dm, c1, c2));
        maxCurrentSeen = Math.max(maxCurrentSeen, Math.abs(i));
        maxPowerSeen = Math.max(maxPowerSeen, Math.abs(pShown));
        int dir = hybridDirection;
        safeOfficial(v, i, pShown, dp, dm, c1, c2, tempShown, displayElapsedSec(now), dir);
        safeFaceMain(v, i, pShown, dp, dm, c1, c2, tempShown, protocolFaceText(), dir);
        safeFaceProto(protocolFaceText(), maxPowerFaceText());
        redrawWaveIfDue(now);
        if (now - lastRecordInfoAt >= 250) {
            lastRecordInfoAt = now;
            updateRecordInfo();
        }
    }

    private void updateReadouts(C2Frame f, long now) {
        float v = debounceOn ? mean(f.voltage) : f.latestVoltage();
        float i = debounceOn ? mean(f.current) : f.latestCurrent();
        tvVolt.setText(String.format(Locale.US, "%.5f", v));
        tvCurr.setText(String.format(Locale.US, "%.5f", i));
        float pShown = v * i;
        tvPower.setText(String.format(Locale.US, "%.4f", pShown));
        checkAlarms(v, i, pShown, f.usbSynthetic ? 0 : f.temperature);
        tvAh.setText(String.format(Locale.US, "%.4f", totalAh));
        tvWh.setText(String.format(Locale.US, "%.3f", totalWh));
        tvTemp.setText(f.usbSynthetic ? "--" : (f.temperature + ""));
        if (f.usbSynthetic) {
            tvProtocol.setText("USB 直连  ·  约 200 样本/秒  ·  每帧 10 个样本");
            tvDirection.setText(String.format(Locale.US, "方向 --   ·   采样率约 200SPS   ·   时长 %02d:%02d",
                    Math.max(0, (now - firstFrameAt) / 1000) / 60, Math.max(0, (now - firstFrameAt) / 1000) % 60));
            tvElapsed.setText("已接收 " + frameCount + " 帧（USB 批量传输） · 界面刷新 " + freqLabel());
        } else {
            tvProtocol.setText(String.format(Locale.US, "%s  ·  %s  ·  %s  %s  ·  PPS %s %s",
                    blankDash(f.protocol), blankDash(f.maxPowerText), f.srcText, f.posText,
                    blankDash(f.ppsText), blankDash(f.ppsCurrentText)));
            long sec = Math.max(0, (now - firstFrameAt) / 1000);
            tvDirection.setText(String.format(Locale.US, "方向 %s   ·   采样率档位 %d   ·   时长 %02d:%02d",
                    f.direction == 0 ? "C2R(00)" : "C2L(01)", f.sampleRateField, sec / 60, sec % 60));
            tvElapsed.setText("已接收 " + frameCount + " 帧   ·   BLE 轮询 " + f.pollIntervalMs() + " ms   ·   界面刷新 " + freqLabel());
        }
        tvPorts.setText(String.format(Locale.US, "D+ %.3f V   D- %.3f V   CC1 %.3f V   CC2 %.3f V",
                mean(f.dPlus), mean(f.dMinus), mean(f.cc1), mean(f.cc2)));
        maxCurrentSeen = Math.max(maxCurrentSeen, Math.abs(i));
        maxPowerSeen = Math.max(maxPowerSeen, Math.abs(pShown));
        String fp = f.usbSynthetic ? "USB 直连" : ((f.protocol == null || f.protocol.trim().isEmpty()) ? "---NA---" : f.protocol.trim());
        lastProtocolText = fp;
        lastGearText = activeGearText(f, f.latestVoltage());
        safeOfficial(v, i, pShown, mean(f.dPlus), mean(f.dMinus), mean(f.cc1), mean(f.cc2), f.temperature, displayElapsedSec(now), f.direction);
        safeFaceMain(v, i, pShown, mean(f.dPlus), mean(f.dMinus), mean(f.cc1), mean(f.cc2), f.temperature, fp, f.direction);
        safeFaceProto(fp, f.maxPowerText);
        redrawWaveIfDue(now);
        updateRecordInfo();
    }

    private static float mean(float[] a) {
        float s = 0;
        for (float x : a) s += x;
        return s / a.length;
    }

    private String blankDash(String s) { return (s == null || s.isEmpty()) ? "--" : s; }

    private String freqLabel() {
        if (uiIntervalMs >= 1000) return (uiIntervalMs / 1000) + "s";
        return uiIntervalMs + "ms";
    }

    private void cycleRefreshRate() {
        refreshIndex = (refreshIndex + 1) % REFRESH_OPTIONS.length;
        uiIntervalMs = REFRESH_OPTIONS[refreshIndex];
        if (refreshBtn != null) refreshBtn.setText("刷新 " + freqLabel());
        lastUiRefresh = 0;
        updateRecordInfo();
    }

    private void promptProtocolDetect() {
        if (!("usb".equals(activeSource) || "hybrid".equals(activeSource)) || !usbClient.isConnected()) {
            Toast.makeText(this, "协议检测需要 USB 连接：请用“USB 数据线连接”或“USB+蓝牙 混合”", Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("USB 协议检测")
                .setMessage("C2 会主动与充电头握手识别协议，约 1 分钟；过程中会试探/切换电压，可能中断当前充电。\n\n实时协议栏只是快速监控，SCP/QC3.0 等容易混；这个检测才是逐项识别。确认开始？")
                .setPositiveButton("开始检测", (d, w) -> beginProtocolDetect())
                .setNegativeButton("取消", null)
                .show();
    }

    private final Runnable detectIdle = () -> {
        if (detectDone) return;
        detectDone = true;
        detectLines.append("—— 检测结束（20 秒无新结果）——\n");
        if (detectMsg != null) detectMsg.setText(detectLines.toString());
        if (detectDialog != null && detectDialog.isShowing()) detectDialog.setTitle("协议检测结果");
        usbClient.restartMeasurement();
    };

    private void beginProtocolDetect() {
        detectLines.setLength(0);
        try { if (faceView != null) faceView.resetDetected(); } catch (Throwable ignored) {}
        protocolDetailTexts.clear();
        detectLines.append("检测中，结果陆续返回（约 1 分钟）…\n");
        if (!usbClient.startProtocolDetect()) {
            Toast.makeText(this, "协议检测命令发送失败：USB 未连接或已断开", Toast.LENGTH_LONG).show();
            return;
        }
        detectDone = false;
        detectRawCount = 0;
        detectSeen.clear();
        detectMsg = tv(detectLines.toString(), 13, C_TEXT, false);
        detectMsg.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(detectMsg);
        detectDialog = new AlertDialog.Builder(this)
                .setTitle("协议检测中（约 1 分钟）")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .create();
        detectDialog.show();
        ui.removeCallbacks(detectIdle);
        ui.postDelayed(detectIdle, 60000);
    }

    private void onProtocolResult(int index, boolean present, String text) {
        if (detectDone) return;
        String name = (text == null || text.trim().isEmpty()) ? ("协议 #" + index) : text.trim();
        String key = name;
        int colon = key.indexOf(':');
        if (colon > 0) key = key.substring(0, colon).trim();
        try { if (faceView != null) faceView.noteProtocol(name, present); } catch (Throwable ignored) {}
        if (present) {
            String dk = C2FaceView.keyOf(name);
            if (dk != null) protocolDetailTexts.put(dk, name);
        }
        if (!detectSeen.add(key)) return; // C2 can repeat the same result; show each protocol once
        detectLines.append(present ? "✓ " : "✗ ").append(name).append('\n');
        if (detectMsg != null) detectMsg.setText(detectLines.toString());
        ui.removeCallbacks(detectIdle);
        ui.postDelayed(detectIdle, 20000);
    }

    private void onProtocolRaw(String hex) {
        if (detectDone) return;
        // 0x19 is C2's live protocol-status frame (one entry per packet, e.g. "APPLE ... 2.4A");
        // it is not a detection result and would flood the dialog, so ignore it completely.
        if (hex.startsWith("EE 19")) return;
        // 0x22/0x02/0x03 are acknowledgements/intermediate status frames: they extend the scan window
        // but are not readable protocol results, so don't clutter the dialog with their hex dump.
        if (hex.startsWith("EE 22") || hex.startsWith("EE 02") || hex.startsWith("EE 03")) {
            ui.removeCallbacks(detectIdle);
            ui.postDelayed(detectIdle, 20000);
            return;
        }
        if (detectRawCount >= 12) return;
        detectRawCount++;
        detectLines.append("RAW: ").append(hex).append('\n');
        if (detectMsg != null) detectMsg.setText(detectLines.toString());
        ui.removeCallbacks(detectIdle);
        ui.postDelayed(detectIdle, 20000);
    }

    // ================= PD 固定档触发（诱骗） =================
    private void onAuxPacket(byte[] p, int n) {
        if (p == null || n < 5 || (p[0] & 0xFF) != 0xEE) return;
        int cmd = p[1] & 0xFF, len = p[2] & 0xFF;
        if (pdScanning && cmd == 0x0D && len == 0x3B && n >= 62) {
            byte[] ch = new byte[59];
            System.arraycopy(p, 3, ch, 0, 59);
            pdChunks.add(ch);
        }
        if (cmd == 0x05) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(n, 32); i++) sb.append(String.format("%02X ", p[i] & 0xFF));
            pdLast05Hex = sb.toString().trim();
            if (pd05Frames.size() < 16) pd05Frames.add(java.util.Arrays.copyOf(p, Math.min(n, 64)));
            C2Pd.Reply r = C2Pd.parseReply(p, n);
            if (r == null) r = C2Pd.parseReplyLoose(p, n);
            if (r != null) pdReply = r;
        }
    }

    private void updatePdBtn() {
        if (pdTrigBtn == null) return;
        if (pdScanning) pdTrigBtn.setText("PD 触发：正在读取档位…");
        else if (pdActive != null) pdTrigBtn.setText(String.format(Locale.US, "PD 已触发 %.0fV · 点此恢复/重选", pdActive.volts));
        else if (pdGears != null && !pdGears.isEmpty()) pdTrigBtn.setText("PD 固定档触发（" + pdGears.size() + " 档可选）");
        else pdTrigBtn.setText("PD 固定档触发（诱骗）");
    }

    private void resetPdState() {
        pdGen++;
        pdScanning = false;
        pdActive = null;
        pdGears = null;
        pdAllPdos = null;
        pdReply = null;
        pd05Frames.clear();
        pdQuerySent = 0;
        pdChunks.clear();
        updatePdBtn();
    }

    private boolean hasUsbForPd() {
        return ("usb".equals(activeSource) || "hybrid".equals(activeSource)) && usbClient.isConnected();
    }

    private void onPdButtonClick() {
        if (!hasUsbForPd()) {
            Toast.makeText(this, "PD 触发需要 USB 连接：请用“USB 数据线连接”或“USB+蓝牙 混合”", Toast.LENGTH_LONG).show();
            return;
        }
        if (pdScanning) {
            Toast.makeText(this, "正在读取 PD 档位，请稍等约 10 秒", Toast.LENGTH_SHORT).show();
            return;
        }
        if (pdActive != null) {
            new AlertDialog.Builder(this)
                    .setTitle(String.format(Locale.US, "当前已触发 %.0fV", pdActive.volts))
                    .setMessage("要恢复到最低固定档（通常 5V），还是重新读取充电头的 PD 档位？")
                    .setPositiveButton("恢复最低档", (d, w) -> restorePdLowest(true))
                    .setNeutralButton("重新读档", (d, w) -> promptPdScan())
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        if (pdGears != null && !pdGears.isEmpty()) {
            showGearDialog();
            return;
        }
        promptPdScan();
    }

    private void onProtocolTileClick(String key, String label) {
        if (!hasUsbForPd()) {
            Toast.makeText(this, "查看协议档位需要 USB 连接：请用“USB 数据线连接”或“USB+蓝牙 混合”", Toast.LENGTH_LONG).show();
            return;
        }
        if ("pd".equals(key)) {
            promptPdDetail();
            return;
        }
        boolean on = faceView != null && faceView.isProtocolOn(key);
        if (!on) {
            Toast.makeText(this, label + " 当前未高亮（未检测到支持），请先运行“USB 协议检测”", Toast.LENGTH_SHORT).show();
            return;
        }
        showOtherProtocolDetail(key, label);
    }

    private void showOtherProtocolDetail(String key, String label) {
        StringBuilder sb = new StringBuilder();
        String dt = protocolDetailTexts.get(key);
        if (dt != null && !dt.isEmpty()) sb.append("C2 协议检测结果：").append(dt).append("\n");
        String live = "hybrid".equals(activeSource) ? hybridProtocol : "";
        if (live != null && !live.isEmpty() && key.equals(C2FaceView.keyOf(live))) {
            sb.append("当前实时协议：").append(live);
            if (hybridMaxPower != null && !hybridMaxPower.isEmpty()) sb.append("  ").append(hybridMaxPower);
            sb.append("\n");
            if (hybridPps != null && !hybridPps.isEmpty() && !hybridPps.startsWith("---")) sb.append("PPS：").append(hybridPps).append(" ").append(hybridPpsCurrent).append("\n");
            if (hybridSrc != null && !hybridSrc.isEmpty()) sb.append("供电能力：").append(hybridSrc).append("  ").append(hybridPos).append("\n");
        }
        if (sb.length() == 0) sb.append("C2 未返回该协议的详细字段。\n");
        sb.append("\n说明：该协议 C2 只返回名称/最大功率等摘要；完整 Fixed/PPS 档位列表目前只有 PD 能从 C2 读出。");
        new AlertDialog.Builder(this)
                .setTitle(label + " 详细档位")
                .setMessage(sb.toString())
                .setPositiveButton("关闭", null)
                .show();
    }

    private void promptPdDetail() {
        if (!hasUsbForPd()) {
            Toast.makeText(this, "查看 PD 档位需要 USB 连接：请用“USB 数据线连接”或“USB+蓝牙 混合”", Toast.LENGTH_LONG).show();
            return;
        }
        if (pdAllPdos != null && !pdAllPdos.isEmpty()) {
            showPdDetailDialog();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("读取 PD 详细档位")
                .setMessage("将读取充电头的 PD 能力列表（Fixed/PPS 等），约 10 秒；期间实时数据暂停，C2 会让充电头重新协商一次（保持 5V），不会升压。\n\n输出端请保持空载。开始读取？")
                .setPositiveButton("开始读取", (d, w) -> beginPdScan(true))
                .setNegativeButton("取消", null)
                .show();
    }

    private void showPdDetailDialog() {
        if (pdAllPdos == null || pdAllPdos.isEmpty()) {
            Toast.makeText(this, "还没有档位数据，请先读取", Toast.LENGTH_SHORT).show();
            return;
        }
        List<C2Pd.Pdo> fixed = C2Pd.fixedPdos(pdAllPdos);
        List<C2Pd.Pdo> pps = new ArrayList<>();
        List<C2Pd.Pdo> other = new ArrayList<>();
        for (C2Pd.Pdo p : pdAllPdos) {
            if (p.kind == 3) pps.add(p);
            else if (p.kind != 0) other.add(p);
        }
        StringBuilder sb = new StringBuilder();
        double fixMax = 0, ppsMax = 0;
        for (C2Pd.Pdo p : fixed) fixMax = Math.max(fixMax, p.vMax * p.iMax);
        for (C2Pd.Pdo p : pps) ppsMax = Math.max(ppsMax, p.vMax * p.iMax);
        StringBuilder head = new StringBuilder("PD3.0");
        if (fixMax > 0) head.append(String.format(Locale.US, "  FIX %.0fW", fixMax));
        if (ppsMax > 0) head.append(String.format(Locale.US, "  PPS %.0fW", ppsMax));
        sb.append(head).append("\n\n");
        for (C2Pd.Pdo p : fixed) {
            sb.append(String.format(Locale.US, "Fixed:%.1fV %.2fA\n", p.vMax, p.iMax));
        }
        int pi = 1;
        for (C2Pd.Pdo p : pps) {
            sb.append(String.format(Locale.US, "PPS%s:%.1fV-%.1fV %.2fA\n", pi == 1 ? "" : String.valueOf(pi), p.vMin, p.vMax, p.iMax));
            pi++;
        }
        for (C2Pd.Pdo p : other) {
            if (p.kind == 1) sb.append(String.format(Locale.US, "Battery:%.1fV-%.1fV\n", p.vMin, p.vMax));
            else if (p.kind == 2) sb.append(String.format(Locale.US, "Variable:%.1fV-%.1fV %.2fA\n", p.vMin, p.vMax, p.iMax));
            else if (p.kind == 4) sb.append(String.format(Locale.US, "AVS:%.1fV-%.1fV\n", p.vMin, p.vMax));
            else if (p.kind == 5) sb.append(String.format(Locale.US, "SPR-AVS:%.1fV-%.1fV %.2fA\n", p.vMin, p.vMax, p.iMax));
        }
        TextView msg = tv(sb.toString().trim(), 15, C_TEXT, false);
        msg.setLineSpacing(dp(4), 1f);
        msg.setPadding(dp(22), dp(8), dp(22), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(msg);
        new AlertDialog.Builder(this)
                .setTitle("充电头 PD 档位详情")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void promptPdScan() {
        new AlertDialog.Builder(this)
                .setTitle("PD 固定档触发（诱骗）")
                .setMessage("先读取充电头的 PD 固定档（约 10 秒），期间实时数据暂停，C2 会让充电头重新协商一次（保持 5V），不会升压。\n\n"
                        + "⚠ 读取和触发前，请确认 C2 输出端空载，或只接明确支持对应高压的设备；不要接手机/电脑等怕高压设备。\n"
                        + "本功能只做 PD 固定档（5/9/12/15/20/28V 等），不做 PPS/AVS 调压，也不做 QC/SCP 等私有协议。\n\n开始读取？")
                .setPositiveButton("开始读取", (d, w) -> beginPdScan(false))
                .setNegativeButton("取消", null)
                .show();
    }

    private void beginPdScan(boolean showDetailAfter) {
        if (!hasUsbForPd()) {
            Toast.makeText(this, "USB 未连接", Toast.LENGTH_SHORT).show();
            return;
        }
        final int gen = ++pdGen;
        pdScanning = true;
        pdShowDetailAfterScan = showDetailAfter;
        pdChunks.clear();
        pd05Frames.clear();
        pdReply = null;
        pdLast05Hex = "";
        pdQuerySent = 0;
        pdGears = null;
        pdAllPdos = null;
        updatePdBtn();
        usbClient.setAuxBusy(15000);
        if (!usbClient.sendCommand(C2Pd.sniffCmd(true))) {
            pdScanning = false;
            updatePdBtn();
            Toast.makeText(this, "PD 读档命令发送失败", Toast.LENGTH_LONG).show();
            return;
        }
        // 查询档位编号：600ms 后开始，之后每 1 秒重试一次，直到收到 EE 05 16 或读档结束
        Runnable ask = new Runnable() {
            @Override public void run() {
                if (gen != pdGen || !pdScanning || pdReply != null) return;
                if (pdQuerySent < 11) {
                    if (usbClient.sendCommand(C2Pd.queryPdCmd())) pdQuerySent++;
                    ui.postDelayed(this, 1000);
                }
            }
        };
        ui.postDelayed(ask, 600);
        ui.postDelayed(() -> {
            if (gen == pdGen) finishPdScan();
        }, 11200);
    }

    private void finishPdScan() {
        if (!pdScanning) return;
        pdScanning = false;
        usbClient.sendCommand(C2Pd.sniffCmd(false));
        usbClient.setAuxBusy(1200);
        usbClient.restartMeasurement();
        updatePdBtn();

        List<C2Pd.Pdo> all = C2Pd.decodeCaps(pdChunks);
        if (all == null || all.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("没读到 PD 档位")
                    .setMessage("未解出充电头的 Source_Capabilities。请确认：\n"
                            + "• 充电头/充电宝接在 C2 的 IN 口，支持 USB PD；\n"
                            + "• C2 的 OUT 端空载；\n"
                            + "• 用的是 USB 数据线直连（不是纯蓝牙）。\n\n"
                            + "为安全起见，本次不提供触发。可换一个 PD 充电头再试。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        pdAllPdos = all;
        if (pdShowDetailAfterScan) {
            pdShowDetailAfterScan = false;
            showPdDetailDialog();
            return;
        }
        List<C2Pd.Pdo> fixed = C2Pd.fixedPdos(all);
        if (pdReply == null && !pd05Frames.isEmpty()) {
            for (byte[] fr : pd05Frames) {
                C2Pd.Reply r = C2Pd.parseReply(fr, fr.length);
                if (r == null) r = C2Pd.parseReplyLoose(fr, fr.length);
                if (r != null) { pdReply = r; break; }
            }
        }
        if (pdReply == null) {
            new AlertDialog.Builder(this)
                    .setTitle("没收到 C2 档位编号")
                    .setMessage("读到了 PD 档位，但没收到 C2 的 EE 05 16 回复（已重试发送 " + pdQuerySent + " 次 05 01 查询）。为安全起见不触发。\n\n"
                            + (pdLast05Hex.isEmpty() ? "（期间没收到任何 05 命令回复）" : "最后收到的 05 帧：" + pdLast05Hex) + "\n\n"
                            + "如果一直没有任何 05 回复，请先把 C2 固件升级到 V2.5.4 后再试；也可以换一条能传数据的 USB 线。")
                    .setPositiveButton("知道了", null).show();
            return;
        }
        List<C2Pd.Gear> gears = C2Pd.mapFixed(pdReply.codes, fixed);
        if (gears == null || gears.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("档位对不上，已取消触发")
                    .setMessage(String.format(Locale.US, "充电头固定档 %d 个，C2 可用档位编号 %d 个，数量对不上，无法可靠判断每个编号对应多少伏。\n\n为安全起见不提供触发。",
                            fixed.size(), pdReply.codes == null ? 0 : pdReply.codes.length))
                    .setPositiveButton("知道了", null).show();
            return;
        }
        pdGears = gears;
        updatePdBtn();
        showGearDialog();
    }

    private void showGearDialog() {
        if (pdGears == null || pdGears.isEmpty()) return;
        CharSequence[] items = new CharSequence[pdGears.size()];
        for (int i = 0; i < pdGears.size(); i++) {
            C2Pd.Gear g = pdGears.get(i);
            items[i] = String.format(Locale.US, "%.0f V  ·  最大 %.2f A", g.volts, g.iMax);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("选择要触发的 PD 固定档")
                .setItems(items, (d, which) -> confirmTrigger(pdGears.get(which)))
                .setNegativeButton("关闭", null);
        b.setNeutralButton("档位详情", (d, w) -> showPdDetailDialog());
        b.show();
    }

    private C2Pd.Gear lowestGear() {
        if (pdGears == null) return null;
        C2Pd.Gear low = null;
        for (C2Pd.Gear g : pdGears) if (low == null || g.volts < low.volts) low = g;
        return low;
    }

    private void confirmTrigger(final C2Pd.Gear g) {
        new AlertDialog.Builder(this)
                .setTitle(String.format(Locale.US, "触发 %.0fV？", g.volts))
                .setMessage(String.format(Locale.US, "将向 C2 发送诱骗命令：申请 PD 固定档 %.0fV（充电头最大 %.2fA）。\n\n"
                        + "⚠ C2 输出端现在必须空载，或只接明确支持 %.0fV 的设备；手机/电脑等不要接。\n"
                        + "触发后 C2 会把该电压送到输出端，需要时点“PD 已触发…”按钮恢复最低档。\n\n确认触发？",
                        g.volts, g.iMax, g.volts))
                .setPositiveButton("确认触发", (d, w) -> sendPdTrigger(g))
                .setNegativeButton("取消", null)
                .show();
    }

    private void sendPdTrigger(final C2Pd.Gear g) {
        if (!hasUsbForPd()) {
            Toast.makeText(this, "USB 未连接", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!usbClient.sendCommand(C2Pd.triggerCmd(g.code))) {
            Toast.makeText(this, "触发命令发送失败", Toast.LENGTH_LONG).show();
            return;
        }
        pdActive = g;
        updatePdBtn();
        usbClient.setAuxBusy(4500);
        final int gen = ++pdGen;
        final long t0 = System.currentTimeMillis();
        Runnable verify = new Runnable() {
            @Override public void run() {
                if (gen != pdGen || pdActive != g) return;
                long now = System.currentTimeMillis();
                boolean fresh = now - lastUsbSampleAt < 700;
                float v = lastUsbVolt;
                if (fresh && v > 0.1f && Math.abs(v - g.volts) <= Math.max(0.5, 0.08 * g.volts)) {
                    Toast.makeText(MainActivity.this, String.format(Locale.US, "触发成功：测得 %.2fV", v), Toast.LENGTH_SHORT).show();
                    updatePdBtn();
                    return;
                }
                if (now - t0 < 5200) {
                    ui.postDelayed(this, 350);
                    return;
                }
                pdActive = null;
                updatePdBtn();
                Toast.makeText(MainActivity.this, String.format(Locale.US, "触发未成功：5 秒内测得 %.2fV（目标 %.0fV），已自动回最低档", v, g.volts), Toast.LENGTH_LONG).show();
                restorePdLowest(false);
            }
        };
        ui.postDelayed(verify, 1500);
    }

    private void restorePdLowest(boolean showToast) {
        C2Pd.Gear low = lowestGear();
        if (low == null || !hasUsbForPd()) {
            pdActive = null;
            updatePdBtn();
            return;
        }
        boolean need = pdActive == null || pdActive.code != low.code;
        if (need) {
            boolean ok = usbClient.sendCommand(C2Pd.triggerCmd(low.code));
            if (ok) usbClient.setAuxBusy(3000);
            if (showToast) Toast.makeText(this, ok ? String.format(Locale.US, "已发送恢复 %.0fV 命令", low.volts) : "恢复命令发送失败", Toast.LENGTH_SHORT).show();
        } else if (showToast) {
            Toast.makeText(this, String.format(Locale.US, "当前就是最低档 %.0fV", low.volts), Toast.LENGTH_SHORT).show();
        }
        pdActive = null;
        pdGen++;
        updatePdBtn();
    }

    /** 退出监控/切换设备/拔线前，若还处于高压档，先发一帧恢复到最低固定档。 */
    private void pdRestoreBeforeExit() {
        C2Pd.Gear low = lowestGear();
        if (pdActive != null && low != null && usbClient.isConnected()) {
            if (pdActive.code != low.code) usbClient.sendCommand(C2Pd.triggerCmd(low.code));
        }
        pdGen++;
        pdScanning = false;
        pdActive = null;
        pdChunks.clear();
    }

    @Override
    public void onBackPressed() {
        pdRestoreBeforeExit();
        super.onBackPressed();
    }

    /** 主界面协议卡显示“当前握手档位/功率”，而不是适配器最大能力（如 65W）。 */
    private String activeGearText(C2Frame f, float measuredVolt) {
        if (f == null) return "";
        String pps = f.ppsText == null ? "" : f.ppsText.trim();
        String cur = f.ppsCurrentText == null ? "" : f.ppsCurrentText.trim();
        String raw = pps;
        if (!cur.isEmpty()) raw = raw.isEmpty() ? cur : raw + " " + cur;
        if (raw.startsWith("---")) raw = "";
        if (!raw.isEmpty()) {
            java.util.regex.Matcher mv = java.util.regex.Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*V", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(raw);
            java.util.regex.Matcher ma = java.util.regex.Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*A", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(raw);
            java.util.ArrayList<Double> vs = new java.util.ArrayList<>();
            while (mv.find()) { try { vs.add(Double.parseDouble(mv.group(1))); } catch (Exception ignored) {} }
            double amp = -1;
            if (ma.find()) { try { amp = Double.parseDouble(ma.group(1)); } catch (Exception ignored) {} }
            if (!vs.isEmpty() && amp >= 0) {
                boolean isPps = raw.toUpperCase(Locale.US).contains("PPS");
                if (isPps && vs.size() >= 2) {
                    // 有些固件只给 PPS 范围；用实时 VBUS 反推大致协商电压（四舍五入到 0.1V）
                    double vMin = vs.get(0), vMax = vs.get(1);
                    double guess;
                    if (measuredVolt > 0.5f && measuredVolt >= vMin - 0.5 && measuredVolt <= vMax + 0.5) {
                        guess = Math.round(measuredVolt * 10.0) / 10.0;
                        if (guess < vMin) guess = vMin;
                        if (guess > vMax) guess = vMax;
                    } else {
                        guess = vMax;
                    }
                    return "PPS≈" + trimNum(guess, 1) + "V " + trimNum(amp, 2) + "A · " + trimNum(guess * amp, 0) + "W";
                }
                double vUse = vs.get(0);
                double w = vUse * amp;
                // C2 的 PPS 字段本身给的就是当前请求电压（如 PPS: 13.5V 5.00A），直接显示，不再用实测值猜
                return (isPps ? "PPS " : "") + trimNum(vUse, 1) + "V " + trimNum(amp, 2) + "A · " + trimNum(w, 0) + "W";
            }
        }
        // 非 PD 协议通常没有档位字段，退回 C2 给的最大功率摘要
        String mp = f.maxPowerText == null ? "" : f.maxPowerText.trim();
        return mp.startsWith("---") ? "" : mp;
    }

    private static String trimNum(double v, int decimals) {
        String s = String.format(Locale.US, "%." + decimals + "f", v);
        if (s.indexOf('.') >= 0) {
            while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
            if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private String protocolFaceText() {
        if ("hybrid".equals(activeSource)) {
            return (hybridProtocol == null || hybridProtocol.trim().isEmpty()) ? "---NA---" : hybridProtocol.trim();
        }
        return "---NA---";
    }

    private String maxPowerFaceText() {
        return hybridMaxPower == null ? "" : hybridMaxPower;
    }

    private void safeOfficial(float v, float i, float p, float dp, float dm, float c1, float c2, float t, long sec, int dir) {
        try {
            if (officialView == null) return;
            String proto = "hybrid".equals(activeSource) ? protocolFaceText() : (lastProtocolText == null ? "---NA---" : lastProtocolText);
            String mp = "hybrid".equals(activeSource) ? hybridGearText : lastGearText;
            if (mp == null) mp = "";
            boolean bleActive = ("ble".equals(activeSource) || "hybrid".equals(activeSource)) && deviceConnected;
            C2MonitorService.update(this, p, v, i, proto, mp);
            officialView.update(v, i, p, dp, dm, c1, c2, t, totalAh, totalWh, sec, maxCurrentSeen, maxPowerSeen, proto, mp, "", dir,
                    bleActive ? ble.getLatencyMs() : 0f,
                    bleActive ? ble.getRssi() : 0,
                    bleActive ? ble.getPacketLossPercent() : -1f,
                    recorder.getRecordCount() * (long) C2Recorder.RECORD_BYTES + 20);
        } catch (Throwable ignored) {}
    }

    private String lastProtocolText = "";
    private String lastGearText = "";
    private String hybridGearText = "";

    private void safeFaceMain(float v, float i, float p, float dp, float dm, float c1, float c2, float t, String proto, int dir) {
        try { if (faceView != null) faceView.updateMain(v, i, p, dp, dm, c1, c2, t, proto, dir); } catch (Throwable ignored) {}
    }

    private void safeFaceProto(String proto, String mp) {
        try { if (faceView != null) faceView.updateProtocol(proto, mp); } catch (Throwable ignored) {}
    }

    private void installCrashLogger() {
        final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                File dir = getExternalFilesDir(null);
                if (dir != null) {
                    File f = new File(dir, "crash.txt");
                    PrintWriter pw = new PrintWriter(new FileOutputStream(f, false));
                    pw.println("time=" + new java.util.Date());
                    e.printStackTrace(pw);
                    pw.close();
                }
            } catch (Throwable ignored) {}
            if (old != null) old.uncaughtException(t, e);
        });
    }

    private void showLastCrashIfAny() {
        try {
            File dir = getExternalFilesDir(null);
            if (dir == null) return;
            File f = new File(dir, "crash.txt");
            if (!f.exists()) f = new File(dir, "face_error.txt");
            if (!f.exists()) return;
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f));
            StringBuilder sb = new StringBuilder();
            String line; int n = 0;
            while ((line = br.readLine()) != null && n < 80) { sb.append(line).append('\n'); n++; }
            br.close();
            f.delete();
            new AlertDialog.Builder(this).setTitle("上次崩溃日志").setMessage(sb.toString()).setPositiveButton("知道了", null).show();
        } catch (Throwable ignored) {}
    }

    private void setFaceMode(int m) {
        if (faceView == null) return;
        faceView.setMode(m);
        if (officialView != null) officialView.setVisibility(m == C2FaceView.MODE_MAIN ? View.VISIBLE : View.GONE);
        if (faceView != null) faceView.setVisibility(m == C2FaceView.MODE_MAIN ? View.GONE : View.VISIBLE);
        if (faceMainBtn != null) {
            faceMainBtn.setTextColor(m == C2FaceView.MODE_MAIN ? C_GREEN : C_MUTED);
            faceMainBtn.setBackground(round(m == C2FaceView.MODE_MAIN ? Color.parseColor("#173A2E") : Color.parseColor("#1A2A44"), 10));
        }
        if (faceProtoBtn != null) {
            faceProtoBtn.setTextColor(m == C2FaceView.MODE_PROTO ? C_GREEN : C_MUTED);
            faceProtoBtn.setBackground(round(m == C2FaceView.MODE_PROTO ? Color.parseColor("#173A2E") : Color.parseColor("#1A2A44"), 10));
        }
    }

    private void acquireRecordWakeLock() {
        try {
            releaseRecordWakeLock();
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            recordWakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "C2Monitor:record");
            recordWakeLock.setReferenceCounted(false);
            recordWakeLock.acquire();
        } catch (Throwable ignored) {}
    }

    private void releaseRecordWakeLock() {
        try {
            if (recordWakeLock != null) {
                if (recordWakeLock.isHeld()) recordWakeLock.release();
                recordWakeLock = null;
            }
        } catch (Throwable ignored) {}
    }

    private void openBatteryWhitelist() {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
                    Toast.makeText(this, "已经加入电池优化白名单（忽略电池优化）", Toast.LENGTH_SHORT).show();
                    return;
                }
            }
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:" + getPackageName()));
            try {
                startActivity(i);
            } catch (Exception e) {
                startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        } catch (Exception e) {
            Toast.makeText(this, "无法打开电池优化设置，请到系统设置→电池→后台管理里手动允许本 App 无限制", Toast.LENGTH_LONG).show();
        }
    }

    private void refreshRecordButton() {
        if (recordBtn == null) return;
        if (recorder.isRecording()) {
            recordBtn.setText(settings.isAutoSave() ? "停止并保存" : "停止记录");
            recordBtn.setTextColor(C_ORANGE);
            recordBtn.setBackground(round(Color.parseColor("#3A2A17"), 10));
        } else {
            recordBtn.setText("开始记录");
            recordBtn.setTextColor(C_GREEN);
            recordBtn.setBackground(round(Color.parseColor("#173A2E"), 10));
        }
    }

    private void toggleRecording() {
        if (recorder.isRecording()) {
            stopRecording();
            return;
        }
        if (!deviceConnected) {
            Toast.makeText(this, "请先连接 C2 再开始记录", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!recorder.start()) {
            Toast.makeText(this, "无法创建记录文件", Toast.LENGTH_SHORT).show();
            return;
        }
        lastExportPath = null;
        lastExportBytes = 0;
        recordStartAt = System.currentTimeMillis();
        recordElapsedSec = 0;
        acquireRecordWakeLock();
        refreshRecordButton();
        updateRecordInfo();
        Toast.makeText(this, "开始记录：先写内部原始 C2LOG，停止/保存时导出为 " + settings.describe(), Toast.LENGTH_LONG).show();
    }

    private void stopRecording() {
        if (recordStartAt > 0) {
            recordElapsedSec = Math.max(0, (System.currentTimeMillis() - recordStartAt) / 1000);
            recordStartAt = 0;
        }
        releaseRecordWakeLock();
        recorder.stop();
        refreshRecordButton();
        if (settings.isAutoSave()) {
            exportCurrent();
        } else {
            updateRecordInfo();
            Toast.makeText(this, "已停止记录（自动保存已关）。点“保存”按当前设置导出。", Toast.LENGTH_LONG).show();
        }
    }

    /** Export current recording using the current settings. */
    private boolean exportCurrent() {
        if (recorder.getCurrentFile() == null) {
            Toast.makeText(this, "还没有记录，先点“开始记录”", Toast.LENGTH_SHORT).show();
            return false;
        }
        recorder.flushNow();
        long recs = recorder.getRecordCount();
        try {
            C2Exporter.Result r = C2Exporter.export(this, recorder.getCurrentFile(), recorder.getBaseName(),
                    settings.getFormat(), settings.getCompression());
            lastExportPath = r.displayPath;
            lastExportBytes = r.bytes;
            updateRecordInfo();
            Toast.makeText(this, "已导出 " + recs + " 帧 · " + sizeText(r.bytes) + "\n" + r.displayPath, Toast.LENGTH_LONG).show();
            return true;
        } catch (Exception | LinkageError e) {
            String m = e.getMessage();
            if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
            updateRecordInfo();
            Toast.makeText(this, "导出失败：" + m, Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private void saveRecording() {
        if (recorder.getCurrentFile() == null) {
            Toast.makeText(this, "还没有记录，先点“开始记录”", Toast.LENGTH_SHORT).show();
            return;
        }
        exportCurrent();
    }

    private String sizeText(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    private void updateRecordInfo() {
        if (tvRecord == null) return;
        String freq = "界面刷新 " + freqLabel() + "（BLE 仍逐帧接收）";
        String plan = settings.describe();
        if (recorder.isRecording()) {
            tvRecord.setText(String.format(Locale.US, "● 正在记录 %s.c2log（内部原始）· %d 帧 · %s\n导出设置：%s",
                    recorder.getBaseName(), recorder.getRecordCount(), sizeText(recorder.getCurrentSize()), plan));
            tvRecord.setTextColor(C_GREEN);
        } else if (recorder.getCurrentFile() != null) {
            if (lastExportPath != null) {
                tvRecord.setText(String.format(Locale.US, "已导出 · %s · %d 帧 · %s\n当前设置：%s",
                        lastExportPath, recorder.getRecordCount(), sizeText(lastExportBytes), plan));
            } else {
                tvRecord.setText(String.format(Locale.US, "已停止，未导出 · %d 帧 · 点“保存”按 %s 导出",
                        recorder.getRecordCount(), plan));
            }
            tvRecord.setTextColor(C_MUTED);
        } else {
            tvRecord.setText("未记录 · " + freq + "\n导出设置：" + plan);
            tvRecord.setTextColor(Color.parseColor("#7E93B0"));
        }
    }

    // ---------- 设置对话框 ----------

    private RadioButton makeRadio(String text, int id) {
        RadioButton r = new RadioButton(this);
        r.setId(id);
        r.setText(text);
        r.setTextSize(sp(15));
        r.setTextColor(C_TEXT);
        r.setPadding(0, dp(4), 0, dp(4));
        return r;
    }

    private TextView makeSectionLabel(String text) {
        TextView t = tv(text, 12, C_MUTED, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        lp.bottomMargin = dp(4);
        t.setLayoutParams(lp);
        return t;
    }

    private void showSettingsDialog() {
        final String[] fmt = {settings.getFormat()};
        final String[] comp = {settings.getCompression()};
        final boolean[] auto = {settings.isAutoSave()};

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(C_CARD, 16));
        box.setPadding(dp(20), dp(18), dp(20), dp(16));

        TextView title = tv("记录设置", 19, C_TEXT, true);
        box.addView(title);

        box.addView(makeSectionLabel("保存格式（导出时生效）"));
        final RadioGroup fmtGroup = new RadioGroup(this);
        fmtGroup.setOrientation(RadioGroup.VERTICAL);
        final int[] fmtIds = new int[C2Settings.FORMAT_KEYS.length];
        for (int i = 0; i < fmtIds.length; i++) {
            fmtIds[i] = View.generateViewId();
            RadioButton rb = makeRadio(C2Settings.FORMAT_LABELS[i], fmtIds[i]);
            fmtGroup.addView(rb);
            if (C2Settings.FORMAT_KEYS[i].equals(fmt[0])) fmtGroup.check(fmtIds[i]);
        }
        box.addView(fmtGroup);

        box.addView(makeSectionLabel("压缩方式"));
        final RadioGroup compGroup = new RadioGroup(this);
        compGroup.setOrientation(RadioGroup.VERTICAL);
        final int[] compIds = new int[C2Settings.COMP_KEYS.length];
        for (int i = 0; i < compIds.length; i++) {
            compIds[i] = View.generateViewId();
            RadioButton rb = makeRadio(C2Settings.COMP_LABELS[i], compIds[i]);
            compGroup.addView(rb);
            if (C2Settings.COMP_KEYS[i].equals(comp[0])) compGroup.check(compIds[i]);
        }
        box.addView(compGroup);

        box.addView(makeSectionLabel("自动保存"));
        final CheckBox autoBox = new CheckBox(this);
        autoBox.setText("停止记录 / 断开连接时，自动按以上设置导出到 下载/C2Monitor");
        autoBox.setTextSize(sp(14));
        autoBox.setTextColor(C_TEXT);
        autoBox.setChecked(auto[0]);
        autoBox.setPadding(0, dp(4), 0, dp(4));
        box.addView(autoBox);

        box.addView(makeSectionLabel("显示与读数"));
        final Button debToggle = button("", Color.parseColor("#1A2A44"), C_CYAN);
        Runnable updDeb = () -> debToggle.setText("防抖平均：" + (debounceOn ? "开（10 点平均）" : "关（原始值）") + "（点击切换）");
        updDeb.run();
        debToggle.setOnClickListener(v -> {
            debounceOn = !debounceOn;
            settings.setDebounce(debounceOn);
            resetUsbBlock();
            updateDebounceButton();
            updDeb.run();
        });
        box.addView(debToggle, new LinearLayout.LayoutParams(-1, -2));

        final Button refreshCycle = button("界面刷新：" + freqLabel() + "（点击切换）", Color.parseColor("#1A2A44"), C_CYAN);
        refreshCycle.setOnClickListener(v -> {
            cycleRefreshRate();
            refreshCycle.setText("界面刷新：" + freqLabel() + "（点击切换）");
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = dp(8);
        box.addView(refreshCycle, rlp);

        Button alarmSet = button(settings.isAlarmEnabled() ? "阈值告警：已开启（" + alarmSummary() + "）（点击设置）" : "阈值告警：未开启（点击设置）", Color.parseColor("#1A2A44"), C_CYAN);
        alarmSet.setOnClickListener(v -> {
            showAlarmDialog();
            alarmSet.post(() -> alarmSet.setText(settings.isAlarmEnabled() ? "阈值告警：已开启（" + alarmSummary() + "）（点击设置）" : "阈值告警：未开启（点击设置）"));
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.topMargin = dp(8);
        box.addView(alarmSet, alp);

        box.addView(makeSectionLabel("后台保活"));
        Button whitelist = button("电池优化白名单（忽略电池优化）", Color.parseColor("#1A2A44"), C_CYAN);
        whitelist.setOnClickListener(v -> openBatteryWhitelist());
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, -2);
        wlp.topMargin = dp(4);
        box.addView(whitelist, wlp);
        TextView wakeNote = tv("开始记录时自动持有 CPU 唤醒锁，停止记录立即释放；并在后台保活通知里显示实时数据。", 11, Color.parseColor("#7E93B0"), false);
        LinearLayout.LayoutParams wnlp = new LinearLayout.LayoutParams(-1, -2);
        wnlp.topMargin = dp(6);
        box.addView(wakeNote, wnlp);

        final TextView preview = tv("", 12, C_CYAN, false);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);
        plp.topMargin = dp(14);
        box.addView(preview, plp);

        TextView note = tv("记录时始终先写内部二进制原始文件，停止或点“保存”时再转换/压缩导出；CSV 体积最大，TAR.GZ 通常比 ZIP 略小。", 11, Color.parseColor("#7E93B0"), false);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.topMargin = dp(8);
        box.addView(note, nlp);

        Runnable updatePreview = () -> {
            String base = recorder.getCurrentFile() != null && recorder.isRecording()
                    ? recorder.getBaseName()
                    : "c2_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            preview.setText("导出文件名示例：" + C2ExportCore.exportName(base, fmt[0], comp[0]));
        };
        fmtGroup.setOnCheckedChangeListener((group, checkedId) -> {
            for (int i = 0; i < fmtIds.length; i++) if (fmtIds[i] == checkedId) fmt[0] = C2Settings.FORMAT_KEYS[i];
            updatePreview.run();
        });
        compGroup.setOnCheckedChangeListener((group, checkedId) -> {
            for (int i = 0; i < compIds.length; i++) if (compIds[i] == checkedId) comp[0] = C2Settings.COMP_KEYS[i];
            updatePreview.run();
        });
        updatePreview.run();

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);

        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        b.setView(scroll);
        b.setPositiveButton("保存设置", (dialog, which) -> {
            auto[0] = autoBox.isChecked();
            settings.setFormat(fmt[0]);
            settings.setCompression(comp[0]);
            settings.setAutoSave(auto[0]);
            refreshRecordButton();
            updateRecordInfo();
            Toast.makeText(this, "设置已保存：" + settings.describe(), Toast.LENGTH_LONG).show();
        });
        b.setNegativeButton("取消", null);
        AlertDialog dialog = b.create();
        Window w = dialog.getWindow();
        if (w != null) w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(C_CYAN);
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setTextColor(C_MUTED);
    }

    private void updateAlarmViews() {
        boolean on = settings.isAlarmEnabled();
        if (alarmBtn != null) alarmBtn.setText(on ? "阈值告警：已开启（" + alarmSummary() + "）" : "阈值告警：未开启（点击设置）");
        if (!on) {
            alarmLatched = false;
            if (tvAlarm != null) {
                tvAlarm.setText("告警：未开启");
                tvAlarm.setTextColor(C_MUTED);
            }
        } else if (!alarmLatched && tvAlarm != null) {
            tvAlarm.setText("告警：已布防 · " + alarmSummary() + (settings.isAlarmAutoStop() ? " · 触发自动停止并保存" : ""));
            tvAlarm.setTextColor(C_CYAN);
        }
    }

    private String alarmSummary() {
        StringBuilder b = new StringBuilder();
        if (settings.getOverVoltage() > 0) b.append("过压>").append(trimNum(settings.getOverVoltage())).append("V ");
        if (settings.getUnderVoltage() > 0) b.append("欠压<").append(trimNum(settings.getUnderVoltage())).append("V ");
        if (settings.getOverCurrent() > 0) b.append("过流>").append(trimNum(settings.getOverCurrent())).append("A ");
        if (settings.getOverPower() > 0) b.append("过功率>").append(trimNum(settings.getOverPower())).append("W ");
        if (settings.getOverTemp() > 0) b.append("过温>").append(trimNum(settings.getOverTemp())).append("℃");
        return b.toString().trim();
    }

    private static String trimNum(float f) {
        if (Math.abs(f - Math.round(f)) < 0.0001f) return String.valueOf(Math.round(f));
        return String.format(Locale.US, "%.3f", f).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private void checkAlarms(float v, float i, float p, int temp) {
        if (!settings.isAlarmEnabled() || alarmLatched) return;
        String hit = null;
        float overV = settings.getOverVoltage();
        float underV = settings.getUnderVoltage();
        float overI = settings.getOverCurrent();
        float overP = settings.getOverPower();
        float overT = settings.getOverTemp();
        if (overV > 0 && v > overV) hit = "过压 " + String.format(Locale.US, "%.3fV > %.3fV", v, overV);
        else if (underV > 0 && v > 0.1f && v < underV) hit = "欠压 " + String.format(Locale.US, "%.3fV < %.3fV", v, underV);
        else if (overI > 0 && Math.abs(i) > overI) hit = "过流 " + String.format(Locale.US, "%.3fA > %.3fA", i, overI);
        else if (overP > 0 && Math.abs(p) > overP) hit = "过功率 " + String.format(Locale.US, "%.3fW > %.3fW", p, overP);
        else if (overT > 0 && temp > 0 && temp > overT) hit = "过温 " + temp + "℃ > " + trimNum(overT) + "℃";
        if (hit == null) return;

        alarmLatched = true;
        String msg = "告警触发：" + hit;
        if (tvAlarm != null) {
            tvAlarm.setText("⚠ " + msg + (settings.isAlarmAutoStop() ? " · 自动停止记录" : ""));
            tvAlarm.setTextColor(C_RED);
        }
        if (tvLog != null) tvLog.setText("[" + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "] " + msg);
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        if (settings.isAlarmAutoStop() && recorder.isRecording()) {
            stopRecording();
        }
    }

    private EditText alarmEdit(LinearLayout parent, String hint, float value, String unit) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(sp(14));
        e.setTextColor(C_TEXT);
        e.setHintTextColor(Color.parseColor("#6E819B"));
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setSingleLine(true);
        if (value > 0) e.setText(trimNum(value));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(e, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView u = tv(unit, 13, C_MUTED, false);
        row.addView(u);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        parent.addView(row, lp);
        return e;
    }

    private void showAlarmDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(4));
        TextView tip = tv("填 0 或留空表示不启用该项；数值为空时按 0 处理。", 12, C_MUTED, false);
        box.addView(tip);
        EditText eOverV = alarmEdit(box, "过压阈值，例如 21.0（0=关）", settings.getOverVoltage(), "V");
        EditText eUnderV = alarmEdit(box, "欠压阈值，例如 18.0（0=关）", settings.getUnderVoltage(), "V");
        EditText eOverI = alarmEdit(box, "过流阈值，例如 3.5（0=关）", settings.getOverCurrent(), "A");
        EditText eOverP = alarmEdit(box, "过功率阈值，例如 65（0=关）", settings.getOverPower(), "W");
        EditText eOverT = alarmEdit(box, "过温阈值，例如 45（0=关，仅混合/蓝牙）", settings.getOverTemp(), "℃");
        CheckBox autoBox = new CheckBox(this);
        autoBox.setText("触发后自动停止记录并保存");
        autoBox.setTextColor(C_TEXT);
        autoBox.setTextSize(sp(14));
        autoBox.setChecked(settings.isAlarmAutoStop());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        box.addView(autoBox, lp);

        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        b.setTitle("阈值告警");
        b.setView(box);
        b.setPositiveButton("保存", (dialog, which) -> {
            settings.setAlarms(parseFloat(eOverV), parseFloat(eUnderV), parseFloat(eOverI),
                    parseFloat(eOverP), parseFloat(eOverT), autoBox.isChecked());
            alarmLatched = false;
            updateAlarmViews();
            Toast.makeText(this, settings.isAlarmEnabled() ? "告警已开启：" + alarmSummary() : "告警已关闭", Toast.LENGTH_LONG).show();
        });
        b.setNeutralButton("全部关闭", (dialog, which) -> {
            settings.setAlarms(0, 0, 0, 0, 0, autoBox.isChecked());
            alarmLatched = false;
            updateAlarmViews();
            Toast.makeText(this, "告警已关闭", Toast.LENGTH_SHORT).show();
        });
        b.setNegativeButton("取消", null);
        AlertDialog dialog = b.create();
        Window w = dialog.getWindow();
        if (w != null) w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(C_CYAN);
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setTextColor(C_ORANGE);
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setTextColor(C_MUTED);
    }

    private static float parseFloat(EditText e) {
        try {
            String s = e.getText().toString().trim();
            if (s.isEmpty()) return 0f;
            float f = Float.parseFloat(s);
            return Float.isNaN(f) || f < 0 ? 0f : f;
        } catch (Exception ignored) {
            return 0f;
        }
    }

    private void resetStats() {
        totalAh = 0;
        totalWh = 0;
        maxCurrentSeen = 0f;
        maxPowerSeen = 0f;
        firstFrameAt = 0;
        frameCount = 0;
        lastUiRefresh = 0;
        lastRecordInfoAt = 0;
        alarmLatched = false;
        waveform.clear();
        updateAlarmViews();
        updateRecordInfo();
    }

    @Override
    public void onProtocolNote(String note) {
        if ("usb".equals(activeSource)) return;
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        notes.add("[" + ts + "] " + note);
        while (notes.size() > 5) notes.remove(0);
        StringBuilder sb = new StringBuilder();
        for (String s : notes) sb.append(s).append('\n');
        tvLog.setText(sb.toString().trim());
    }

    @Override
    public void onDisconnected() {
        if ("usb".equals(activeSource)) return;
        if ("hybrid".equals(activeSource)) {
            hybridBleReady = false;
            hybridBleConnecting = false;
            clearHybridBleFields();
            refreshHybridStatus("蓝牙已断开，仅 USB 继续（协议/温度不可用）");
            return;
        }
        deviceConnected = false;
        if (ble.willReconnect()) {
            // 自动重连中：保持前台保活服务和当前记录，不主动停
            return;
        }
        C2MonitorService.stop(this);
        if (recorder.isRecording()) {
            stopRecording();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Keep recording alive in the same process; flush buffered frames to disk.
        // Explicit stop/save is done by the button or onDestroy.
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        C2MonitorService.stop(this);
        ui.removeCallbacks(detectIdle);
        releaseRecordWakeLock();
        if (recorder.isRecording()) {
            recorder.stop();
            if (settings.isAutoSave()) {
                try {
                    C2Exporter.export(this, recorder.getCurrentFile(), recorder.getBaseName(),
                            settings.getFormat(), settings.getCompression());
                } catch (Exception | LinkageError ignored) {}
            }
        }
        ble.disconnect();
        usbClient.release();
    }
}