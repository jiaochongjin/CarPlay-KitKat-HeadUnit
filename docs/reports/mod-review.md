# CarPlay 车机版（carplay-442）代码级自洽性审查报告

- 源码根：`/home/user/Doubao/chats/38463009398752002/carplay-442`（Gradle 模块 `app` / `contract`）
- 基线对照：`/home/user/Doubao/chats/38463009398752002/ref/open-headunit`（上游 4.3.0-beta1 副本）
- 审查方式：只读静态审查（未运行 Gradle、未改动任何源码文件）；所有结论均附文件:行号与可直接应用的 before/after 片段。
- 目标场景：Android 4.4.2（API 19）车机，无 Google 服务、无手机端 companion app，首启尽量免引导直接进入 CarPlay。
- 分级：**P0 必须修正**（不改会导致单测失败 / 首启不可用 / 明确的自洽性缺陷）；**P1 建议优化**（体验、兼容性加固、文档与提示）；**P2 无问题项**（已核对自洽，无需改动）。

> 说明：本报告中的 patch 均为建议，由主代理在构建完成后统一应用并复验；审查全程未修改 `carplay-442/` 下任何文件。

---

## 摘要

### P0 必须修正项（共 3 类）

1. **两处既有单元测试仍硬编码旧默认值，按新默认值必然失败**
   - `app/src/test/java/com/andrerinas/openheadunit/main/SettingsPendingCopyTest.kt`
   - `carPlayBoxEnabled` 默认 `false→true`（第 166–178 行）；`carPlayNativeEnabled` 默认 `false→true`（第 180–196 行）。
2. **首启向导（Onboarding）在 4.4.2 车机上阻塞进入 CarPlay**：全新安装时 `onboardingVersion=0 < 2` 强制进入向导；免责声明复选框未勾选时「稍后设置」也无法退出；连接类型步骤在 `connectionModes` 为空时「下一步」禁用。与「首启免引导直接进 CarPlay」的产品目标冲突。
3. **发布构建 flavor 选择约束**：4.4.2（API 19）只能构建 `github` flavor（`playstore` flavor minSdk=21，装不上 API 19 设备）；需在发布脚本/文档中固化，避免误出 playstore 包。

### 其余要点

- USB 设备过滤器（XML / Kotlin / 单测）三者条目一一对应，十进制写法正确，无需改十六进制；
- 包名 `com.carplay.kitkat` 与 shortcuts、FileProvider、Shizuku provider authority、动态 `packageName` 取值均已同步；残留的旧包名 `com.andrerinas.headunitrevived` 仅存在于跨应用广播契约常量与测试夹具，属**无害/可选**，不影响安装与启动；
- 盒子通道（VID `0x1314`）与原生有线通道（VID `0x05AC`）按 VID 分流，不会争抢同一 USB 设备；
- 原生/无线 CarPlay 的 MFi 身份限制在设置项与向导 CarPlay 步骤已有提示，但主页/无线入口缺少面向用户的一句话说明；
- minSdk/desugaring/multidex/依赖最低 API、原生库 API 基线等为上游既有配置，需在 API 19 真机/首构建时复验，非本次魔改引入。

---

# 一、P0 必须修正

## P0-1 单元测试硬编码旧默认值（测试必然失败）

### 1.1 `carPlayBoxEnabled` 默认 `false → true`

- 文件：`app/src/test/java/com/andrerinas/openheadunit/main/SettingsPendingCopyTest.kt`
- 相关源码默认值：`app/src/main/java/com/andrerinas/openheadunit/utils/Settings.kt:1033-1035`
  ```kotlin
  var carPlayBoxEnabled: Boolean
      get() = prefs.getBoolean("carplay-box-enabled", true)
      set(value) { prefs.edit().putBoolean("carplay-box-enabled", value).apply() }
  ```
- 现状（测试第 166–178 行）：新构造的 `Settings`（`newSettings()` 空 store）读取到的已是 `true`，但测试第 168 行断言 `assertFalse`，第 172 行把开关翻到 `true` 后期望 `differsFrom`——此时两边都是 `true`，第 173 行断言失败。

**before（166–178 行原样）**
```kotlin
    @Test fun `the CarPlay box switch is off by default and a save writes it only when changed`() {
        val settings = newSettings()
        assertFalse(settings.carPlayBoxEnabled)
        val copy = SettingsPendingCopy()
        copy.loadFrom(settings)
        assertFalse(copy.differsFrom(settings))
        copy.carPlayBoxEnabled = true
        assertTrue(copy.differsFrom(settings))
        copy.carPlayBoxEnabled?.let { if (it != settings.carPlayBoxEnabled) settings.carPlayBoxEnabled = it }
        assertTrue(settings.carPlayBoxEnabled)
        copy.loadFrom(settings)
        assertFalse(copy.differsFrom(settings))
    }
```

**after（建议）**
```kotlin
    @Test fun `the CarPlay box switch is enabled by default and a save writes it only when changed`() {
        val settings = newSettings()
        assertTrue(settings.carPlayBoxEnabled)
        val copy = SettingsPendingCopy()
        copy.loadFrom(settings)
        assertFalse(copy.differsFrom(settings))
        copy.carPlayBoxEnabled = false
        assertTrue(copy.differsFrom(settings))
        copy.carPlayBoxEnabled?.let { if (it != settings.carPlayBoxEnabled) settings.carPlayBoxEnabled = it }
        assertFalse(settings.carPlayBoxEnabled)
        copy.loadFrom(settings)
        assertFalse(copy.differsFrom(settings))
    }
```

### 1.2 `carPlayNativeEnabled` 默认 `false → true`

- 文件：`app/src/test/java/com/andrerinas/openheadunit/main/SettingsPendingCopyTest.kt`
- 相关源码默认值：`app/src/main/java/com/andrerinas/openheadunit/utils/Settings.kt:1038-1040`
  ```kotlin
  var carPlayNativeEnabled: Boolean
      get() = prefs.getBoolean("carplay-native-enabled", true)
      set(value) { prefs.edit().putBoolean("carplay-native-enabled", value).apply() }
  ```
- 现状（测试第 180–196 行）：第 183 行 `assertFalse(settings.carPlayNativeEnabled)` 与新默认冲突；第 190 行翻到 `true` 后第 191 行 `differsFrom` 失败；第 193 行期望存储值为 `true`，而实际写入 `false`。

**before（180–196 行原样）**
```kotlin
    @Test fun `the native CarPlay switch is off by default and a save writes it only when changed`() {
        val store = HashMap<String, Any?>()
        val settings = newSettings(store)
        assertFalse(settings.carPlayNativeEnabled)
        val copy = SettingsPendingCopy()
        copy.loadFrom(settings)
        assertFalse(copy.differsFrom(settings))
        // The Save the screen runs: an unchanged switch writes no key, so the default stays live.
        copy.saveCarPlayNativeTo(settings)
        assertFalse(store.containsKey("carplay-native-enabled"))
        copy.carPlayNativeEnabled = true
        assertTrue(copy.differsFrom(settings))
        copy.saveCarPlayNativeTo(settings)
        assertEquals(true, store["carplay-native-enabled"])
        copy.loadFrom(settings)
        assertFalse(copy.differsFrom(settings))
    }
```

**after（建议）**
```kotlin
    @Test fun `the native CarPlay switch is enabled by default and a save writes it only when changed`() {
        val store = HashMap<String, Any?>()
        val settings = newSettings(store)
        assertTrue(settings.carPlayNativeEnabled)
        val copy = SettingsPendingCopy()
        copy.loadFrom(settings)
        assertFalse(copy.differsFrom(settings))
        // The Save the screen runs: an unchanged switch writes no key, so the default stays live.
        copy.saveCarPlayNativeTo(settings)
        assertFalse(store.containsKey("carplay-native-enabled"))
        copy.carPlayNativeEnabled = false
        assertTrue(copy.differsFrom(settings))
        copy.saveCarPlayNativeTo(settings)
        assertEquals(false, store["carplay-native-enabled"])
        copy.loadFrom(settings)
        assertFalse(copy.differsFrom(settings))
    }
```

### 1.3 已排查、无需改动的测试（结论记录）

下列测试均以**显式入参 / 显式 mock** 构造场景，不读取新默认值，不受默认值改动影响：

| 测试文件 | 说明 |
| --- | --- |
| `connection/usb/UsbAutoStartPolicyTest.kt` | 每次调用显式传 `autoStartOnUsb` / `connectOnPlugIn` / `listenForUsb`，未读默认。 |
| `connection/usb/UsbAttachPolicyTest.kt` | 显式布尔入参，无默认断言。 |
| `connection/wifi/modes/nativeaa/DriverPlatformPolicyTest.kt` | 显式传平台标志。 |
| `main/settings/SettingsFilterPolicyTest.kt:534-660` | 显式 `showsAndroidAuto` / `showsCarPlay`，不依赖默认平台。 |
| `main/OnboardingRestoreViewModelTest.kt:77-114` | 断言 `hasCompletedSetupWizard=false`、`onboardingVersion=0`，这两个默认未改，仍成立。 |
| `connection/usb/UsbManifestFilterTest.kt` | 已随新 USB 条目同步更新，见 P2-1。 |
| `host-audio/stubs/Settings.kt` | 极简桩类，无这五项默认值。 |

> 全仓 `app/src/test` 内未发现对 `projectionPlatform`、`autoStartOnBoot`、`autoStartOnUsb` 新默认值的直接断言；除 1.1/1.2 外无其他硬编码旧默认值的测试。

---

## P0-2 首启向导在 4.4.2 车机上阻塞进入 CarPlay

### 2.1 阻塞链路核对

- 启动路由：`app/src/main/java/com/andrerinas/openheadunit/main/MainActivity.kt:1777-1793`
  ```kotlin
  fun checkSetupFlow() {
      val appSettings = Settings(this)
      val wizardPending = appSettings.onboardingVersion < OnboardingActivity.CURRENT_ONBOARDING_VERSION
      if (wizardPending && !OnboardingActivity.deferredThisSession) {
          startActivity(Intent(this, OnboardingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      } else if (!wizardPending) {
          requestPermissions()
      }
      ...
  }
  ```
  全新安装 `onboardingVersion=0`（`Settings.kt:1651-1658`），`CURRENT_ONBOARDING_VERSION=2`（`OnboardingActivity.kt:1794`），必然进向导。

- 「稍后设置」被免责声明强制拦截：`OnboardingActivity.kt:923-935`
  ```kotlin
  private fun onDoItLater() {
      if (!settings.hasAcceptedDisclaimer) {
          step = STEP_SAFETY
          render()
          return
      }
      ...
  }
  ```
  首次进入 `hasAcceptedDisclaimer=false`（`Settings.kt:1638-1641`），不勾选免责声明复选框就无法退出向导（`OnboardingActivity.kt:415`：安全步骤 Next 仅在勾选后启用）。

- 连接类型步骤空选时禁用「下一步」：`OnboardingActivity.kt:457-469`
  ```kotlin
  connGroup.addOnButtonCheckedListener { group, _, _ ->
      ...
      settings.connectionModes = selected
      ...
      if (step == STEP_CONNECTION) nextBtn.isEnabled = selected.isNotEmpty()
  }
  ```
  全新安装 `connectionModes` 为空（`Settings.kt:1680-1688`，空集合来自 `UNSET` 迁移），该步骤必须先手动勾选 USB / WiFi 才能继续。
  注：底层 `UsbSelectionPolicy.usbSelected` 把「空集合」视为 USB 已选（`connection/usb/UsbSelectionPolicy.kt:15`），即自动连接本身不被空选择拒绝；卡住的只是向导 UI 的下一步按钮。

- 向导步骤集：`OnboardingStepPolicy.kt:24-31`，CARPLAY 平台下仅隐藏 Vehicle/GPS 两步，Platform、Connection、CarPlay、Video、Display、DPI、Appearance、Audio、Automation、Launcher、Permissions、Ready 仍依次展示。

### 2.2 建议方案（二选一，推荐方案 A）

**方案 A（推荐，最小侵入）：首次安装即落一份 CarPlay 场景的就绪默认值，使向导不再出现。**
在 `App.initUnlockedOnce()`（`App.kt:138` 起）首次构造 `Settings` 后，对全新安装播种：免责声明视为已接受、连接类型默认 USB、向导版本号置为当前。

`app/src/main/java/com/andrerinas/openheadunit/App.kt`

**before（138 行起原样）**
```kotlin
    private fun initUnlockedOnce() {
        if (unlockedInitDone) return
        unlockedInitDone = true
        val settings = Settings(this)
        settings.syncUsbConnectOnPlugInToDeviceStorage(this, settings.usbConnectOnPlugIn)
        Settings.syncAutoStartOnBootToDeviceStorage(this, settings.autoStartOnBoot)
        Settings.syncAutoStartOnUsbToDeviceStorage(this, settings.autoStartOnUsb)
        ...
    }
```

**after（建议）**
```kotlin
    private fun initUnlockedOnce() {
        if (unlockedInitDone) return
        unlockedInitDone = true

        // Root support
        component.suExecutor.register()
        if (Build.VERSION.SDK_INT >= 26)
            com.andrerinas.openheadunit.connection.wifi.scan.WifiScanControl.initialize(this)

        val settings = Settings(this) // Create a Settings instance
        AppLog.init(settings, this) // Initialize AppLog with settings for conditional logging

        // CarPlay 车机版：全新安装按 CarPlay 场景预置就绪默认值，跳过首启向导。
        // 已保存过配置的机器以本机已存值为准，不覆盖。
        if (!settings.hasCompletedSetupWizard && settings.onboardingVersion == 0) {
            settings.hasAcceptedDisclaimer = true
            if (settings.connectionModes.isEmpty()) {
                settings.connectionModes = setOf(Settings.ConnectionMode.USB)
            }
            settings.onboardingVersion = OnboardingActivity.CURRENT_ONBOARDING_VERSION
            settings.commit()
        }

        // Sync auto-start settings to device-protected storage so that
        // BootCompleteReceiver, UsbAttachedActivity, and AutoStartReceiver
        // can read them during locked boot (before user unlock)
        Settings.syncAutoStartOnBootToDeviceStorage(this, settings.autoStartOnBoot)
        ...
    }
```
> 注意：
> 1. `OnboardingActivity.CURRENT_ONBOARDING_VERSION` 在 `app` 模块内，`App.kt` 同模块可直接引用；若担心 `App` 与向导的循环依赖，可在 `Settings.kt` 内定义同名常量并由向导引用。
> 2. 该方案会让首启跳过 Display/Audio 等个性化步骤；盒子场景使用默认 DPI/显示参数，符合「开箱即偏 CarPlay」目标。如需保留手动调参入口，用户可从设置页再次进入向导/对应设置项。
> 3. `settings.commit()` 为既有同步落盘方式（见 `Settings.kt:1636-1646` 注释），避免车机强杀进程丢失播种结果。

**方案 B（备选）：保留向导，但放宽两处强制阻塞。**
- B1：`OnboardingActivity.kt:923-935`，未接受免责声明时也允许 `onDoItLater` 退出（仅在用户主动点「下一步」时才强制勾选）。
- B2：`OnboardingActivity.kt:468`，连接类型空选时不禁用 Next（与 `UsbSelectionPolicy`「空集合=USB」语义对齐）。

> 方案 B 改动面触及上游向导交互逻辑，回归风险高于方案 A；建议优先 A。

### 2.3 首启其他权限/页面对齐核对（结论）

- **运行时权限**：API 19 尚无运行时权限模型（安装期授予），`AppPermissions` 已按 SDK 过滤（`utils/AppPermissions.kt:100-120`），`ActivityCompat.requestPermissions` 在 4.4.2 上为空操作，不会卡住首启。
- **悬浮窗/后台弹出权限**：`SYSTEM_ALERT_WINDOW` 为安装期授予；悬浮按钮默认关闭（`Settings.kt:168-170`），首启不会跳悬浮窗授权页。
- **语言/地区选择页**：仅在向导 Welcome 页点语言按钮时弹窗（`OnboardingActivity.kt:1068-1084`），不自动阻塞。
- **平台选择页**：CARPLAY 已预选（`OnboardingActivity.kt:422-428`），不阻塞。
- **存储权限**：CarPlay 身份文件导入在 API 19 走本地兜底分支（`OnboardingActivity.kt:1699-1707`），首启不强制申请。

---

## P0-3 4.4.2 只能发布 `github` flavor

- 文件：`app/build.gradle.kts:121-128`
  ```kotlin
  productFlavors {
      github {
          dimension = "buildType"
          minSdk = 16
      }
      playstore {
          dimension = "buildType"
          minSdk = 21
      }
  }
  ```
- 风险：`playstore` flavor minSdk=21，API 19（4.4.2）设备系统不允许安装；若发布脚本/CI 误出 playstore 包，车机首装即失败。
- 处置（建议）：在发布说明与 CI 构建任务中固化「4.4.2 车机包 = `github` flavor + release 签名」；本项为发布流程约束，源码无需改动。构建命令示例：
  ```
  ./gradlew :app:assembleGithubRelease
  ```
  （实际 task 名以 AGP 生成的 flavor 化 task 为准，构建时复验。）

---

# 二、P1 建议优化

## P1-1 `Settings.kt` 投影平台过时注释

- 文件：`app/src/main/java/com/andrerinas/openheadunit/utils/Settings.kt:1711-1715`（`ProjectionPlatform` 枚举 KDoc）
- 问题：注释仍写「旧设备默认 BOTH、其余默认 ANDROID_AUTO」，与新默认 `CARPLAY` 不符。

**before**
```kotlin
    /**
     * Which projection platform(s) the user uses. Drives which settings, wizard steps, and
     * background listeners are active. Migrated once: existing users with CarPlay already enabled
     * default to [ProjectionPlatform.BOTH], everyone else to [ProjectionPlatform.ANDROID_AUTO].
     */
```

**after（建议）**
```kotlin
    /**
     * Which projection platform(s) the user uses. Drives which settings, wizard steps, and
     * background listeners are active. Fresh installs default to [ProjectionPlatform.CARPLAY];
     * an earlier saved value is kept as stored.
     */
```

## P1-2 开机自启的依赖与前提（需文档/提示，源码自洽）

- 接收器已声明：`AndroidManifest.xml:431-457`
  ```xml
  <receiver
      android:name=".app.BootCompleteReceiver"
      android:exported="true"
      android:directBootAware="false">
      <intent-filter>
          <action android:name="android.intent.action.BOOT_COMPLETED" />
          ...
  ```
- 接收器逻辑：`app/BootCompleteReceiver.kt:18-105`，条件 `Settings.isAutoStartOnBootEnabled(context)`（`Settings.kt:2609-2616`，新默认 `true`），满足后 `ContextCompat.startForegroundService` 拉起 `AapService`。
- 需向用户说明的前提（4.4.2 系统行为）：
  1. **首次安装后必须手动打开过一次应用**：Android 只在应用被启动过后才向其投递 `BOOT_COMPLETED`；全新装完未打开，重启不会自启。
  2. 若车机装有任务杀手/省电白名单，需把本应用加入白名单；被 force-stop 的应用收不到开机广播。
  3. 作为默认 Home 启动器可显著提高后台存活率（`enableCarLauncher` 默认 `false`，`Settings.kt:158-160`）；盒子场景如需断电即进入 CarPlay，可在设置中开启 Car Launcher 模式。
- 建议：在《使用说明》「开机自启」小节补充上述三条；代码层无需改动。

## P1-3 盒子模式 USB 接入流程核对与注意点

- 附件拉起：`AndroidManifest.xml:164-179`（`USB_DEVICE_ATTACHED` + `UsbPermissionResultReceiver`）；`UsbAttachedActivity.kt:299-323`。
- 分流顺序（`connection/usb/UsbLauncherManager.kt:838-852`）：先盒子（`CarPlayBoxPolicy.isBox`）→ 再 iPhone（`IphoneUsbPolicy`）→ 最后 Android Auto。
- 盒子判定：`connection/carplaybox/CarPlayBoxPolicy.kt:20-50`，识别 `VID 0x1314` + PID `0x1520/0x1521`，且接口形态/描述符满足盒子条件；`1521` 裸形态若无厂商/产品名等描述符会被判为非盒子（`UsbDeviceIdentityPolicy.kt:156-172`），退回 AA 路径。
- 首启接入体验：
  1. 盒子插入后系统弹 USB 权限框 → 授权后 `UsbAttachedActivity` 转交服务（`handOffBoxToService`，`UsbAttachedActivity.kt:299-323`）；`CarPlayBoxPolicy.handOff` 在 `carPlayBoxEnabled=true`、`connectOnPlugIn=true`、未黑名单、未在运行时直接拉起，无需先在列表点「连接」。
  2. 设备列表自动发现：服务扫描已接设备后由 `handleCarPlayBox` 上屏（`UsbLauncherManager.kt:744-785`）；无需手动刷新。
  3. 注意：`1521` 裸盒子存在描述符歧义，个别厂商盒子若被策略误判为手机，需要在真机上抓 `UsbDeviceIdentityPolicy` 日志核对。

## P1-4 原生/无线 CarPlay 的 MFi 身份提示需补到主页入口

- 现状（已有提示，不缺）：
  - 字符串：`res/values/strings.xml:1789` `carplay_native_description`（「Experimental. iOS 17 and an MFi chip or your Apple identity」）、`1800` `carplay_native_unavailable_signer`（「Needs an MFi chip or your own Apple identity」）。
  - 向导 CarPlay 步骤：`OnboardingActivity.kt:1647-1681`，无身份时原生开关禁用并显示状态；签名方选择策略 `CarPlaySignerPolicy.kt:14-22`。
  - 附着检查：`CarPlayNativeAndroid.kt:164-190`，无 chip/Link/文件身份时拒绝原生会话并记录日志。
- 缺口：主页 / USB 列表 / 无线入口没有面向普通用户的一句话说明「未内置 MFi 身份时，原生无线 CarPlay 不可用；盒子模式不受此限制」。
- 建议（P1，可选）：在主页 CarPlay 状态区或原生 CarPlay 设置卡片补一条只读说明（复用现有 `carplay_native_unavailable_signer` 字符串即可）；不要引入 API >19 的调用。

## P1-5 更新检查仍指向上游仓库（fork 场景）

- 文件：`utils/UpdateChecker.kt:82-83`
  ```kotlin
  private const val GITHUB_RELEASES_API = "https://api.github.com/repos/andreknieriem/open-headunit/releases?per_page=5"
  const val GITHUB_RELEASES_WEB = "https://github.com/andreknieriem/open-headunit/releases"
  ```
- 问题：本衍生版版本号 `4.4.2`，与上游 4.3.x 版本号体系不同；继续轮询上游 releases，可能误报「可更新」或把上游包当作本版更新。
- 建议：fork 正式发版后，把 API/Web 地址改为本衍生版 Release 仓库；若暂不提供 OTA，可在 `check()` 入口按 `BuildConfig.FLAVOR` 或配置开关关闭检查。
- 附注：`UpdateLinkPolicy` / 测试 `UpdateLinkPolicyTest.kt` 内的旧包名断言为链接策略夹具，与本项独立，不影响启动。

## P1-6 依赖最低 API / desugaring / multidex 需在 API 19 首构建复验（上游既有，非本次引入）

- 构建配置：`app/build.gradle.kts:98-104, 253, 279-305`
  - minSdk 16；`multiDexEnabled=true`；`androidx.multidex:multidex:2.0.1`；`coreLibraryDesugaring com.android.tools:desugar_jdk_libs:2.1.5`。
  - 关键依赖：`com.google.android.material:material:1.10.0`、`androidx.appcompat:appcompat:1.6.1`、`androidx.core:core-ktx:1.12.0`、`androidx.activity:activity-ktx:1.8.2`、`androidx.fragment:fragment-ktx:1.6.2`、`androidx.navigation:navigation-*:2.3.5`。
- 核对结论：
  1. **未引入 Compose**（全仓无 `androidx.compose` 依赖/代码），不存在 Compose minSdk 21 的硬阻塞。
  2. Material3 主题由 material AAR 自带资源提供，可在 API 19 加载；`styles.xml:30` `AppTheme` 父主题 `Theme.Material3.DayNight.NoActionBar` 不依赖框架 API。
  3. 需首构建/真机确认：上述 AndroidX AAR 自身声明的 minSdk 是否与 minSdk 16 冲突（AGP 依赖 minSdk 校验）；`desugar_jdk_libs 2.x` 的支持下限；`android.ndk.suppressMinSdkVersionError=21`（`gradle.properties:12`）表示原生库按 API 21 基线压制过，armeabi-v7a `.so` 在 4.4.2 上能否加载需真机验证（`app/src/main/jniLibs/armeabi-v7a/` 已打包 libusb/ffmpeg 等）。
  4. dex 基线已在 `app/dex-api-baseline.txt` 标注 API 19/24 守卫调用；原生库目录 `app/src/main/cpp/` 产物为预编译 `.so`。
- 处置：这部分与上游基线一致，属既有风险；首构建时若出现「依赖 minSdk 高于应用 minSdk」的 lint/构建错误，再按需下调依赖版本或上调 minSdk（目标设备 API 19，不可上调到 21）。

---

# 三、P2 无问题项（已核对自洽）

## P2-1 USB 设备过滤器：XML / Kotlin / 单测三者一致

- 过滤器条目：
  - `app/src/main/res/xml/usb_device_filter.xml`（16 条：3× Google AOA、2× 盒子 `0x1314:0x1520/0x1521`、Apple 厂商 `1452`、接口类/厂商类若干、2× `21325`、`13407`、`255/79/68`）。
  - `connection/usb/UsbManifestFilter.kt:20-38` `ENTRIES` 与 XML 逐条对应。
  - `connection/usb/UsbManifestFilterTest.kt:16-33` 校验「Kotlin 集合 == XML 解析集合」「无重复条目」；`75-79` 断言盒子 `0x1314:0x1520/0x1521` 与 Apple `0x05AC` 命中。
- 编号写法：
  - XML 与 Kotlin/测试均使用**十进制**（如 `0x18D1=6353`、`0x1314=4884`、`0x1520=5408`、`0x05AC=1452`）。Android 4.4.2 的过滤器解析与现有测试 `.toInt()` 均按十进制解析；**不需要、也不应改成 `0x` 十六进制**（测试 `attr(...)?.nodeValue?.toInt()` 不支持 `0x` 前缀）。
  - 仅厂商 VID 无 PID 的条目（`1452`）在 Kotlin 为 `Entry(vendorId=1452)`，XML 省略 `product-id`，语义一致。
- 夹具：`UsbDeviceFixtures.kt` 中 `boxStock1520/boxStock1521/carlinkitCcpa` 与策略测试（`CarPlayBoxPolicyTest.kt:18-51`）相互对应。

## P2-2 包名与组件/Authority/Intent 同步情况

- `applicationId=com.carplay.kitkat`（`app/build.gradle.kts:97`），`namespace=com.andrerinas.openheadunit`（`app/build.gradle.kts:13`）。
- 清单内相对类名（`.App`、`.main.MainActivity` 等）按 **namespace** 解析，与实际代码包一致，未因改 applicationId 而失配。
- FileProvider：
  - 清单 authority 动态化：`AndroidManifest.xml:524-532` `${applicationId}.fileprovider`。
  - 代码取值：`utils/LogExporter.kt:519`、`main/SettingsFragment.kt:4010` 均为 `FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)`，运行时即 `com.carplay.kitkat.fileprovider`，与清单一致。
- Shizuku provider：`AndroidManifest.xml:519-523` `${applicationId}.shizuku`；服务组件名使用 `BuildConfig.APPLICATION_ID` + 类名（`WifiScanControl.kt:54`、`SUExecutor.kt:292`），动态一致。
- 快捷方式：`res/xml/shortcuts.xml` 7 处 `android:targetPackage` 已改为 `com.carplay.kitkat`；`targetClass` 用全限定名 `com.andrerinas.openheadunit.main.AutomationActivity`（代码包未变，匹配）。
- 广播 action / 权限：见 P2-3，旧包名字符串为跨应用契约，自洽。
- ProGuard keep 规则按旧代码包名 `com.andrerinas.openheadunit.**`（`app/proguard-project.txt:25-36`），代码包未变，规则仍命中，无需改。

## P2-3 旧包名 `com.andrerinas.headunitrevived` 残留清单（分类）

| 位置 | 内容 | 分类 | 处置建议 |
| --- | --- | --- | --- |
| `AndroidManifest.xml:64` | `<permission android:name="com.andrerinas.headunitrevived.permission.NAVIGATION_UPDATE"/>` | **无害/可选** | 与 `HeadUnitIntent.BROADCAST_PERMISSION` 同源同串，收发两侧一致；属不解析到 applicationId 的内部命名空间标识符。若改，必须两处同步改。 |
| `contract/.../HeadUnitIntent.kt:15,25,35,45,55,113,182,321` | `HeadUnit.packageName` 派生 action 前缀与权限名 | **无害/可选** | 上游遗留的跨应用广播契约（第三方自动化/导航应用按此 action 对接）；保留可维持契约兼容。fork 若不对外暴露该契约，可统一替换为新 applicationId 派生串。 |
| `app/src/test/.../AapServiceReverseReplayTest.kt`、`NavigationUpdateSharePolicyTest.kt`、`AutomationOutputPolicyTest.kt`、`UpdateLinkPolicyTest.kt` | 测试夹具中的旧 appId 字符串 | **无害** | 仅测试断言用，不进发布包；不影响首启。 |
| `app/src/main/AndroidManifest.xml` 内 deep link scheme `headunit://`、`main/AutomationActivity.kt:20,42` `headunit://connect …` | 内部自定义 scheme | **无害** | 自定义 scheme 标识符，与 applicationId 无关。 |
| `UpdateChecker.kt:82-83`、`AboutFragment` 上游 GitHub 链接 | 上游仓库 URL | **P1-5** | 见 P1-5，属更新来源而非包名残留。 |

> 结论：**没有「必须改」的旧包名残留**；不存在硬编码旧 applicationId 导致组件名/Authority 失配的问题。

## P2-4 盒子通道与原生通道不会争抢同一 USB 设备

- 分流依据 VID：盒子 `0x1314`（`CarPlayBoxPolicy.kt:21`），iPhone/Apple `0x05AC`（`IphoneUsbPolicy.kt:8`、`UsbDeviceIdentityPolicy.kt:50`）。
- 扫描顺序：盒子优先 → 原生 iPhone → AA（`UsbLauncherManager.kt:838-852`）；一个设备只被一个 manager 持有，不存在两个通道同时 claim 同一 USB 端点。
- 盒子默认开 + 原生默认开不构成 USB 总线冲突；唯一歧义是 P1-3 提到的 `1521` 裸形态描述符判定。

## P2-5 签名配置自洽

- `key.properties`：`storeFile=../carplay-release.jks`、`storePassword=carplay442`、`keyAlias=carplay`、`keyPassword=carplay442`（相对 `app/` 模块，由 `rootProject.file`/`file()` 解析到仓库根）。
- 密钥库核验：`carplay-release.jks`（PKCS12）内含 1 条私钥，别名 `carplay`，与配置一致；证书有效期至 2056 年。
- 构建脚本：`app/build.gradle.kts:138-169` 读取 `key.properties` 注入 release 签名；缺省回退 `keystore.jkc` 路径不影响发布签名。
- 提醒：`carplay-release.jks`、`key.properties` 属敏感文件，勿提交公开仓库（纳入 `.gitignore`）。

## P2-6 其他已核对项

- 多 dex：`multiDexEnabled=true` + multidex 2.0.1，`multidex-config.pro` 保留启动期必要类；API 19 走 multidex 加载链，配置方向正确。
- 通知渠道：API 26 以下建渠道逻辑已按 SDK 守卫（`App.kt:91-110`），4.4.2 不触碰 `NotificationChannel`。
- Conscrypt/TLS 1.2：`ConscryptInitializer.kt` 按 `SDK_INT < 21` 分支，API 19 走 Conscrypt + 自带根证书，无 API 21+ 直调。
- 前台服务：`ContextCompat.startForegroundService` 在低版本回退 `startService`，服务 `onCreate` 内 `startForeground`，无 API 26+ 硬依赖。
- 原生库：`jniLibs/armeabi-v7a`、`arm64-v8a`、`x86` 均有产物；4.4.2 32 位 ARM 车机匹配 `armeabi-v7a`（加载兼容性见 P1-6）。
- 配置文件 `project.properties` 为遗留 Ant 文件，不参与 AGP 构建，无影响。

---

# 四、附：本次魔改改动文件与审查结论对照

| 魔改文件 | 审查结论 |
| --- | --- |
| `app/build.gradle.kts`（applicationId/versionCode/versionName） | 包名/版本自洽；P0-3 固化 flavor；P1-6 依赖基线待真机复验。 |
| `res/values/strings.xml`、`values-zh-rCN/strings.xml`、`values-zh-rTW/strings.xml` | 应用名本地化自洽；manifest `@string/title` 引用正确。 |
| `res/xml/shortcuts.xml` | `targetPackage` 已同步；`targetClass` 与代码包一致（P2-2）。 |
| `utils/Settings.kt`（五项默认值 + 静态镜像读取） | 默认值自洽；两处静态读取（2616/2763 行）已同步；P1-1 过时注释待改；单测影响见 P0-1。 |
| `res/xml/usb_device_filter.xml` + `UsbManifestFilter.kt` + `UsbManifestFilterTest.kt` | 三者一致，十进制写法正确（P2-1）。 |
| `carplay-release.jks` + `key.properties` | 签名自洽（P2-5）；注意敏感文件不入库。 |

## 未完成 / 需主代理在构建后复验的事项

1. 应用 P0-1 两处测试补丁后，跑 `:app:testGithubDebugUnitTest`（或对应 flavor 测试 task）确认全绿。
2. 首构建（github release）时核对依赖 minSdk / desugaring / 原生库在 API 19 的表现（P1-6）。
3. 真机复验：开机自启前提、盒子 `1521` 描述符判定、原生 CarPlay 无身份时的拒绝路径（P1-2/P1-3/P1-4）。
