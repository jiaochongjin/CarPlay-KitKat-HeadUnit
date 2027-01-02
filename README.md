# CarPlay 车机版 · Android 4.4.2（KitKat）专版

> 基于开源项目 [open-headunit](https://github.com/andreknieriem/open-headunit)（4.3.0-beta1，commit `6b15bdc`）魔改的 **Android 4.4.2（API 19）车机用无线 CarPlay 接收端**。
>
> **状态：测试版（真机首测可连上；v1.0.3.0 待实车复测：音视频测试页新增输出音频模块（系统流/车机自定义流）与输出后端（自动/AudioTrack/AAudio）选择，仅测试生效不改设置；v1.0.2.0 待实车复测：新增「音视频测试」页（强制接管音频 + 约 3 秒测试音 + 视频预检），修复默认热点名称外层引号/括号，日志页按级别/异常着色，CarPlay 界面右上角新增唯一 X 关闭按钮（其他路径退出记异常退出 ERROR 日志）；v1.0.1.1 待实车复测：修复播放音乐自动暂停（会话级单次音频焦点，提示流不再降级/释放焦点，取消焦点丢失后 4 次重申请，增加媒体键/HID 日志）；v1.0.1.0 待实车复测：修复无声——无线 `/info` 按 DiPlay 声明 Opus 并软件解码、会话开始强制接管音频（MainUI 功放交还 + 音频焦点 + 媒体音量）；v1.0.0.10 待实车复测：优化车机卡顿——日志默认关闭（日志页可一键开启）、流畅模式（24 帧 + 0.75× 分辨率声明）、触控 MOVE 合帧发送；v1.0.0.9 待实车复测：蓝牙传输按 DiPlay 加固（15 秒连接超时、先取流、64 KiB 读队列、flush 拒绝容错、50ms 假链路对照检测与适配器证明）、无线投屏协议参数对齐 DiPlay（features `0x615653aee2`、`protovers=1.1`、`sourceVersion=950.7.1`、modes/音频表）；v1.0.0.8 参考 DiPlay 修复无线连接（车机热点未开时按设置自动拉起并读取系统实际热点配置、主动 `/ctrl-int/1/connect` 探测）；v1.0.0.7 新增「垃圾清理」界面；v1.0.0.6 新增「清理内存」界面与首页/设置入口（实时显示内存占用、一键清缓存并结束后台应用，保护本应用与蓝牙/电话/SystemUI）；v1.0.0.5 首页显示无线 CarPlay 连接进度与失败原因；车机名称默认 长安 锐程CC；1.0.0.2 修复二次连接失败、内置身份自检自愈、无线延迟表补全、默认车机热点 ca/123456789）。** CarPlay 完全由本 App 纯软件实现，**非 Apple 认证**，与 Apple Inc.、Google LLC 无任何隶属或背书关系。
>
> **真机首测记录**：v4.4.2-test 已在长安锐程 CC 2020 款（非蓝鲸版）inCall 3.0 车机上成功连上无线 CarPlay 并显示画面；反馈问题为「没有声音 / 音量加减会暂停音乐 / 点击界面很卡」，v1.0.0.0 针对这三项修复，仍为测试版，待实车复测。

## 这是什么

把一台**本身没有 CarPlay 硬件、没有 MFi 芯片、只有 2.4GHz Wi-Fi** 的老车机（Android 4.4.2）变成 iPhone 的无线 CarPlay 大屏端：

- **只做原生无线 CarPlay**：车机蓝牙 RFCOMM（iAP2）握手 → Wi-Fi Direct（2.4GHz）或车机热点 → mDNS 发现 → AirPlay 视频 / 音频 / 触控；
- **纯软件 MFi 身份**：参考 DiPlay 思路，内置一份从公开固件提取的实验性 MFi 配件身份（首次启动写入应用私有目录），无需 MFi 芯片、无需手工导证书；
- **面向 Android 4.4.2**：minSdk 16、targetSdk 36，按 API 19 做过兼容性审计（见 `docs/reports/api19-audit.md`），可安装于 4.1+ 老车机；
- **默认即 CarPlay**：首次启动直接进入主界面并预置 `CarPlay / Wi-Fi（无线）` 等默认项，跳过引导向导；
- **2.4GHz / 车机热点默认**：无线链路不强制 5GHz；默认使用「车机热点」方式（默认热点名 `ca`、密码 `123456789`），Wi-Fi Direct 2.4GHz 作为备用；
- USB CarPlay 盒子（Carlinkit CPC200-CCPA / AutoKit 兼容，USB VID:PID `1314:1520` / `1314:1521`）仅作为**可选备用**，非必需；原生有线 CarPlay 代码保留但不是本版支持重点（不把 iPhone 设为 USB 拉起条件）。

已适配参考车型：长安锐程 CC 2020 款（非蓝鲸版）/ inCall 3.0 老车机 —— Android 4.4.2（API 19）、2GB+32GB、2.4GHz Wi-Fi。

## 使用与文档

| 文档 | 内容 |
|---|---|
| [使用说明.md](使用说明.md) | 车机安装、2.4GHz 无线 CarPlay 两种网络方式、应用内日志查看、设置项、FAQ、免责声明 |
| [魔改说明.md](魔改说明.md) | 相对上游 open-headunit 的逐项改动、内置身份机制、构建方法、API 19 兼容性 |
| [docs/reports/](docs/reports/) | 构建与 APK 校验报告、代码自洽性审查、API 19 静态审计、原生无线路径取证（文件+行号） |
| [docs/mod.patch](docs/mod.patch) | 相对上游 `open-headunit` 4.3.0-beta1 的完整源码补丁（14 个文件） |

### 车机端前置条件（摘要）

1. 车机可安装第三方 APK（长安 20/21 款车机默认限制安装，需先工程模式 / ADB 解锁，再 `adb install` 或 U 盘安装）；
2. 车机蓝牙与 iPhone 配对；车机有 2.4GHz Wi-Fi（默认用车机热点，Wi-Fi Direct 作备用）；
3. 默认流程：在车机系统设置里开 2.4GHz 热点（名称 `ca`、密码 `123456789`，或与 App 设置里「无线 CarPlay 网络 → 网络名称/网络密码」一致）→ 蓝牙配对 iPhone → iPhone 端确认 CarPlay；App 默认已是「车机热点」且预置 `ca` / `123456789`；
4. 2.4GHz 带宽有限，可能降分辨率或掉帧，属正常；可把 CarPlay DPI 调低一档，或改用 H.264 软解。

## 构建

环境：JDK 17、Android SDK（platform 36、build-tools 36.0.0、NDK 29.0.14206865、CMake 3.22.1）、Gradle Wrapper 8.14.4（随仓库自带）。低内存机器建议在 `gradle.properties` 使用 `-Xmx1536m`、`kotlin.daemon.jvmargs=-Xmx1536m`。

构建前需要在本机准备两样**不入库**的内容：

1. **内置 MFi 身份文件**：放入 `app/src/main/assets/offline-mfi/certificate.p7b` 与 `identity.pk8`，见 [app/src/main/assets/offline-mfi/README.md](app/src/main/assets/offline-mfi/README.md)（或自行在 App 内「设置 → Apple CarPlay → 导入证书和密钥」）；
2. **发布签名**（可选）：仓库根的 `key.properties` + 你的 keystore（格式见 `魔改说明.md` 第 7 节）；不提供则 release 变体不签名，可改用 debug 签名安装。

```bash
# 只构建 github flavor（4.4.2 车机可用；playstore flavor 需要 API 21+，装不上）
./gradlew :app:assembleGithubRelease --no-daemon -x lint
# 产物：app/build/outputs/apk/github/release/com.carplay.kitkat_1.0.3.0.apk

# 发布命名规则：软件版本号在前（四段式，从 1.0.0.0 起），Android 版本标识放在末尾，例如
#   CarPlay车机版-v1.0.3.0-测试版-Android4.4.2.apk

# 可选：单元测试（本机未能在 4GB 内存限制下跑完）
./gradlew :app:testGithubDebugUnitTest --no-daemon
```

## 目录结构（主要魔改点）

```
app/src/main/java/com/andrerinas/openheadunit/
  App.kt                                   # MultiDex.install 后调用 CarPlayBundledIdentity.seed(this)；首启预置默认值跳过向导
  connection/carplaynative/
    CarPlayBundledIdentity.kt              # 新增：把打包的离线 MFi 身份写入私有目录
    CarPlayIdentityImport.kt               # 既有：解析 PKCS#7 + PKCS#8 P-256，管理 certificate.p7b / identity.pk8
    wireless/                              # 原生无线：蓝牙 iAP2 + Wi-Fi Direct/热点 + mDNS + AirPlay
  connection/usb/UsbManifestFilter.kt      # 已撤回 Apple VID 1452，仅保留盒子 VID 0x1314
  utils/Settings.kt                        # 默认值：CARPLAY / 原生 CarPlay 开 / 开机自启 等
app/src/main/res/xml/usb_device_filter.xml # 同上过滤表
app/src/main/res/mipmap-*/ic_launcher*.png # 新启动图标
```

## 版本与更新记录（本魔改版）

> 命名规则：**软件版本号在前，Android 版本号放后面**（如 `v1.0.0.0-test · 测试版 — CarPlay 车机版（Android 4.4.2）` / `CarPlay车机版-v1.0.0.0-测试版-Android4.4.2.apk`）。软件版本号自本版起从 `1.0.0.0` 开始计数（四段式，versionCode 仍为单调递增整数）。

| 版本 | 状态 | 内容 |
|---|---|---|
| v1.0.3.0-test | 测试版（待实车复测） | 音视频测试页新增输出音频模块与后端选择：可选本机实际支持的音频流（媒体/通知/铃声/闹钟/语音通话/系统及车机自定义流）与输出后端（自动/AudioTrack/AAudio 实验），默认跟随当前设置；选择仅对本次强制接管和 3 秒测试音生效、不修改设置，状态区实时显示所选流音量、静音、MainUI 与后端；AAudio 不可用或失败自动回退 AudioTrack 并显示原因 |
| v1.0.2.0-test | 测试版（待实车复测） | 新增「音视频测试」页：可一键强制接管音频（MainUI 功放交还、解除静音、音量为 0 提到 60%、申请永久焦点）、播放约 3 秒测试音确认喇叭出声、复用投屏解码器测试 SurfaceView / TextureView 视频；默认热点名称清理外层引号/括号（`"ca"`/`“ca”`/`（“ca”）` → `ca`），选项标签去掉括号；日志页按级别着色（ERROR 红色加粗、WARN 黄色、DEBUG 灰色、异常 INFO 橙色）；首页连接卡片与「连接流程」页多行展示连接步骤；界面按 Apple Design 风格调整；CarPlay 投屏界面右上角新增唯一 X 关闭按钮，返回键/其他点击不退出，异常退出记 ERROR 日志 |
| v1.0.1.1-test | 测试版（待实车复测） | 修复播放音乐自动暂停：整个 CarPlay 会话只在媒体通道申请一次 `AUDIOFOCUS_GAIN`，101 提示流/系统流不再降级或 `abandon` 音乐焦点；删除焦点丢失后 700ms 重申请最多 4 次的循环，避免车机音源反复切换触发暂停；新增按键/广播键/HID 转发日志用于确认是否存在车机注入暂停键 |
| v1.0.1.0-test | 测试版（待实车复测） | 修复无声：无线 `/info` 按 DiPlay 声明 Opus 位并用 Concentus 软件解码为 48 kHz 单声道 PCM（iPhone 会拒绝 PCM-only 无线音频报价而不开音频流）；无线/有线会话开始时强制接管声音（有 `com.ts.MainUI` 时无条件请求功放交还、申请永久音频焦点、解除静音并在音量为 0 时提到 60%、被抢焦点自动重新申请 4 次）；日志增加 `/info opus=...`、`RECORD`、Opus 首包与接管结果 |
| v1.0.0.10-test | 测试版（待实车复测） | 优化车机卡顿：日志默认关闭（`SILENT`，日志页「开启日志/关闭日志」一键切换）；流畅模式默认开启（原生 CarPlay 声明最高 24 帧 + 面板分辨率 0.75×，宽高保持偶数，关闭后恢复帧率上限与原始分辨率）；触控 MOVE 合帧发送（按下/抬起/取消立即发，MOVE 每 24ms 最多一次） |
| v1.0.0.9-test | 测试版（待实车复测） | 蓝牙与无线投屏协议按 DiPlay 对齐：蓝牙出站 15 秒连接超时、先取输入/输出流、64 KiB 读队列、flush 被拒容错、首字节/失败类型诊断、瞬间静默链路随机 UUID 对照检测（假蓝牙停止重试，曾收到过数据的适配器记录证明）；无线 `_airplay._tcp` TXT 与 `/info` 使用 DiPlay 特性位 `0x615653aee2`、`protovers=1.1`、`sourceVersion=950.7.1`，modes/audioLatencies/audioFormats 对齐 DiPlay，移除 `protocolVersion`/`limitedUI` |
| v1.0.0.8-test | 测试版（待实车复测） | 参考 DiPlay 修复无线连接：车机热点模式首轮等待失败后按设置 SSID/密码（默认 ca/123456789）自动开启热点，并读取系统实际热点配置为准；发现 iPhone `_carplay-ctrl._tcp` 后主动发送 `GET /ctrl-int/1/connect`（最多 7 次 / 1.5 秒间隔 / 3 秒超时，绑定热点源地址），过程写入日志 |
| v1.0.0.7-test | 测试版（待实车复测） | 新增「垃圾清理」界面：后台扫描公共存储并按类别列出临时/日志文件、APK 残留、空文件夹（默认勾选）、缩略图缓存与其他应用外部缓存（默认不勾选），支持单项/整类勾选、二次确认删除、展示释放空间并自动重扫；首页「垃圾清理」磁贴、设置 → 调试入口；结果写入日志 |
| v1.0.0.6-test | 测试版（待实车复测） | 车机卡顿优化：新增「清理内存」界面（实时内存占用 + 一键清缓存/结束后台应用，保护本应用、蓝牙、电话、SystemUI）；首页侧栏「内存清理」磁贴、设置 → 调试「内存清理」入口；清理结果写入日志 |
| v1.0.0.5-test | 测试版（待实车复测） | 首页无线 CarPlay 卡片显示连接阶段（启动 → 准备网络 → 等待蓝牙 → MFi 认证 → 发送 Wi-Fi → iPhone 加入 → AirPlay → 投屏）与失败/断开原因 |
| v1.0.0.0-test | 测试版（待复测） | 修复真机首测反馈：① **无线无声** —— `/info` 音频格式表不再声明本栈无法解码的 AAC-ELD，改为 LPCM + 102 media AAC-LC（与 DiPlay 一致，`InfoPlist.audioFormats`）；② **界面卡顿** —— 默认帧率上限 60 → 30（`Settings.fpsLimit`、`CarPlayNativeOptions.DEFAULT_FPS`）；③ **音量键暂停音乐** —— CarPlay 画面内显式拦截 VOLUME_UP/DOWN/MUTE，直接调 `Settings.mediaAudioStream` 对应流音量并消耗事件（`CarPlayNativeActivity.handleLocalVolumeKey`） |
| v4.4.2-test | 测试版（真机首测） | 首个可安装版本：纯软件无线 CarPlay 连上并显示画面；问题：无声音、音量键暂停音乐、界面卡顿 |
| 上游 4.3.0-beta1 | 上游基线 | 见 [CHANGELOG.md](CHANGELOG.md) |

## 免责声明与已知限制

- 本版本为**实验性开源衍生程序（测试版）**；无线链路已在真车首测连上（见上方版本记录），但音频输出、音量键、流畅度等修复后的表现**尚未复测**，其余功能（有线 CarPlay、盒子、通话、Siri 等）也未完整实测；
- 内置 MFi 身份来自公开固件提取（与 DiPlay 同源），**不是 Apple MFi 认证身份**，可能随 iOS 更新失效；私钥随包分发可被提取，请勿用于商业分发，**本仓库不提交该身份文件**；
- 使用 MFi 相关能力可能违反 Apple 条款，风险由使用者自负；请在停车状态下操作，驾驶中不要使用未经验证的功能；
- Apple、iPhone、Siri、AirPlay、CarPlay 为 Apple Inc. 的商标。

## 许可

本项目沿用上游许可证 —— **GNU Affero General Public License v3.0（AGPL-3.0）**，见 [LICENSE](LICENSE)；上游版权说明见 [COPYRIGHT_MICHAEL_REID_GPLv3AFFERO.txt](COPYRIGHT_MICHAEL_REID_GPLv3AFFERO.txt) 与 [README_UPSTREAM.md](README_UPSTREAM.md)。按 AGPL-3.0 要求，任何修改版本分发时必须提供对应源代码。
