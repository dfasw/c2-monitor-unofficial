# C2 电流表非官方手机上位机（C2Monitor）

纯 Java、无第三方依赖的安卓 App，为正点原子 **C2 / C2 Std** USB 电流表提供手机端上位机功能：USB、BLE、USB+BLE 混合实时监测，协议/档位解析，PD 固定档触发，长时间记录与导出。

> **非官方声明**
> 本项目为个人学习与协议研究用途，**非正点原子官方发布**，与正点原子无任何关联。仓库不含官方固件、官方源码或官方图片素材；“C2 / ALIENTEK”等名称仅用于说明兼容设备。协议信息来自本人抓包、真机实测与公开资料整理，可能与不同固件版本存在差异。使用本软件（尤其 PD 触发功能）产生的一切后果由使用者自行承担。

## 功能

- **三种连接方式**
  - BLE：FFF1 通知 + 轮询，读取协议、电压、电流、D+/D-/CC1/CC2、方向、温度。
  - USB：Bulk 实时流，50 包/秒（每包 1 个样本，50 SPS），读数快而稳。
  - **USB + 蓝牙混合**：USB 负责电压/电流/功率/容量/能量，BLE 负责协议、档位、温度、方向，两边合成为一套数据。
- **实时显示**：仿官方风格主界面（VBUS / 电流 / 功率 / Ah / Wh / TIME / 协议卡），协议卡内嵌最近 20 秒功率小曲线，点击弹出详细波形（电压、电流、功率三路）。
- **协议页**：PD / QC / BC / PE / UFCS 等协议块显示与高亮；查看 PD 详细档位（Fixed / PPS）。
- **PD 固定档触发（诱骗）**：读取充电头 PD 能力，选择固定档触发并自动用实测电压验档；失败尝试恢复 5V。仅支持 PD 固定档，不支持 PPS/AVS 连续调压。
- **USB 协议检测**：调用 C2 的协议检测命令逐项测试并列出结果（约 1 分钟）。
- **记录与导出**
  - 记录时边收边写内部 `C2LOG` 原始二进制，停止/断开时自动导出。
  - 导出格式：`C2LOG` / `CSV`，可选不压缩、`ZIP`、`TAR.GZ`；可选自动保存。
  - 蓝牙连接页可查询已保存的 C2LOG，查看保存时间、记录时长、帧数、大小，并导出或删除。
  - 2 小时 USB 记录约 7.5 MB 原始文件。
- **长时间运行**：前台保活服务（通知栏显示功率/电压/电流/协议档位）、`PARTIAL_WAKE_LOCK`、电池优化白名单入口、蓝牙自动重连（最多 20 次，逐次拉长间隔）。
- **其他**：阈值告警（过压/欠压/过流/过功率/过温，可自动停止并保存）、防抖平均（10 点）开关、界面刷新率切换、崩溃日志。

## 目录结构

```
AndroidManifest.xml
src/com/c2monitor/
  MainActivity.java      界面、连接、采样、记录、设置、导出流程
  C2BleClient.java       BLE 扫描/连接/MTU/订阅/注册/轮询/自动重连/统计
  C2UsbClient.java       USB Host Bulk 收发与测量流
  C2UsbProtocol.java     USB 帧封装/校验/命令
  C2Frame.java           实时帧模型与解码结果
  C2Pd.java              PD 能力解析、档位映射与触发命令
  C2Recorder.java        C2LOG v2 写入、文件列表、时长统计
  C2ExportCore.java      流式导出：C2LOG / CSV / ZIP / TAR.GZ
  C2Exporter.java        Android 侧落盘到 Download/C2Monitor
  C2Settings.java        设置持久化
  C2OfficialView.java    仿官方主界面自绘 View（含功率小曲线）
  C2FaceView.java        协议测试页自绘 View
  WaveformView.java      详细波形 View（20 秒滚动）
  C2StatsView.java       统计柱状 View
  C2MonitorService.java  前台保活服务与通知
res/                     图标、主题、USB 设备过滤
tools/parse_c2log.py     桌面端 C2LOG 解析/转 CSV 脚本
```

## 原理

### 1. BLE 协议

- 服务 `0xFFF0`；`FFF1` = NOTIFY + WRITE NO RESPONSE（命令与数据）；`FFF2` = 设备名；`FFF3` = WRITE。
- 连接后请求 MTU 517，否则较长的实时帧会被截断。
- 帧校验：`sum(所有字节) & 0xFF == 0`。
- 注册：写 `AF FF FF 00 00 53`，设备应答 `DF FF FF 00 03 0A 03 42 D1`。
- 实时轮询：写 `AF 0A 03 04 00 40`，采样档位 20 时每 200 ms 一次（每帧 10 个样本 × 20 ms = 200 ms，50 SPS；档位不是 20 时 500 ms 一帧）。
- 实时帧：`DF 0A 03 04 C7 <199 字节 payload> <checksum>`，共 205 字节。

payload 偏移（从 payload 第 0 字节起）：

| 偏移 | 长度 | 含义 |
|---|---|---|
| 0–9 | 10 | 协议字符串 |
| 10–17 | 8 | 最大功率文本 |
| 18–25 | 8 | SRC 文本 |
| 26–33 | 8 | POS 文本 |
| 34–43 | 10 | PPS 电压文本 |
| 44–55 | 12 | PPS 电流文本 |
| 56 | 1 | 采样率档位（20 → 200 ms；否则 500 ms） |
| 57–86 | 30 | 10 × 24-bit 小端电压 ÷ 100000 |
| 87–116 | 30 | 10 × 24-bit 小端电流 ÷ 100000 |
| 117–136 | 20 | 10 × 16-bit 小端 D+ ÷ 1000 |
| 137–156 | 20 | 10 × 16-bit 小端 D− ÷ 1000 |
| 157–176 | 20 | 10 × 16-bit 小端 CC1 ÷ 1000 |
| 177–196 | 20 | 10 × 16-bit 小端 CC2 ÷ 1000 |
| 197 | 1 | 电流方向（0 = C2R →，1 = C2L ←） |
| 198 | 1 | 温度（℃） |

> PPS 档位直接由 C2 在文本字段上报当前请求电压（例如 `PPS: 13.5V 5.00A`），不是用 VBUS 反推。

### 2. USB（PC-USB In）协议

- VID `0x2E88`，PID `0xC2C2`，厂商自定义类；Bulk OUT `0x01`，Bulk IN `0x82`，包长 64 字节。
- 帧格式：`EE <cmd> <len> <data...> <checksum> FF`，不足 64 字节补 0；`checksum = (0x100 - sum(EE..data)) & 0xFF`。
- 常用命令：
  - 设备信息：`EE 01 02 00 00 0F FF`
  - 开始测量流：`EE 04 02 01 00 0B FF`
- 测量包：`EE 04 39` + 57 字节数据，50 包/秒，每包 1 个采样点（50 SPS）。
  - VBUS：数据偏移 0–2，uint24 小端 ÷ 100000 V
  - 电流：数据偏移 12–14，int24 小端 ÷ 100000 A
  - D+ / D− / CC1 / CC2：数据偏移 24–25 / 32–33 / 40–41 / 48–49，uint16 小端 mV
  - USB 数据包不含协议与温度；这些信息在混合模式下由 BLE 提供。

### 3. 混合模式

- 同时打开 USB 测量流与 BLE 轮询。
- 电压/电流/功率/Ah/Wh/波形来自 USB（50 样本/秒）；每 10 个包合成一个 10 样本帧（约 5 帧/秒）写入记录。
- 协议、PPS、温度、方向来自 BLE 实时帧（约 5 帧/秒）。
- 写记录时只按 USB 每 10 包合成的 10 样本帧写入，并把当前最新 BLE 协议/温度/方向合并进该帧，避免重复积分；蓝牙断开自动重连期间保持记录与保活服务。
- 前提：C2 固件允许 USB HID 与 BLE 同时在线。

### 4. PD 档位与固定档触发

- 打开 PD 抓包：`EE 0C 01 00`；关闭：`EE 0C 00 00`。
- 查询档位：`EE 05 01 00 00 00 00 00`；回复命令字 `EE 05 16`。
- 触发固定档：`EE 05 02 00 <档位编号> 00 00 01`。
- 流程：打开抓包 → 重新协商并收集 `EE 0D 3B` 的 CC 采样帧 → 解码 PD Source_Capabilities → 对应固定档编号 → 发送触发命令 → 用实测电压核对。
- 固件 V2.5.4 修复说明提到“修复通过上位机触发协议的一些问题”；旧固件可能读取正常但拿不到档位编号。仅在输出端空载或能承受目标电压时测试。

### 5. 协议检测

- 发送官方上位机同款命令 `EE 06 04 01 00 00 00 07 FF`。
- C2 逐项返回 `EE 06 3A <序号> <01/00> <文本>`，App 实时显示 ✓/✗，结束时恢复测量流。
- 检测过程中 C2 会主动与充电头握手、切换电压，可能中断当前充电；建议只接充电头测试。

### 6. 采样、防抖与积分

- BLE 每帧带 10 个样本（5 帧/秒 = 50 样本/秒）；USB 50 包/秒、每包 1 个样本（50 样本/秒），每 10 包合成一帧 10 样本记录（5 帧/秒）。
- **防抖开启**：显示与积分使用每帧 10 个样本的平均值；USB 每 10 个样本成一组（约 50 ms）。
- **防抖关闭**：显示原始瞬时值，但仍按每 10 个样本（约 50 ms）刷新一次界面，积分按真实时间间隔进行。
- 曲线不画原始高频点：USB 每 10 包算一个平均值入曲线（约 5 点/秒、200 ms 一个点），BLE 每帧一个点（5 点/秒）；波形固定显示最近 20 秒。
- Ah / Wh 用每帧平均值 × 实际帧时长累加，避免把采样率算错造成容量放大。

### 7. C2LOG 记录格式（v2）

- 文件头 20 字节：`C2LOG001` + int32 版本(2) + int64 创建时间(ms)。
- 每条记录固定 **208 字节**：
  - int64 时间戳(ms)
  - 采样率档位 1B、方向 1B、温度 1B、采样周期 1B
  - 10 × 24-bit 电压、10 × 24-bit 电流
  - 4 组 × 10 × 16-bit（D+、D−、CC1、CC2）
  - 协议 10B、最大功率 8B、SRC 8B、POS 8B、PPS 10B、PPS 电流 12B
- 记录过程使用 `BufferedOutputStream` 顺序写入，每 8 帧 flush；停止或断开时流式转换为 CSV/压缩包，内存占用低。
- 5 帧/秒 × 208 字节 → 约 **1.04 KB/秒、3.7 MB/小时**；2 小时记录约 7.5 MB。
- v1 记录为 152 字节，导出器与 `tools/parse_c2log.py` 仍兼容读取。

### 8. CSV 导出列

`样本索引, 秒数(s), 电流(A), 电压(V), 功率(W), D+(V), D-(V), C1(V), C2(V), 电阻(R), 能量(Wh), 容量(Ah), 帧平均电流(A), 帧平均电压(V), 帧平均功率(W), 时间戳(ms), 温度(℃), 协议, 协议详情`

UTF-8 带 BOM，可直接用 Excel 打开；前 11 列与官方 App 导出一致，后续列为本项目附加。

### 9. 后台保活与自动重连

- 前台服务 `C2MonitorService`（`connectedDevice` 类型）常驻通知显示实时功率/电压/电流与协议档位。
- 开始记录时持有 `PARTIAL_WAKE_LOCK`，停止记录释放；建议同时把 App 加入电池优化白名单。
- BLE 非手动断开后自动重连：首次等待 1.2 秒，之后逐步拉长到最多 5 秒，最多 20 次；重连期间保持记录与保活，成功后重新请求 MTU → 订阅 FFF1 → 注册 → 轮询。手动返回设备列表或退出时取消重连。

## 构建

环境：JDK 17、Android SDK Platform 35、Build-Tools 35。无任何第三方依赖。

```bash
export JAVA_HOME=/path/to/jdk17
SDK=/path/to/android-sdk
BT=$SDK/build-tools/35.0.0
AJ=$SDK/platforms/android-35/android.jar
mkdir -p build/classes build/dex

$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I "$AJ" --manifest AndroidManifest.xml \
  --java build/gen --min-sdk-version 23 --target-sdk-version 35 \
  --version-code 47 --version-name 1.46 build/res.zip

"$JAVA_HOME/bin/javac" -source 8 -target 8 -classpath "$AJ:build/gen" \
  -d build/classes $(find src build/gen -name '*.java')

$BT/d8 --lib "$AJ" --min-api 23 --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q -j ../base.apk classes.dex)
$BT/zipalign -f 4 build/base.apk build/aligned.apk

# 自行生成签名（不要复用任何人的私有 keystore）
keytool -genkeypair -keystore release.keystore -alias c2 -keyalg RSA -keysize 2048 -validity 10000
$BT/apksigner sign --ks release.keystore --out C2Monitor.apk build/aligned.apk
```

安装后首次打开需授予蓝牙/附近设备、定位权限并打开系统定位开关；Android 13+ 还需允许通知权限才能看到保活通知。

## 使用提示

1. 先点“USB 数据线连接”或“USB+蓝牙 混合”，确认读数正常再开始记录。
2. 长时间记录前先短测 1 分钟，确认自动导出文件可打开；记录时建议插电、开启电池优化白名单，别手动划掉 App。
3. 蓝牙连接页的 **C2LOG 文件查询** 可查看历史原始记录、时长、帧数并导出/删除。
4. PD 固定档触发有风险，务必先确认负载能承受目标电压；不要在未知设备上随意触发 20V/28V。

## 已知限制

- USB 数据本身不带协议/温度，只有 BLE 或混合模式才有。
- PD 触发只支持固定档，不支持 PPS/AVS 连续调压，也不支持 QC/SCP/UFCS 等私有协议触发。
- 温度是 C2 表自身读数，不是电池表面温度。
- 官方固件版本不同，协议字段或触发行为可能有差异。

## License

MIT，见 [LICENSE](LICENSE)。
