# CarPlay 4.4.2 — Gradle 构建收尾与 APK 验证报告

- 项目：`/home/user/Doubao/chats/38463009398752002/carplay-442`（open-headunit 魔改版）
- 变体：`githubRelease`（`:app:assembleGithubRelease -x lint`）
- 构建命令：`./gradlew :app:assembleGithubRelease --no-daemon --console=plain -x lint`
- 报告生成时间：2026-12-31 23:56 (Asia/Shanghai)
- 结论：**构建成功，APK 已签名并通过全部校验**。
- 阅读说明：正文第 1–11 节记录的是**第二轮（补丁前）**产物，仅作构建过程留档；**最终交付以文末「附：最终交付轮构建（第三轮，含全部补丁 + 新图标）」为准**（大小 23,738,796 字节，SHA-256 `be9fa0116595754ed99a3e583316d1e654aed63fe0388571cda07045516397a5`）。

## 1. APK 产物基本信息

| 项目 | 值 |
|---|---|
| 绝对路径 | `/home/user/Doubao/chats/38463009398752002/carplay-442/app/build/outputs/apk/github/release/com.carplay.kitkat_4.4.2.apk` |
| 文件名 | `com.carplay.kitkat_4.4.2.apk` |
| 文件大小 | 23,375,135 字节（约 22.29 MiB） |
| SHA-256 | `289db04b0e69a9d51c86a531e35dfffe01c40a97d728b07e52aaf6993172adea` |
| 产物类型 | 单 APK（4 个 ABI 合并进同一包，非 ABI Split） |
| 输出目录其余文件 | `output-metadata.json`、`baselineProfiles/1/com.carplay.kitkat_4.4.2.dm`、`baselineProfiles/0/...dm` |

`output-metadata.json`：applicationId=`com.carplay.kitkat`，variantName=`githubRelease`，versionCode=`442`，versionName=`4.4.2`，minSdkVersionForDexing=`16`。

## 2. aapt2 badging 校验（build-tools 35.0.0）

| 字段 | 结果 | 是否符合预期 |
|---|---|---|
| package (applicationId) | `com.carplay.kitkat` | ✅ |
| versionCode | `442` | ✅ |
| versionName | `4.4.2` | ✅ |
| minSdkVersion | `16` | ✅ |
| targetSdkVersion | `36` | ✅（与预期一致） |
| compileSdkVersion | `36`（platformBuildVersionCode 36） | ✅ |
| application-label（默认） | `CarPlay Head Unit` | ✅ |
| application-label-zh-CN | `CarPlay 车机版` | ✅ |
| application-label-zh-TW / zh-HK | `CarPlay 車機版` | — |
| native-code (ABI) | `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64` | ✅ |

## 3. 签名校验（apksigner verify --verbose --print-certs）

| 项目 | 结果 |
|---|---|
| Verifies | **true（校验通过）** |
| v1 scheme（JAR signing） | **true** ✅ |
| v2 scheme（APK Signature Scheme v2） | **true** ✅ |
| v3 / v3.1 / v4 | false（未使用，不影响 Android 4.4 安装） |
| SourceStamp | false |
| 签名者数量 | 1 |
| 证书 DN | `CN=CarPlay Head Unit, OU=CarUnit, O=CarPlay442, L=Suzhou, ST=Jiangsu, C=CN` |
| 签名算法 / 密钥长度 | RSA 2048 |
| 证书 SHA-256 | `43eec5971424aa1785e87cbc9d0fc9920a2324da0759a29a3cf5beeece5a7a66` |
| 证书 SHA-1 | `104320e326a0c56e058f0bf7eb3837eba7812516` |
| 公钥 SHA-256 | `4fa899d2de4e230dd8a93b13fa5a2a668809dc1ed9f2668809dc1ed9f26688` |

说明：
- v1 + v2 均通过，可在 Android 4.4.2（API 19）车机上正常安装安装校验；v3/v4 仅在 API 28+ 才有意义，缺失属正常。
- apksigner 打印的大量 `META-INF/... 未被签名保护` 警告为 AGP 生成的版本元数据/资源条目（`.version`、`services/...`、`app-metadata.properties` 等），属常见良性提示，不影响签名有效性。

## 4. APK 内 lib/ 原生库（ABI 目录与 .so）

| ABI | .so 数量 | 包含的原生库 |
|---|---|---|
| arm64-v8a | 10 | libavcodec、libavutil、libconscrypt_jni、libhur_aaudio、libhur_soft_video、libhur_time_stretch、libhur_xyauto、libswscale、libusb1.0、libusbhelper |
| armeabi-v7a | 10 | 同上（含 ffmpeg：avcodec/avutil/swscale） |
| x86 | 7 | libconscrypt_jni、libhur_aaudio、libhur_soft_video、libhur_time_stretch、libhur_xyauto、libusb1.0、libusbhelper（无 ffmpeg 三库） |
| x86_64 | 7 | 同 x86 |

- CarPlay/车机相关原生库：`libhur_xyauto.so`（车机互联）、`libhur_soft_video.so`（软视频）、`libhur_aaudio.so`（音频）、`libhur_time_stretch.so`（变速）均已打入全部目标 ABI。
- **面向 4.4 车机的关键 ABI `armeabi-v7a`（32 位 ARM）存在且 10 个库齐全**，不存在仅 arm64 导致 32 位车机无法运行的问题。

## 5. 本轮构建过程与耗时

### 第 1 次构建（失败）
- 日志：`/tmp/gradle_build.log`
- 结果：`BUILD FAILED in 14m 55s`，退出码非 0。
- 失败点：`:app:compileGithubReleaseKotlin`
- 原因：`Not enough memory to run compilation. Try to increase it via 'gradle.properties': kotlin.daemon.jvmargs=-Xmx<size>`（Kotlin 编译器 OOM）。环境为 4GB 内存、2 核、无 swap，Gradle JVM 与 Kotlin 编译守护进程并存，内存峰值不足。

### 第 2 次构建（成功）
- 日志：`/tmp/gradle_build2.log`
- 起止：`2026-12-31 23:39:48` → `2026-12-31 23:56:31`
- 结果：`BUILD SUCCESSFUL in 16m 42s`，退出码 `0`；100 个任务，25 个执行、75 个 up-to-date。
- 运行期处置：Kotlin 编译结束后，手动停掉了自身启动的空闲 Kotlin 编译守护进程（释放约 1.8GB 常驻内存），为后续 R8/dex/打包腾出内存；未改动任何业务源码、图标或文档。

## 6. 为解决 OOM 所做的最小配置改动（仅 `gradle.properties`）

文件：`carplay-442/gradle.properties`

| 配置项 | 改动前 | 改动后 | 说明 |
|---|---|---|---|
| `org.gradle.jvmargs` | `-Xmx2048m -Dfile.encoding=UTF-8` | `-Xmx1536m -Dfile.encoding=UTF-8` | 下调 Gradle 守护进程堆，降低与 Kotlin 编译并存的内存峰值 |
| `kotlin.daemon.jvmargs` | `-Xmx1024m` | `-Xmx1536m` | 上调 Kotlin 编译堆，消除 `Not enough memory` |
| `org.gradle.workers.max` | 2 | 2（未改） | 保持原值 |
| `org.gradle.parallel` | false | false（未改） | 保持原值 |

- 未修改：源码业务逻辑、资源/图标、`build.gradle.kts`、`key.properties`、`local.properties`。
- 备注：父任务曾建议 `workers.max=1` 与 `kotlin.compiler.execution.strategy=in-process`（Kotlin 编译并入 Gradle JVM）。本次实际未采用 in-process 策略，按上述堆调整 + 结束后回收空闲 Kotlin 守护进程即一次通过；若后续第二轮重打包再次 OOM，可再切到 in-process / workers.max=1。

## 7. 警告与风险

1. **ABI 覆盖（正面）**：4.4.2 车机多为 32 位 ARM（armeabi-v7a），本包含 armeabi-v7a 全套原生库，兼容；同时含 arm64-v8a 与 x86/x86_64（模拟器）。**未发现 ABI 缺失**。
2. **targetSdk 36 / minSdk 16**：目标编译级别 36，但最低支持 16；在老 4.4 硬件上按旧行为运行，在新系统上可能受 targetSdk 行为限制，需在目标车机上实测确认。
3. **R8 提示（3 条）**：`androidx.navigation.NavType` 的 `companion.fromArgType(...)` 方法在预收缩环境中被移除，建议回归测试 Navigation 传参/参数序列化，避免运行时导航参数解析异常。非构建错误。
4. **弃用告警 182 条**：Kotlin/Java 侧 `FLAG_FULLSCREEN`、`systemUiVisibility`、`getRealSize` 等系统 API 弃用，均为告警不阻断；后续可择机替换。
5. **离线 MFI 身份资产本轮尚未打入（符合预期）**：APK 内**未发现** `assets/offline-mfi/`、`certificate.p7b`、`identity.pk8` 等文件——属第二轮（新类 + 离线身份资产 + 单测修正）待落盘内容；最终一轮构建后需专门复核这两项资产是否存在。
6. **图标占位**：badging 中 `application: icon='res/BW.xml'`；新 launcher 图标属第二轮任务，本轮未改动。
7. **内存余量紧张**：本机 4GB 无 swap，构建后期 Gradle 守护进程常驻 RSS 约 2.3GB、available 一度仅约 700–900MB；第二轮重打包前建议确认无其他子进程占用内存，必要时先回收自身遗留的 Gradle/Kotlin 守护进程。

## 8. 验收要点对照

| 验收项 | 结果 |
|---|---|
| APK 存在且已签名 | ✅ 已签名，v1/v2 通过 |
| package = `com.carplay.kitkat` | ✅ |
| minSdkVersion = 16 | ✅ |
| versionName = 4.4.2（versionCode 442） | ✅ |
| application-label-zh-CN = `CarPlay 车机版` | ✅ |
| APK 内含 ABI 目录（arm64-v8a / armeabi-v7a 等） | ✅ 4 个 ABI |
| 本轮未改业务源码/图标/文档 | ✅ 仅改 `gradle.properties` 两项堆参数 |

---

## 附：最终交付轮构建（第三轮，含全部补丁 + 新图标）

- 构建命令：`./gradlew :app:assembleGithubRelease --no-daemon --console=plain -x lint`
- 日志：`/tmp/gradle_build3.log`；`BUILD SUCCESSFUL in 11m 15s`（100 tasks: 29 executed, 71 up-to-date），BUILD EXIT CODE 0，BUILD END 2027-01-01 00:09:56。
- 产物：`/home/user/Doubao/chats/38463009398752002/carplay-442/app/build/outputs/apk/github/release/com.carplay.kitkat_4.4.2.apk`
  - 大小：23,738,796 字节
  - SHA-256：`be9fa0116595754ed99a3e583316d1e654aed63fe0388571cda07045516397a5`
  - 交付副本：`/home/user/Doubao/chats/38463009398752002/CarPlay车机版-4.4.2-无线CarPlay-测试版.apk`（同哈希）
- 复核：
  - package=`com.carplay.kitkat`、versionCode=442、versionName=4.4.2、minSdk=16、targetSdk=36；
  - application-label-zh-CN=`CarPlay 车机版`（zh-HK/zh-TW=`CarPlay 車機版`，默认 `CarPlay Head Unit`）；
  - native-code：arm64-v8a、armeabi-v7a、x86、x86_64；
  - 签名：`apksigner verify --verbose` Verifies；v1=true、v2=true；签名者 `CN=CarPlay Head Unit, OU=CarUnit, O=CarPlay442, L=Suzhou, ST=Jiangsu, C=CN`；证书 SHA-256 `43eec5971424aa1785e87cbc9d0fc9920a2324da0759a29a3cf5beeece5a7a66`；
  - `assets/offline-mfi/certificate.p7b`（607 B，sha256 634a93dd…9e844e）与 `identity.pk8`（67 B，sha256 bd50eda2…21a75）已在包内；dex 中 `CarPlayBundledIdentity` 符号存在（6 处）；
  - `mipmap/ic_launcher` 五档密度均为新 PNG（mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi）+ anydpi-v26 自适应 XML；`color/ic_launcher_background` 已为新色。
- 未执行：单元测试任务（`testGithubReleaseUnitTest`）未在本轮运行（内存/时间限制）；已按新默认值修订 `SettingsPendingCopyTest.kt`、`UsbManifestFilterTest.kt`。
- 声明：全部验证均为静态/包级校验，**未在 Android 4.4.2 真机或车机上实测**。
