# API 19（Android 4.4.2）兼容性静态审计报告

- 审计对象：`carplay-442/`（模块 `app/`、`contract/`）
- 审计方式：只读静态扫描；未运行 Gradle、未修改源码；第三方库 minSdk 取自本地缓存 AAR 的 `AndroidManifest.xml` 实测值。
- 审计重点：有线原生 CarPlay（USB/libusb）、无线 CarPlay（BT iAP2 + Wi-Fi Direct/AP）、USB CarPlay 盒子（0x1314:0x1520/0x1521）、`UsbManifestFilter`、CarPlay 设置页，以及上述路径共享的 decoder / utils 代码。
- 结论摘要：**CarPlay 路径内未发现会在 API 19 必然崩溃（高风险）的未保护调用**；中风险集中在少数 AA/Wi-Fi 扫描旁路与 3 个高 minSdk 第三方库，均已有部分保护，需在真机冒烟确认。

---

## 1. 构建配置（源码实际值）

| 项 | 值 | 位置 |
|---|---|---|
| app minSdk | **16**（defaultConfig） | `app/build.gradle.kts:98` |
| app targetSdk | **36** | `app/build.gradle.kts:99` |
| app compileSdk | 36 | `app/build.gradle.kts:10` |
| flavor minSdk | `playstore`=**21**；`github`=**16**（继承 defaultConfig） | `app/build.gradle.kts:123,127` |
| contract minSdk / targetSdk | 16 / 34 | `contract/build.gradle.kts:12-13` |
| coreLibraryDesugaring | **已启用** `isCoreLibraryDesugaringEnabled = true` | `app/build.gradle.kts:253` |
| desugar 依赖 | `com.android.tools:desugar_jdk_libs:2.1.5` | `app/build.gradle.kts:305` |
| multiDex | `multiDexEnabled = true` + `androidx.multidex:multidex:2.0.1`；`App.attachBaseContext` 调 `MultiDex.install(this)` | `app/build.gradle.kts:104,304`；`App.kt:41-43` |
| Java/Kotlin 兼容 | `VERSION_1_8`，Kotlin `jvmTarget=1.8` | `app/build.gradle.kts:250-251,337` |

**Desugaring 判断**：已开启 desugar 且绑定 2.1.5，`java.time`、`java.util.stream`、`java.util.function`、`Optional`、`CompletableFuture`、`Map` 默认方法（`getOrDefault/putIfAbsent` 等）由 D8/回移植库在 API 16+ 可用。仓库未发现 `java.nio.file.*` / `Files.*`（该集合需 `desugar_jdk_libs_nio` 变体，当前未引入）。

> 出包注意：4.4.2 必须使用 **github flavor**（minSdk 16）；`playstore` flavor 最低 21，不能用于本机。

## 2. 第三方依赖 minSdk 实测（缓存 AAR manifest）

| 依赖 | 版本 | minSdk | 对 API 19 |
|---|---|---|---|
| androidx.core / core-ktx | 1.12.0 | 14 | OK |
| androidx.activity / activity-ktx | 1.8.2 | 14 | OK |
| androidx.fragment / fragment-ktx | 1.6.2 | 14 | OK |
| appcompat | 1.6.1 | 14 | OK |
| material | 1.10.0 | 14 | OK |
| recyclerview | 1.3.2 | 14 | OK |
| lifecycle（runtime/viewmodel/livedata 2.6.2、extensions 2.2.0） | — | 14 | OK |
| navigation-fragment / ui-ktx | 2.3.5 | 14 | OK |
| androidx.media | 1.6.0 | 14 | OK（仅 manifest 注册 `MediaButtonReceiver`） |
| multidex | 2.0.1 | 4 | OK |
| startup-runtime | 1.1.1 | 14 | OK |
| glide | 4.16.0 | 14 | OK |
| conscrypt-android（github flavor） | 2.5.3 | 9 | OK |
| **libsu core** | 6.0.0 | **19** | 边界兼容（等于目标 API，需实测） |
| **play-services-nearby** | 19.3.0 | **21** | 高于 19，见 §4-M2 |
| **play-services-base / basement / tasks**（nearby 传递依赖） | 18.5.0 / 18.4.0 / 18.2.0 | **21** | 高于 19，见 §4-M2 |
| **shizuku api** | 13.1.5 | **24** | 高于 19，见 §4-M3 |
| **shizuku provider / aidl / shared** | 13.1.5 | **23** | 高于 19，见 §4-M3 |
| bcprov-jdk18on / protobuf-java / zxing-core / dexmaker | 1.79 / 3.25.5 / 3.5.3 / 2.28.3 | 纯 Java/JAR，无 manifest | dexmaker 需 19 实测，见 §4-M5 |

> manifest 已用 `tools:overrideLibrary` 覆盖 nearby、shizuku、libsu：`app/src/main/AndroidManifest.xml:5-7`。

---

## 3. 高风险（在 API 19 必崩）

**未发现。** CarPlay 三条路径（有线原生 / 无线 / USB 盒子）及其设置页内，扫描到的 API>19 调用均处于版本分支或高 minSdk 库的隔离路径内，不存在“调用即崩”的未保护点。

已重点排除的崩溃面：Java 8+ 库 API（desugar 覆盖）、`Context.getSystemService(Class)`、Notification channel / `Notification.Builder`、`startForegroundService`、`AudioAttributes`、`AudioFocusRequest`、`AudioTrack.Builder`、`MediaCodecList`、`DisplayManager/getRealSize`、`RoleManager`、`JobScheduler`、`MediaProjection`、`MediaBrowser`、`registerReceiver` flags、`PendingIntent` 不可变标志位、`noBackupFilesDir`、`UsbDevice.getSerialNumber` 等。

## 4. 中风险（特定路径才触发 / 需真机确认）

### M1. `getSystemService(UserManager::class.java)` — Class 重载（API 23），且异常类型未被 `runCatching` 捕获
- 文件：`connection/wifi/scan/FytShizukuStarter.kt:65`
- 代码：
  ```kotlin
  // 62: fun shouldStartOnConnection(context: Context): Boolean = runCatching {
  // 64:     FytConnectionStart.eligible(Build.VERSION.SDK_INT,
  // 65:         context.getSystemService(UserManager::class.java).isUserUnlocked,
  ```
- 风险：`getSystemService(Class)` 重载自 API 23；`UserManager::class.java` 在 API 19 解析为该方法，调用抛 `NoSuchMethodError`（Error，非 `Exception`，`runCatching` 不会捕获）。当前仅在 `WifiScanControl.initialize()`（SDK<26 直接 return）之后才可达，19 下实际走不到，但参数在 `eligible()` 求值前就被急切计算，保护不严密。属 AA/Wi-Fi 扫描旁路，非 CarPlay 路径。
- 建议（最小改动）：改用字符串重载 `context.getSystemService(Context.USER_SERVICE) as? UserManager`；并在函数开头先判 `Build.VERSION.SDK_INT >= 26`，不满足直接返回 `false`。

### M2. `play-services-nearby` 及其传递依赖 base/basement/tasks minSdk 21
- 依据：AAR manifest 实测：nearby 19.3.0、base 18.5.0、basement 18.4.0、tasks 18.2.0 均 `minSdkVersion=21`。
- 现状：`AndroidManifest.xml:5-7` 已 `overrideLibrary` 覆盖 nearby、gms base/tasks/common、shizuku、superuser；Nearby 连接逻辑在 AA 通道（`aap/AapService.kt`、`connection/CommManager.kt`、`connection/projection/SocketProjectionConnection.kt` 等），CarPlay 路径不直接引用。
- 风险：manifest 覆盖只解决合并期的 minSdk 冲突；19 进程若在初始化或类加载阶段触及任何 gms Nearby/Tasks 类，会触发 `NoClassDefFoundError`。
- 建议：在 19 真机冷启动 + 走一遍 AA 连接入口，确认 gms 类未被加载；如需保险，在连接准入处按 `SDK_INT < 21` 排除 Nearby 通道。

### M3. Shizuku `api` minSdk 24、`provider/aidl/shared` minSdk 23
- 依据：AAR manifest 实测。
- 现状：`AndroidManifest.xml:7` 已 `overrideLibrary`；`ShizukuProvider` 开关 `shizuku_provider_enabled` 在 `res/values/shizuku.xml` 为 **false**，仅 `res/values-v24/shizuku.xml` 为 true，19 不会启用该 Provider；`WifiScanControl.initialize()` 在 SDK<26 时直接返回（`connection/wifi/scan/WifiScanControl.kt:70`），Shizuku 监听/绑定均在其后。
- 风险：19 下若有遗漏入口直接调用 `rikka.shizuku.Shizuku.*`，会类加载失败。
- 建议：19 真机进入“Wi-Fi 扫描控制 / Shizuku”相关设置页确认不崩；保持 `initialize()` 的 SDK 早返回在最前面。

### M4. `libsu core:6.0.0` minSdk 19（边界）
- 依据：AAR manifest `minSdkVersion="19"`，恰好等于目标 API，无向下兼容承诺。
- 风险：root/shell 执行路径在 19 上需实测；CarPlay 本身不依赖 libsu。
- 建议：19 真机验证授权 Shell 命令与超级用户入口可用。

### M5. dexmaker 2.28.3 运行时代码生成（`utils/HotspotManager.kt:13-14`）
- 纯 Java 库，无 minSdk 声明；在 19 的 ART 上动态生成代理类需实测。属 AA 热点旁路，非 CarPlay。
- 建议：19 真机走一遍热点/热点回退路径；如不使用可考虑裁剪。

### M6. Desugar 覆盖范围边界
- 当前代码未使用 `java.nio.file`、`java.util.spi`、JDK 11 新增 `HttpClient` 等需额外变体/更高 API 的类。后续新增 Java 11+ API 时，需核对 desugar 支持表，否则 19 会 `NoClassDefFoundError`。

## 5. 低风险 / 已保护（已逐项核对的版本分支）

| 位置 | 调用 | 保护方式 |
|---|---|---|
| `connection/carplaybox/CarPlayBoxSinks.kt:108,111-119,143` | `AudioAttributes.Builder`、`AudioFocusRequest.Builder`、`requestAudioFocus(req)`、`abandonAudioFocusRequest` | 仅 `SDK_INT >= O` 分支；旧分支走 `requestAudioFocus(listener, stream, gain)` / `abandonAudioFocus(listener)` |
| `decoder/audio/PcmOutput.kt:79-101` | `AudioTrack.Builder`、`AudioAttributes.Builder`、`AudioFormat.Builder` | 仅 `SDK_INT >= 23`；否则构造 `LegacyAudioTrack`（旧版 5 参构造）；`bufferSizeInFrames/underrunCount/setBufferSizeInFrames/startThreshold` 等 23/24/31 调用均有分支（`:109-112,125,144,159-172`） |
| `aap/AapAudio.kt:414,424-435,522-529` | `AudioFocusRequest` / `AudioAttributes` | 仅 `SDK_INT >= O`；旧版走 legacy 焦点监听 |
| `connection/carplaynative/CarPlayNativeActivity.kt:201,211` | `ContextCompat.startForegroundService` | androidx 包装：<26 内部走 `startService`，安全 |
| `connection/carplaynative/CarPlayNativeActivity.kt:279` | `ContextCompat.registerReceiver(..., RECEIVER_EXPORTED)` | 包装：<33 忽略 flags，安全 |
| `connection/usb/UsbLauncherManager.kt:228,233`；`connection/usb/UsbPermissionAsks.kt:112`；`main/MainActivity.kt:309,1158,1451`；`main/HomeWifiStatus.kt:163`；`main/KeymapFragment.kt:196`；`utils/AppThemeManager.kt:93`；`utils/NightModeManager.kt:110` | `ContextCompat.registerReceiver` | 同上，包装安全 |
| `connection/usb/UsbReceiver.kt:76-79,89` | `PendingIntent.FLAG_MUTABLE` | 仅 `SDK_INT >= S` 加该标志；旧版仅 `FLAG_UPDATE_CURRENT` / `0` |
| `aap/AapNavigationHelper.kt:329-330` | `FLAG_IMMUTABLE`、`NotificationCompat.Builder(channelId)` | 不可变标志仅 `>= M`；channel ID 在旧版由 compat 忽略 |
| `App.kt:109-127` | `NotificationChannel` / `createNotificationChannel` | 仅 `SDK_INT >= O` |
| `aap/AapService.kt:1377-1387,1401,1436-1440` | `startForeground(..., types)` 三参重载 | 仅 `SDK_INT >= Q`；旧版走两参 `startForeground`；`:1365` `stopForeground(boolean)` 为 API 5 旧重载 |
| `connection/carplaynative/usb/AndroidIphoneUsb.kt`、`AndroidNcm.kt` | `configurationCount`、`getConfiguration`、`interfaceCount`、`setConfiguration`、`claimInterface` 选择等 API 21 接口 | 类/方法标 `@RequiresApi(LOLLIPOP)`；仅在 `CarPlayNativeAndroid.kt:159` 的 21+ 分支构造 `AndroidIphoneUsbPort`，19 走 `LegacyIphoneUsbPort`（原始描述符 + libusb fd） |
| `connection/carplaynative/CarPlayNativeAndroid.kt:38,153,159,188` | `UsbDevice.productName`、`API_FLOOR=17` 门槛 | `productName` 判 Lollipop；manager/wirelessManager 均在 `SDK_INT < 17` 时返回 null |
| `connection/carplaynative/CarPlayIdentityImport.kt:175`、`CarPlayIdentityFile` | `noBackupFilesDir` | 仅 `>= Lollipop`，否则 `filesDir`；全程用 `android.util.Base64`，未用 `java.util.Base64` |
| `connection/carplaynative/CarPlayIdentityLocalFiles.kt:116-119` | `Environment.DIRECTORY_DOCUMENTS` / `getExternalFilesDir(DIRECTORY_DOCUMENTS)` | 仅 `>= KITKAT` |
| `decoder/audio/MicRecorder.kt:326-327,394-413` | `getDevices(GET_DEVICES_INPUTS)`、`setCommunicationDevice`、`availableCommunicationDevices` | 首选设备路径判 `>= M`；通信设备路由判 `>= S`；旧版走 SCO/默认源 |
| `decoder/video/VideoDecoder.kt:198,200,3044-3050,3061-3062` | `MediaCodecList(ALL_CODECS)` 构造、`isHardwareAccelerated` | 列表构造判 Lollipop，旧版 `getCodecCount/getCodecInfoAt`；`isHardwareAccelerated` 判 Q |
| `decoder/video/DecoderCapabilityReport.kt:68,138` | `MediaCodecList` | 判 Lollipop，否则返回 null |
| `utils/CarPlayScreenSize.kt:31` | `Display.getRealMetrics` | 判 `>= 17`，旧版 `getMetrics` |
| `utils/HeadUnitScreenConfig.kt:282-283,312` | `WindowManager::class.java`、`currentWindowMetrics`、`WindowInsets.Type` | 仅 `>= R`；兜底分支 `getRealSize`（API 17） |
| `utils/CarLauncherManager.kt:71-79,99-109` | `RoleManager` + `getSystemService(RoleManager::class.java)` | 判 `>= Q`，旧版走 Home Intent 解析 |
| `connection/wifi/scan/WifiScanControl.kt:70,92` | `JobScheduler::class.java`、`Shizuku.*` | `initialize()` 在 `SDK_INT < 26` 直接返回，其后代码不可达 |
| `connection/carplaynative/wireless/CarPlayBluetoothIap2.kt` | RFCOMM：`listenUsingRfcommWithServiceRecord`、`createRfcommSocketToServiceRecord`、`connect/accept` | 均为 API 5/10 接口，19 可用 |
| `connection/carplaynative/CarPlayIdentityLocalPickerDialog.kt`、`main/SettingsFragment.kt:4185-4226` | 文件选择 `OpenDocument/GetContent` | 策略按 `KITKAT` + `resolveActivity` 判定；存储权限请求判 `M..S_V2` |

## 6. Manifest 核对

- **uses-sdk**：主 manifest 未声明，minSdk/targetSdk 取自 Gradle（见 §1）。
- **exported**（API 31 才强制，19 安装不校验，仅记录）：
  - `main/SettingsActivity`（`AndroidManifest.xml:273-276`）、`location.GpsLocationService`（`:304`）未显式写 `android:exported`。19 不影响安装，建议补 `exported="false"` 以消除高版本安装告警。
  - 其余 Activity/Service/Receiver/Provider 均已显式声明 `exported`。
- **19 不存在的权限（声明无害，安装即忽略）**：`BLUETOOTH_CONNECT/SCAN/ADVERTISE`(31)、`NEARBY_WIFI_DEVICES`(33)、`POST_NOTIFICATIONS`(33)、`FOREGROUND_SERVICE_CONNECTED_DEVICE/MEDIA_PLAYBACK/MICROPHONE`(34/35)、`USE_FULL_SCREEN_INTENT`(29)；`READ_LOGS`/`WRITE_SETTINGS`/`ACCESS_SUPERUSER` 为保护/特殊权限。
- **高版本 XML 元素/属性（19 忽略，无害）**：`<queries>`（:9-36，API 30 包可见性）、`directBootAware`、`resizeableActivity`、`supportsPictureInPicture`、`foregroundServiceType`、`largeHeap`、`taskAffinity`、`activity-alias` 的 HOME 类别（`:260-270`，默认 `enabled=false`）。
- **intent-filter**：`MAIN/LAUNCHER`（`MainActivity:191-196`）、`HOME`（别名，关闭）、`USB_DEVICE_ATTACHED`（`UsbAttachedActivity:173-175`）+ `@xml/usb_device_filter`；盒子 PID `0x1314:0x1520/0x1521` 见 `res/xml/usb_device_filter.xml:32-33`，与 `UsbManifestFilter.kt` / `UsbDeviceIdentityPolicy.kt:51-53` 保持一致。
- **overrideLibrary**（`AndroidManifest.xml:5-7`）：覆盖 `com.google.android.gms.nearby/base/tasks/common`、`rikka.shizuku.provider/api/shared/aidl`、`com.topjohnwu.superuser`，用于消除高 minSdk 库的 manifest 合并冲突；运行期隔离仍靠代码路径保护（见 M2/M3）。
- **Provider**：`FileProvider`（compat，minSdk 14）；`ShizukuProvider` 见 M3。

## 7. 建议（最小改动，按优先级）

1. **出包通道**：4.4.2 只构建 `github` flavor（minSdk 16），避免带入 playstore 的 21 下限。
2. **M1 加固**：`FytShizukuStarter.kt:65` 改为 `Context.USER_SERVICE` 字符串重载，并在函数首行 `SDK_INT < 26 -> false`；消除 Class 重载与 Error 逃逸两点隐患。
3. **真机冒烟清单（API 19 设备）**：冷启动不崩 → 主界面/设置页不崩 → 插入 iPhone 走有线原生 CarPlay → 插入 0x1314:0x1520/1521 盒子 → 无线 iAP2 配对 → 音频焦点/扬声器/麦克风 → 通知栏（19 无 channel，确认不崩）→ 热点/Wi-Fi 扫描设置页（M3/M5）。
4. **构建校验**：出包前跑一次 lint `NewApi`/`UnsafeNewApiCall` 基线（`build.gradle.kts:234-245` 的 gate 集合），补齐遗漏的版本判断。
5. **回归边界**：后续若引入 `java.nio.file`、JDK 11 `HttpClient` 或新的 gms/shizuku 组件，先核对 minSdk 与 desugar 覆盖表。
