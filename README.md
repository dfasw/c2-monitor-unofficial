# C2 电流表非官方手机上位机（C2Monitor）

纯 Java、无第三方依赖的安卓 App，为正点原子 **C2 / C2 Std** USB 电流表提供手机端上位机功能：USB、BLE、USB+BLE 混合实时监测，协议与档位解析，PD 固定档触发，长时间记录与导出。

> **非官方声明**
> 本项目为个人学习与协议研究用途，**非正点原子官方发布**，与正点原子无任何关联。仓库不含官方固件、官方源码或官方图片素材；“C2 / ALIENTEK”等名称仅用于说明兼容设备。协议信息来自本人抓包、真机实测与公开资料整理，可能与不同固件版本存在差异。使用本软件（尤其 PD 触发功能）产生的一切后果由使用者自行承担。

> **AI 生成说明**
> 本项目由 AI 生成，本人只提供 AI 的引导和协议拆分。

## 功能

- **三种连接方式**
  - BLE：通过通知接收实时数据并向设备轮询，读取协议、电压、电流、D+/D-/CC1/CC2、方向、温度。
  - USB：通过批量端点接收实时测量流，50 包/秒（每包 1 个样本，50 SPS），读数快而稳。
  - **USB + 蓝牙混合**：USB 负责电压/电流/功率/容量/能量，BLE 负责协议、档位、温度、方向，两边合成为一套数据。
- **实时显示**：主界面显示 VBUS / 电流 / 功率 / Ah / Wh / TIME / 协议信息，内嵌最近 20 秒功率小曲线，点击弹出详细波形（电压、电流、功率三路）。
- **界面适配**：适配全面屏与刘海屏安全区，内容不会与状态栏、导航栏重叠；小屏幕设备按比例缩放界面，按钮、卡片、波形和文字保持可读。
- **协议页**：PD / QC / BC / PE / UFCS 等协议块显示与高亮；查看 PD 详细档位（Fixed / PPS）。
- **PD 固定档触发（诱骗）**：读取充电头 PD 能力，选择固定档触发并自动用实测电压验档；失败尝试恢复 5V。仅支持 PD 固定档，不支持 PPS/AVS 连续调压。
- **USB 协议检测**：调用 C2 的协议检测流程逐项测试并列出结果（约 1 分钟）。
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
  C2BleClient.java       BLE 扫描/连接/MTU/订阅/轮询/自动重连/统计
  C2UsbClient.java       USB Host Bulk 收发与测量流
  C2UsbProtocol.java     USB 帧封装与校验
  C2Frame.java           实时帧模型与解码结果
  C2Pd.java              PD 能力解析、档位映射与触发流程
  C2Recorder.java        C2LOG v2 写入、文件列表、时长统计
  C2ExportCore.java      流式导出：C2LOG / CSV / ZIP / TAR.GZ
  C2Exporter.java        Android 侧落盘到 Download/C2Monitor
  C2Settings.java        设置持久化
  C2OfficialView.java    主监测界面自绘 View（含功率小曲线）
  C2FaceView.java        协议测试页自绘 View
  WaveformView.java      详细波形 View（20 秒滚动）
  C2StatsView.java       统计柱状 View
  C2MonitorService.java  前台保活服务与通知
res/                     图标、主题、USB 设备过滤
tools/parse_c2log.py     桌面端 C2LOG 解析/转 CSV 脚本
```

## 基本原理

本项目只按“怎么工作”做概念性说明，不展开设备私有协议的指令字节、寄存器地址和完整帧格式。相关设备适配代码用于个人学习与研究。

### 1. 通信基础

- **BLE**：App 通过 Android GATT 连接 C2，订阅设备的数据通知，并定时向设备发送轮询请求。连接时协商更大的 MTU，保证较长的实时数据帧可以完整接收。
- **USB**：App 通过 Android USB Host 打开 C2 的厂商自定义批量端点，接收设备持续推送的测量数据包。
- **数据校验与解析**：实时帧带校验字段，App 校验通过后再解析出电压、电流、功率、D+/D-/CC1/CC2、温度、方向和协议文本。
- **能力差异**：USB 数据流实时性好，但不包含协议和温度；BLE 数据包含协议和温度，但高频测量流的节拍与 USB 不同。

### 2. 三种连接模式

- **BLE 模式**：所有数据都从 BLE 通知中获取，约 50 样本/秒。
- **USB 模式**：从 USB 批量端点接收电压、电流等测量数据，适合长时间稳定记录。
- **混合模式**：USB 提供电压/电流/功率/容量/能量，BLE 提供协议/档位/温度/方向。App 将两路数据按时间合并；写记录时只按 USB 数据积分，避免重复累计。蓝牙短暂断开并自动重连期间，记录和保活继续进行。

### 3. 协议与 PD 档位

- App 解析设备上报的协议名称、协议参数、PD 档位信息、PPS 电压电流信息等，并在界面中高亮显示识别到的协议。
- PD 档位来自设备在协商后收集到的能力广播：App 将其解码为固定电压档和 PPS 可调范围，再映射为界面中的档位列表。
- 固定档触发的大致流程：请求设备重新参与 PD 协商并收集能力信息 → 选择目标固定档 → 让设备向充电头请求该档位 → 用实测 VBUS 核对是否成功；失败时尝试恢复 5V。
- 触发功能仅针对 PD 固定档，不支持 PPS/AVS 连续调压，也不支持 QC/SCP/UFCS 等协议触发。测试前必须确认负载能承受目标电压。

### 4. 协议检测

- App 请求 C2 进入协议检测流程，设备逐项与充电头握手并返回结果，App 实时显示每项是否支持，结束后恢复测量流。
- 检测过程中 C2 会主动与充电头握手、切换电压，可能中断当前充电；建议只接充电头测试。

### 5. 采样、防抖与积分

- 采样率约 50 样本/秒（20 ms 一个样本）。
- **防抖开启**：显示与积分使用每帧 10 个样本的平均值，约每 50 ms 更新一次。
- **防抖关闭**：显示原始瞬时值，但仍按约 50 ms 节流刷新界面，积分按真实时间间隔进行。
- 曲线不直接画所有原始点：按固定间隔取平均值入曲线（约 5 点/秒），波形固定显示最近 20 秒。
- Ah / Wh 用每帧平均值 × 实际帧时长累加，避免采样节拍误差造成容量放大。

### 6. 记录与导出

- `C2LOG` 是 App 自定义的二进制记录格式（当前为 v2）：文件头包含格式标识、版本和创建时间；之后是固定长度的记录，每条记录包含时间戳、采样率/方向/温度、多个电压电流采样点、D+/D-/CC1/CC2、协议文本等信息。
- 记录使用缓冲流顺序写入，内存占用低；停止记录或断开连接时再做流式导出，不会把整个文件一次性读入内存。
- 导出 CSV 为 UTF-8 带 BOM，可直接用 Excel 打开。列包括：样本索引、秒数、电流、电压、功率、D+/D-/C1/C2 电压、电阻、能量、容量、帧平均电流/电压/功率、时间戳、温度、协议、协议详情。
- 约 5 帧/秒 × 单帧固定长度，原始记录约 1.04 KB/秒、3.7 MB/小时，2 小时约 7.5 MB。
- 旧版 v1 记录仍可被导出器和 `tools/parse_c2log.py` 兼容读取。

### 7. 后台保活与自动重连

- 使用前台服务常驻通知，显示实时功率/电压/电流与协议档位。
- 开始记录时持有 `PARTIAL_WAKE_LOCK`，停止记录后释放；建议同时把 App 加入电池优化白名单。
- BLE 非手动断开后自动重连：首次等待约 1.2 秒，之后逐步拉长到最多 5 秒，最多 20 次；重连期间保持记录与保活，成功后重新协商 MTU、订阅通知、轮询并恢复数据。
- 手动返回设备列表或退出时取消自动重连。

## 参考与借鉴

- **Techtest TTS（Techtest Test Software）**：Techtest.org 开发的 USB 测试仪网页工具，其公开的 JavaScript 实现包含正点原子 C2 的 USB 通信、PD 档位读取和协议检测流程。本项目在 USB 控制流程和协议检测思路上有借鉴。
  - 工具页面：https://techtest.org/tools/TTS.html
  - 说明文章：https://techtest.org/tts-meine-eigene-software-fuer-usb-tester-elektronische-lasten-und-netzteile-kostenlos-laeuft-im-browser/
  - 说明：TTS 目前没有官方 GitHub 仓库，其作者将该工具作为免费网页软件发布；本项目只参考公开的协议流程，未复制其程序代码。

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
  --version-code 48 --version-name 1.47 build/res.zip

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

### GitHub Actions 自动编译

仓库已配置 [`.github/workflows/build.yml`](.github/workflows/build.yml)：

- 推送到 `main`、提交 Pull Request 或手动触发时，自动使用 JDK 17 和 Android SDK 35 编译并签名 APK。
- 签名使用项目原有的固定 keystore（保存在仓库 Secrets 的 `C2_KEYSTORE_BASE64`、`C2_KEYSTORE_PASSWORD` 中，不随仓库公开），构建出的 APK 与之前版本签名一致，可直接覆盖安装。
- 构建产物同时上传到 Actions 的 **Artifacts**，文件名为 `C2Monitor-v1.47-<运行编号>.apk`。
- 每次 `main` 分支构建或手动触发的成功构建会自动发布预发布版本，标签为 `v1.47-build.<运行编号>`，APK 直接附在 Release 中。
- 推送 `v*` 标签时会发布对应的正式版本并附带 APK。

## 使用提示

1. 先点“USB 数据线连接”或“USB+蓝牙 混合”，确认读数正常再开始记录。
2. 长时间记录前先短测 1 分钟，确认自动导出文件可打开；记录时建议插电、开启电池优化白名单，别手动划掉 App。
3. 蓝牙连接页的 **C2LOG 文件查询** 可查看历史原始记录、时长、帧数并导出/删除。
4. PD 固定档触发有风险，务必先确认负载能承受目标电压；不要在未知设备上随意触发 20V/28V。

## 已知限制

- USB 数据本身不带协议/温度，只有 BLE 或混合模式才有。
- PD 触发只支持固定档，不支持 PPS/AVS 连续调压，也不支持 QC/SCP/UFCS 等私有协议触发。
- 温度是 C2 表自身读数，不是电池表面温度。
- 不同固件版本下，协议字段或触发行为可能有差异。

## License

MIT，见 [LICENSE](LICENSE)。