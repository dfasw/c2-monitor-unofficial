# C2 Monitor（C2 Std 安卓蓝牙 / USB 非官方上位机）

> **非官方第三方开源项目，与正点原子 / ALIENTEK 无关联。** 仅供个人学习与设备兼容研究，不冒充官方，不提供固件刷写或破解功能；相关商标归其权利人所有。

C2 Monitor 是一个纯 Java、原生 Android View 实现的 C2 Std 监测上位机，无第三方依赖、无原生 so，APK 约 120 KB。最低支持 Android 6.0，targetSdk 35。

## 主要功能

- 蓝牙 BLE、USB 数据线直连、USB + 蓝牙混合连接
- 实时显示电压、电流、功率、累计容量 Ah、能量 Wh、协议、温度、方向
- 最近 20 秒 V/I/P 波形；点击主界面功率小曲线可查看详细波形
- 支持界面刷新频率切换（16ms / 50ms / 100ms / 200ms / 500ms / 1s / 2s / 5s）
- 记录与导出：`C2LOG`、`CSV`、`ZIP`、`TAR.GZ`；默认自动保存到 `Download/C2Monitor/`
- C2LOG 文件列表、时长显示、导出与删除（删除有二次确认）
- 过压 / 欠压 / 过流 / 过功率 / 过温阈值告警，可自动停止记录
- 表端工具：设备信息、Ping、表内离线记录读取与清空、表端采样率切换
- USB 协议检测、PD 详细档位查看、PD 固定档触发（需谨慎使用）
- 表端主界面按钮：让 C2 切回基础界面
- 自动识别 C2 Pro / C2 Std / C2 Lite 型号
- 全面屏、小屏与 Android 15 edge-to-edge 适配

## 安装

1. 安装 `C2Monitor.apk`。
2. 首次打开授予“附近设备 / 蓝牙”权限和“位置信息”权限；Android 12 以上需要开启系统定位开关，否则扫描可能为空。
3. 蓝牙模式下确认 C2 设置里的蓝牙已打开，采样率不低于 50SPS。
4. 扫描列表会列出附近 BLE 设备，选择你的 C2 连接即可。

## 使用说明

### 蓝牙连接

连接后 App 会自动完成初始化并开始订阅实时数据。连接中断且不是手动断开时，会按间隔自动重连；后台记录由前台服务保活。

### USB 数据线连接

- 用能传数据的 Type-C 数据线接 C2 侧边的 `PC-USB IN` 口，不是测量口。
- 手机需要支持 USB Host / OTG，可能需要 OTG 转接头。
- 手机给 C2 的 PC-USB IN 口供电，要求该口 ≤ 5.5V。
- 同一时间只能有一个程序占用 C2，使用前先关闭原版 PC 上位机。

### 混合连接（实验）

同时使用 USB 实时数据和 BLE 的协议、温度、方向信息。记录时只按 USB 数据写入，避免重复累加容量和能量。

### 记录与导出

- 记录过程先写入内部 `C2LOG`，停止或保存时再按设置导出为 `C2LOG` 或 `CSV`。
- 文件名格式：`c2_年月日_时分秒.<c2log|csv>[.<zip|tar.gz>]`。
- 记录期间可点击“保存”导出当前快照；删除 C2LOG 文件前会二次确认。
- 附带 `tools/parse_c2log.py`，可把 `C2LOG` 记录转换为 CSV。

### 表端工具与协议检测

- 表内离线记录支持先读取、查看统计、导出 CSV，再按第 1 组 / 第 2 组 / 全部清空；清空只影响表内记录，不删除手机里已导出的文件。
- 表端采样率切换支持 2 SPS / 4 SPS / 20 SPS / 50 SPS / 200 SPS / 500 SPS / 1 KSPS；切换结果会回读确认。
- USB 协议检测约需 1 分钟，期间 C2 会主动与充电头握手试探，可能中断当前充电，建议只接充电头测试。
- PD 固定档触发只支持固定档，不支持 PPS/AVS/QC/SCP/UFCS；触发前输出端必须空载或接明确支持对应高压的设备，不要接手机、电脑等怕高压设备。退出或返回前会尝试恢复最低档。

## 注意事项

- 表内记录清空、采样率切换、PD 固定档触发等操作均有风险提示或二次确认，请确认接线和负载后再执行。
- 本软件为第三方非官方工具，不保证与所有固件版本完全兼容；因使用本软件造成的设备损坏或数据丢失由使用者自行承担。
- 本项目不包含厂商固件、官方 App 反编译资源或任何厂商私有二进制文件。

## 重新构建

```bash
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk17}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/tools/android-sdk}"
BT="$ANDROID_HOME/build-tools/35.0.0"
AJ="$ANDROID_HOME/platforms/android-35/android.jar"
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $AJ --manifest AndroidManifest.xml \
  --java build/gen --min-sdk-version 23 --target-sdk-version 35 \
  --version-code 67 --version-name 1.66 build/res.zip
javac -source 8 -target 8 -classpath "$AJ:build/gen" \
  -d build/classes $(find src build/gen -name '*.java')
$BT/d8 --lib $AJ --min-api 23 --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q -j ../base.apk classes.dex)
$BT/zipalign -f 4 build/base.apk build/aligned.apk
$BT/apksigner sign --ks "$KEYSTORE_PATH" --ks-key-alias "$KEYSTORE_ALIAS" \
  --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEYSTORE_PASSWORD \
  --out C2Monitor.apk build/aligned.apk
```

签名密钥、别名和密码不要写进仓库；本地签名通过 `KEYSTORE_PATH`、`KEYSTORE_ALIAS`、`KEYSTORE_PASSWORD` 环境变量传入，GitHub Actions 通过仓库 Secrets 注入。后续版本复用同一签名证书，才能直接覆盖安装、不丢数据。

## 许可

MIT License
