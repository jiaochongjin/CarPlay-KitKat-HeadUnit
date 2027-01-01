# 原生 CarPlay 路径取证报告（4.4.2 车机版）

- 取证对象：`carplay-442/app/src/main`（Kotlin/Java 源码，只读，未运行 Gradle、未改源码）
- 主路径：**原生无线 CarPlay**（`connection/carplaynative/wireless/`）；有线路径仅作保留性简述。
- 每条给出「结论一句话 + 文件:行号 + ≤5 行摘录」；行号均经 `grep -n` 核对。
- 配套兼容性结论见 `reports/api19-audit.md`，本报告只做代码路径取证。

---

## 一、原生无线 CarPlay 主线

### 1.1 启动入口与前置条件

**结论：无线管理器由 `AapService` 懒加载创建；启动判定要求「平台显示 CarPlay + Wi-Fi 显示 + `CarPlayNativeWiring.enabled()`（含签名身份）」三者同时满足，服务创建时与设置/向导/首页按钮均可触发 `startCarPlayWireless`。**

- 服务内懒加载（无线管理器，低于 API 17 由 wiring 返回 null）：`aap/AapService.kt:340-349`
  ```kotlin
  private val carPlayWirelessLazy = lazy {
      CarPlayNativeWiring.wirelessManager(
          this,
          aaSessionLive = { commManager.isConnected || commManager.connectionState.value is CommManager.ConnectionState.Connecting },
          onRaiseScreen = { serviceScope.launch(Dispatchers.Main) { raiseCarPlayNative() } },
      )?.also {
          watchCarModeSource(it.phase)
          it.onUserStop = { carPlayWirelessOwed = null }
      }
  }
  ```
- 启动前置判定：`aap/AapService.kt:1567-1570`
  ```kotlin
  private fun carPlayWirelessWanted(): Boolean {
      val settings = App.provide(this).settings
      return settings.showsCarPlay() && settings.showsWifi() && CarPlayNativeWiring.enabled(this)
  }
  ```
- 服务创建即尝试启动（LAUNCH 触发）：`aap/AapService.kt:1563`
  ```kotlin
  startCarPlayWireless(StartTrigger.LAUNCH)
  ```
- 启动调度入口：`aap/AapService.kt:1578-1591`（wanted 检查 → IO 协程加锁 → `stepCarPlayWireless`；`Step.START/RESTART` 才 `manager.start()`，见 `:1595-1620`）
  ```kotlin
  fun startCarPlayWireless(trigger: StartTrigger, linkChanged: Boolean = false) {
      if (isDestroying) return
      if (!carPlayWirelessWanted()) {
          carPlayWirelessOwed = null
          AppLog.i("AapService: wireless CarPlay ${Step.CLOSE}, not wanted (trigger=$trigger)")
          carPlayWirelessManagerIfMade?.close()
          return
      }
      serviceScope.launch(Dispatchers.IO) {
          synchronized(carPlayWirelessStartLock) { stepCarPlayWireless(trigger, linkChanged) }
      }
  }
  ```
- 向导完成后触发（USER）：`main/OnboardingActivity.kt:933`、`:1057`
  ```kotlin
  AapService.instance?.startCarPlayWireless(StartTrigger.USER)
  ```
- 设置页改动触发：`main/SettingsFragment.kt:879`（链路变更）、`:3682`、`:3882`、`:4110`、`:4246`（身份导入成功后）
  ```kotlin
  AapService.instance?.startCarPlayWireless(StartTrigger.USER, carPlayLinkChanged)
  ```
- 首页按钮直连（见 §4）：`main/HomeFragment.kt:1936`、`:3222`

### 1.2 蓝牙 RFCOMM iAP2 监听

**结论：无线 CarPlay 通过经典蓝牙 RFCOMM 注册两条 iAP2/CarPlay 服务记录（Apple iAP2 00000000-deca-fade-deca-deafdecacaff、CarPlay ec884348-…），服务端 accept 循环接收 iPhone 连接；另有主动拨号到指定已配对 MAC 的路径。**

- 监听方法与服务记录：`connection/carplaynative/wireless/CarPlayBluetoothIap2.kt:60-67`
  ```kotlin
  val iap2 = adapter.listenUsingRfcommWithServiceRecord("iAP2Link", UUID_IAP2_ACCESSORY)
  val cp = adapter.listenUsingRfcommWithServiceRecord("CarPlay", UUID_CARPLAY_SERVICE)
  iap2Server = iap2
  carPlayServer = cp
  Thread({ acceptLoop(iap2, isIap2 = true) }, "carplay-bt-iap2").apply { isDaemon = true; start() }
  Thread({ acceptLoop(cp, isIap2 = false) }, "carplay-bt-ctrl").apply { isDaemon = true; start() }
  ```
- accept 循环：`connection/carplaynative/wireless/CarPlayBluetoothIap2.kt:114-138`
  ```kotlin
  private fun acceptLoop(server: BluetoothServerSocket, isIap2: Boolean) {
      while (running.get()) {
          val sock = try { server.accept() } catch (e: IOException) { ...; return }
          val remote = sock.remoteDevice
          ...
      }
  }
  ```
- 三个 UUID（iAP2 配件 / 主动拨号 iAP2 / CarPlay 控制通道）：`CarPlayBluetoothIap2.kt:140-148`
  ```kotlin
  val UUID_IAP2_ACCESSORY: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacaff")
  val UUID_IAP2_DEVICE: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacafe")
  val UUID_CARPLAY_SERVICE: UUID = UUID.fromString("ec884348-cd41-40a2-9727-575d50bf1fd3")
  ```
- 主动拨号到指定 iPhone：`CarPlayBluetoothIap2.kt:78-97`（`device.createRfcommSocketToServiceRecord(UUID_IAP2_DEVICE)` → `sock.connect()`）
- 管理器侧蓝牙启动/探针：`CarPlayWirelessManager.kt:304-316`（`BluetoothAdapter.getDefaultAdapter()` → 构造 `CarPlayBluetoothIap2` → `bt.start()` → `startBondedProbe`）；显式拨号入口 `CarPlayWirelessManager.kt:188-226`（`connectToPhone(mac)`）。

### 1.3 Wi-Fi 链路（WIFI_DIRECT / NAMED_NETWORK）

**结论：无线链路分两种枚举——`WIFI_DIRECT(0)`（车机作为 P2P Group Owner，默认）与 `NAMED_NETWORK(1)`（车机已在某 WPA2 网络上，仅观测不主动加网）；链路 SSID/密码/IPv4 由策略选出后随 iAP2 0x5703 / 0x4301 下发给 iPhone。**

- 链路枚举与默认值：`connection/carplaynative/wireless/CarPlayWirelessLink.kt:4-16`
  ```kotlin
  enum class CarPlayWirelessLink(val id: Int) {
      WIFI_DIRECT(0),
      NAMED_NETWORK(1);
      companion object {
          val DEFAULT = WIFI_DIRECT
          fun byIdOrDefault(id: Int): CarPlayWirelessLink = entries.firstOrNull { it.id == id } ?: DEFAULT
      }
  }
  ```
- 启动时按链路选择 Wi-Fi：`CarPlayWirelessManager.kt:246-251`
  ```kotlin
  val wifi = if (config.link == CarPlayWirelessLink.WIFI_DIRECT) {
      startLocalHotspotIfSupported()
      waitForWifiNetwork().also { if (it == null) stopLocalHotspot() }
  } else {
      waitForNamedNetwork(config)
  }
  ```
- WIFI_DIRECT：复用已有组，否则两参 `createGroup` 创建组（无 band/frequency 强制，详见 §2）：`CarPlayWirelessManager.kt:606-634`
  ```kotlin
  ownsP2pGroup = true
  mgr.createGroup(
      ch,
      object : WifiP2pManager.ActionListener {
          override fun onSuccess() { Thread({ ... mgr.requestGroupInfo(ch) { g -> ... } }, "carplay-p2p-wait")... }
          override fun onFailure(reason: Int) { ... readGroup() }
      },
  )
  ```
  - P2P 句柄初始化（`WIFI_P2P_SERVICE` + `initialize`）：`:525-535`；复用已有组 `requestGroupInfo`：`:538-558`；停止本地热点 `:644-657`。
- NAMED_NETWORK：**只观测当前已连站点/接口，不调用 `addNetwork/enableNetwork` 主动加网**（全目录 grep 无 `addNetwork`/`enableNetwork`）：`CarPlayWirelessManager.kt:668-685`、`:695-707`
  ```kotlin
  private fun waitForNamedNetwork(config: LinkConfig): WifiNetworkInfo? {
      var refusal = CarPlayWirelessLinkPolicy.Refusal.NO_ADDRESS
      repeat(15) {
          when (val pick = resolveNamedNetwork(config)) {
              is CarPlayWirelessLinkPolicy.Pick.Use -> return namedNetworkInfo(pick)
              is CarPlayWirelessLinkPolicy.Pick.Refuse -> { ... return null }
          }
          try { Thread.sleep(300) } catch (_: InterruptedException) { return null }
      }
      ...
  }
  ```
  ```kotlin
  val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
  val info = runCatching { wifiManager?.connectionInfo }.getOrNull()
  val stationSsid = CarPlayWirelessLinkPolicy.stationSsid(info?.ssid)
  val stationIpv4 = info?.let { CarPlayWirelessLinkPolicy.ipv4Text(it.ipAddress) }
  return CarPlayWirelessLinkPolicy.pick(config.ssid, config.password, stationSsid, stationIpv4, interfaces)
  ```
- 选择结果封装（SSID/密码/IPv4/信道）：`CarPlayWirelessManager.kt:711-719`
  ```kotlin
  private fun namedNetworkInfo(pick: CarPlayWirelessLinkPolicy.Pick.Use): WifiNetworkInfo {
      val ipv4 = InetAddress.getByName(pick.ipv4) as Inet4Address
      ...
      AppLog.i("CarPlayWireless: named network '${pick.ssid}' on ${pick.interfaceName} (${pick.ipv4}, ch=$channel)")
      return WifiNetworkInfo(ipv4, listOf(pick.ipv4), pick.ssid, pick.passphrase, channel)
  }
  ```
- iAP2 连接后重取 Wi-Fi 并交给 runner：`CarPlayWirelessManager.kt:421-446`（`networkFor(config.link, ::resolveWifiNetwork) { currentNamedNetwork(config) }` → `WirelessIap2Runner(wifi = wifi, ...)`）
- 策略拒绝项（无密码/无 SSID/不在该网/无地址/iPhone 热点）：`CarPlayWirelessLink.kt:31-37`、`:49-68`
  ```kotlin
  enum class Refusal(val line: String) {
      NO_PASSWORD("CarPlayWireless: named network has no password; iOS needs a WPA2 network"),
      NO_SSID("CarPlayWireless: named network has no name and Android does not tell the joined one"),
      NOT_ON_NETWORK("CarPlayWireless: this unit is on no network with the given name and has no hotspot up"),
      NO_ADDRESS("CarPlayWireless: named network chosen but WiFi has no IPv4 address yet"),
      IPHONE_HOTSPOT("CarPlayWireless: the unit is on an iPhone Personal Hotspot; CarPlay cannot use the iPhone's own hotspot"),
  }
  ```
  - 无密码拒绝行：`CarPlayWirelessLink.kt:50` `if (password.isEmpty()) return Pick.Refuse(Refusal.NO_PASSWORD)`
- 设置键定义（默认值）：`utils/Settings.kt:1043-1055`
  ```kotlin
  var carPlayWirelessLink: CarPlayWirelessLink
      get() = CarPlayWirelessLink.byIdOrDefault(prefs.getInt("carplay-wireless-link", -1))
      set(value) { prefs.edit().putInt("carplay-wireless-link", value.id).apply() }
  var carPlayNetworkSsid: String
      get() = prefs.getString("carplay-network-ssid", "") ?: ""
      set(value) { prefs.edit().putString("carplay-network-ssid", value).apply() }
  var carPlayNetworkPassword: String
      get() = prefs.getString(KEY_CARPLAY_NETWORK_PASSWORD, "") ?: ""
      set(value) { prefs.edit().putString(KEY_CARPLAY_NETWORK_PASSWORD, value).apply() }
  ```
  密码常量：`utils/Settings.kt:2547` `const val KEY_CARPLAY_NETWORK_PASSWORD = "carplay-network-password"`

### 1.4 mDNS / Bonjour 响应

**结论：纯 Kotlin 实现的 mDNS 响应器，在活动 Wi-Fi/AP IPv4 上广播 `_airplay._tcp.local`（PTR/SRV/TXT/A），并解析 iPhone 的 `_carplay-ctrl._tcp.local` 通告；未使用 `_raop._tcp` 注册。**

- 服务类型与用途说明：`connection/carplaynative/wireless/CarPlayMdnsResponder.kt:18-21`、`:308-310`
  ```kotlin
  * Pure-Kotlin mDNS / Bonjour responder for Wireless CarPlay (`_airplay._tcp.local`, UDP 5353, 224.0.0.251).
  * ... answers incoming mDNS queries, and parses `_carplay-ctrl._tcp.local` announcements sent by the iPhone.
  const val SERVICE_TYPE = "_airplay._tcp.local"
  private const val DNS_SD_SERVICES = "_services._dns-sd._udp.local"
  private const val CARPLAY_CTRL_SUFFIX = "._carplay-ctrl._tcp.local"
  ```
- 启动（绑定多播套接字 + 守护线程）：`CarPlayMdnsResponder.kt:72-92`；被管理器启动：`CarPlayWirelessManager.kt:287-302`
  ```kotlin
  responder.start()
  mdns = responder
  ```
- 收到 iPhone 服务回调：`CarPlayWirelessManager.kt:297-299`
  ```kotlin
  onPhoneService = { svc ->
      AppLog.i("CarPlayWireless: discovered iPhone mDNS service ${svc.instanceName} at ${svc.address.hostAddress}:${svc.port}")
  },
  ```

### 1.5 AirPlay 服务与会话分支

**结论：无线侧 AirPlay 由 `AirPlayServer` 监听 TCP 7000（占用失败则回退随机端口），accept 后进入 iAP2 会话；会话状态通过 `WirelessAirPlayEvents` 回写管理器。**

- 服务构造与端口：`connection/carplaynative/airplay/AirPlayServer.kt:31-39`、`:86-93`
  ```kotlin
  fun start(): Int {
      check(!closed.get() && server == null) { "AirPlayServer is single use" }
      val listening = resources.track(
          try { sockets.bindTcp(7000, 2) } catch (_: IOException) { sockets.bindTcp(0, 2) },
      )
      server = listening
      resources.spawn("carplay-airplay-accept") { acceptLoop(listening) }
      return listening.localPort
  }
  ```
- 管理器组装 AirPlay（身份/配对/签名/音视频槽位/监听回调）：`CarPlayWirelessManager.kt:270-283`
  ```kotlin
  val airPlay = AirPlayServer(
      bindAddress = wildcard,
      info = CarPlayNativeInfo.config(product, macText, width, height, densityDpi(), options(), wireless = true),
      identity = identity,
      pairings = storage.pairings(),
      signer = signer,
      video = video,
      audio = audio,
      listener = WirelessAirPlayEvents(),
      ...
  )
  airPlayPort = airPlay.start()
  ```
- 会话事件回调（控制连接接受/控制连接/视频尺寸/开始推流/Return-to-Car）：`CarPlayWirelessManager.kt:451-488`（`WirelessAirPlayEvents`）
- 无线 iAP2 runner（MFi 认证 + Identification + VehicleInfo + WiFiInformation 0x5703 + StartSession 0x4301）：`CarPlayWirelessManager.kt:814`（`WirelessIap2Runner`）、`:824`（`wifi: WifiNetworkInfo`）、`:936`（`REQUEST_WIFI_INFORMATION` → `sendWifiInformation()`）、`:994-1017`
  ```kotlin
  private fun sendWifiInformation() {
      AppLog.i("CarPlayWireless: sending WiFiInformation (ssid='${wifi.ssid}', ch=${wifi.channel})")
      sendFrame(Iap2Messages.wifiInformation(wifi.ssid, wifi.passphrase, wifi.channel))
  }
  ```
  ```kotlin
  val msg = Iap2Messages.StartWirelessSession(
      addresses = wifi.addresses, port = airPlayPort, ssid = wifi.ssid,
      passphrase = wifi.passphrase, deviceIdentifier = deviceIdMac,
      publicKey = publicKeyHex, sourceVersion = "320.17", channel = wifi.channel,
  )
  ```
- 0x5703 帧组装（SSID=字段1，密码=字段2，WPA2=u8(3,2)；无密码 Open=0）：`connection/carplaynative/iap2/Iap2Messages.kt:149-162`
  ```kotlin
  fun wifiInformation(ssid: String, passphrase: String?, channel: Int? = null): Iap2Frame =
      Iap2Csm.build(WIFI_INFORMATION) {
          string(1, ssid)
          if (!passphrase.isNullOrEmpty()) { string(2, passphrase); u8(3, 2) } else { u8(3, 0) }
          if (channel != null && channel in 1..255) { u8(4, channel) }
      }
  ```
- 0x4301 协议常量：`Iap2Messages.kt:40-41`（`REQUEST_WIFI_INFORMATION=0x5702`、`WIFI_INFORMATION=0x5703`）；`StartWirelessSession` 类 `:165-173`。

> 说明：`CarPlayNativeManager` / `CarPlayNativeSession` 属有线路径（服务懒加载 `aap/AapService.kt:313-319`）；无线会话分支全部落在 `CarPlayWirelessManager` 内部的 `WirelessIap2Runner` 与 `WirelessAirPlayEvents`，两者无有线/无线互调分支。

---

## 二、2.4GHz / 车机热点适配依据

### 2.1 P2P 创建组不强制频段

**结论：`createGroup` 只传 `(Channel, ActionListener)` 两参，未设置 band/frequency/信道偏好，车机落 2.4GHz 还是 5GHz 由系统与射频决定；代码层无 5GHz 硬校验。**

- 两参创建组调用：`CarPlayWirelessManager.kt:606-634`（摘录见 §1.3），无 `WifiP2pConfig`、无 `groupOwnerBand`/频率参数。
- 主动加入网络（NAMED_NETWORK）路径不构造任何 Wi-Fi 配置，仅读取已连站点信息（§1.3）。

### 2.2 信道/频率换算与未知信道处理

**结论：2.4GHz 2412..2472（含 2484=信道14）与 5GHz 5170..5825 均有换算；API<29 读不到组频率时信道记 0（未知），不误报 5GHz；`channelOf` 在 API<21 同样记 0。**

- 组频率读取（仅 Q/API29+ 有 `WifiP2pGroup.frequency`）：`CarPlayWirelessManager.kt:1106-1107`
  ```kotlin
  private fun groupFrequencyOf(group: android.net.wifi.p2p.WifiP2pGroup): Int? =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) group.frequency else null
  ```
- 未知频率 → 信道 0：`CarPlayWirelessManager.kt:1100-1104`
  ```kotlin
  /** Below API 29 no API reads the group frequency, so the channel is 0 (unknown). */
  fun groupChannelOf(frequencyMhz: Int?): Int = when (frequencyMhz) {
      null -> 0
      in 2412..2472, 2484, in 5170..5825 -> frequencyToChannel(frequencyMhz)
      else -> 0
  }
  ```
- 站点频率换算（API<21 无 `WifiInfo.getFrequency`，信道 0）：`CarPlayWirelessManager.kt:1096-1098`
  ```kotlin
  /** `WifiInfo.getFrequency` is API 21; below it the channel is unknown and goes out as 0. */
  fun channelOf(sdk: Int, frequencyMhz: () -> Int?): Int =
      if (sdk >= Build.VERSION_CODES.LOLLIPOP) frequencyToChannel(frequencyMhz() ?: 5180) else 0
  ```
- 频率→信道公式：`CarPlayWirelessManager.kt:1109-1114`
  ```kotlin
  fun frequencyToChannel(freqMhz: Int): Int = when {
      freqMhz in 2412..2472 -> (freqMhz - 2407) / 5
      freqMhz == 2484 -> 14
      freqMhz in 5170..5825 -> (freqMhz - 5000) / 5
      else -> 36
  }
  ```
  备注：`else -> 36` 仅为兜底默认值（模型层 `StartWirelessSession.channel` 默认 36，`Iap2Messages.kt:173`），不构成对 2.4GHz 设备的频段拒绝；实际下发信道取 `wifi.channel`（`CarPlayWirelessManager.kt:1014`），未知时为 0。

### 2.3 无线 CarPlay 路径无 5GHz 硬编码/硬校验

**结论：在 `connection/carplaynative/` 全目录内未发现 5GHz 频段开关、5GHz 信道下限校验或拒绝 2.4GHz 的策略；唯一的频段拒绝是「iPhone 自带 Personal Hotspot（172.20.10.0/28）不可用」，与频段无关。**

- 热点/频段黑名单：`CarPlayWirelessLink.kt:25-27`、`:74-75`（`IPHONE_HOTSPOT_PREFIX = "172.20.10."`，主机 0..15）。
- 反例（仅供边界说明，**不属于本路径**）：AA 原生链路有独立的 5GHz 偏好策略，
  - `connection/wifi/modes/nativeaa/SoftApBandPolicy.kt:6-17`（`ApBand.BAND_5GHZ/BAND_2GHZ`、`HotspotBandPreference`）；
  - `connection/wifi/direct/NativeGroupBandPolicy.kt:6-14`（`P2pBandPreference.FORCE_5GHZ/FORCE_2_4GHZ`）。
  上述策略仅作用于 Android Auto 热点/P2P 链路，CarPlay 无线链路不引用。

### 2.4 NAMED_NETWORK 下发链：SSID/密码 → 蓝牙 iAP2

**结论：指定名称网络下，`namedNetworkInfo()` 把选出的 SSID、密码、IPv4 封装为 `WifiNetworkInfo`，随 iAP2 `0x5703 WiFiInformation` 与 `0x4301 StartSession` 经蓝牙通道发给 iPhone；密码不进设置导出。**

- 选择 → 封装：`CarPlayWirelessManager.kt:706`（`pick(...)`）、`:718`（`WifiNetworkInfo(..., pick.ssid, pick.passphrase, channel)`）
- 会话下发：`CarPlayWirelessManager.kt:996`（`wifiInformation(wifi.ssid, wifi.passphrase, wifi.channel)`）、`:1006-1015`（`StartWirelessSession(... ssid, passphrase, ...)`）
- 密码仅蓝牙下发、不导出：`res/values-zh-rCN/strings.xml:907`
  ```xml
  <string name="carplay_network_password_message">该网络的密码。车机通过 Bluetooth 将其发送给 iPhone。它不包含在设置导出中。</string>
  ```

### 2.5 设置页中文文案（指定名称网络选项）

**结论：链路选择项与网络名称/密码输入框在设置页的文案 key 与中文译文如下，仅当链路为 NAMED_NETWORK 时展示 SSID/密码两项。**

- 设置行展示条件：`main/SettingsFragment.kt:1288`（`if (pendingCarPlayWirelessLink == CarPlayWirelessLink.NAMED_NETWORK)`）
- 行定义：`SettingsFragment.kt:1276-1287`（链路分段按钮）、`:1290-1305`（SSID）、`:1307-1322`（密码）
- 中文文案（`res/values-zh-rCN/strings.xml`）：
  ```xml
  900  <string name="carplay_wireless_link">无线 CarPlay 网络</string>
  901  <string name="carplay_wireless_link_help">WiFi Direct：车机为 iPhone 创建自己的网络。这是默认设置。\n\n指定名称的网络：iPhone 加入车机已连接的 WiFi 网络，可以是车机自己的热点，也可以是共用路由器。当 WiFi Direct 在这台车机上无法使用时，请选择此项。网络必须有密码。iPhone 自带的 Personal Hotspot 无法使用。</string>
  902  <string name="carplay_wireless_link_wifi_direct">WiFi Direct</string>
  903  <string name="carplay_wireless_link_named">指定名称的网络</string>
  904  <string name="carplay_network_ssid">网络名称</string>
  905  <string name="carplay_network_ssid_message">车机所连热点或 WiFi 网络的名称。留空则使用车机当前连接的网络。</string>
  906  <string name="carplay_network_password">网络密码</string>
  907  <string name="carplay_network_password_message">该网络的密码。车机通过 Bluetooth 将其发送给 iPhone。它不包含在设置导出中。</string>
  ```
- 英文默认值：`res/values/strings.xml:1792-1799`（同 key）。

---

## 三、有线路径（USB 直连，本版保留但非重点）

### 3.1 入口与 iPhone 判定

**结论：USB 附件广播 → `UsbLauncherListener` 先试盒子、再试原生有线 CarPlay；iPhone 判定按 Apple VID 0x05AC 且排除 iPad/iPod。**

- 服务侧分发顺序：`connection/usb/UsbLauncherListener.kt:31-32`
  ```kotlin
  if (manager.handleCarPlayBox(device)) return
  if (manager.handleCarPlayNative(device)) return
  ```
- 原生有线入口：`connection/usb/UsbLauncherManager.kt:787-793`
  ```kotlin
  internal fun handleCarPlayNative(device: UsbDevice): Boolean {
      if (!IphoneUsbPolicy.isIphone(device.vendorId, device.productId, null)) return false
      if (!CarPlayNativeWiring.enabled(service)) return false
      val native = service.carPlayNativeManager ?: return false
      return native.onAttach(AndroidIphoneDevice(device))
  }
  ```
- iPhone 策略：`connection/carplaynative/usb/IphoneUsbPolicy.kt:8,33-37`
  ```kotlin
  const val APPLE_VENDOR_ID = 0x05AC
  fun isIphone(vendorId: Int, productId: Int, productName: String?): Boolean {
      if (vendorId != APPLE_VENDOR_ID) return false
      if (productName != null) return !productName.contains("iPad", ignoreCase = true) && !productName.contains("iPod", ignoreCase = true)
      return productId != PID_IPAD && productId != PID_IPOD
  }
  ```
- 附加裁决链（禁用/API 下限/无签名/已会话/已退出/AA 占用/权限/配置数）：`IphoneUsbPolicy.kt:39-60`；API 下限 `API_FLOOR=17`：`:10`。
- Activity 侧交接：`app/UsbAttachedActivity.kt:284-293`（`handOffIphoneToService` → `CarPlayNativeWiring.enabled` → `handOffToService()`）。

### 3.2 传输后端（SDK 分支 + libusb）

**结论：API 21+ 用框架 `UsbDeviceConnection`/`UsbConfiguration`；API 17..20 走原始描述符 + 打包 libusb 句柄（`LibusbIphoneHandle`），在连接 fd 上完成 setConfiguration/claim/claim/bulk。**

- Wiring 选择分支：`connection/carplaynative/CarPlayNativeAndroid.kt:152-159`
  ```kotlin
  fun manager(service: Context, aaSessionLive: () -> Boolean, ask: (UsbDevice) -> Unit): CarPlayNativeManager? {
      if (Build.VERSION.SDK_INT < IphoneUsbPolicy.API_FLOOR) return null
      ...
      usb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) AndroidIphoneUsbPort(usbManager, ask)
            else LegacyIphoneUsbPort(usbManager, ask),
  ```
- 21+ 端口类（标注 `@RequiresApi(LOLLIPOP)`）：`CarPlayNativeAndroid.kt:43-79`
- 旧版端口类：`CarPlayNativeAndroid.kt:85-132`（`LegacyIphoneUsbPort`；`open()` 内 `manager.openDevice` → `rawDescriptors` → `LibusbIphoneHandle.open(connection.fileDescriptor)` → `LegacyIphoneLink(...)`）
  ```kotlin
  val connection = manager.openDevice(raw(device)) ?: throw ...
  val descriptors = connection.rawDescriptors
  val handle = descriptors?.let { LibusbIphoneHandle.open(connection.fileDescriptor) }
  ...
  val link = LegacyIphoneLink(descriptors, handle, connection::controlTransfer, connection::close)
  ```
- libusb 句柄（JNI 绑定 `usb1.0`/`usbhelper`）：`connection/carplaynative/usb/LibusbIphoneHandle.kt:24-40,43-57`
  ```kotlin
  class LibusbIphoneHandle private constructor(private val pointer: Long) : UsbFsHandle {
      override fun claim(number: Int) = call { nativeClaim(pointer, number) }
      override fun bulk(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int) = call { nativeBulk(...) }
      ...
  }
  private val loaded: Boolean = try {
      System.loadLibrary("usb1.0"); System.loadLibrary("usbhelper"); true
  } catch (e: Throwable) { AppLog.e(...); false }
  ```
- 旧版链路打开 usbmux/声明 NCM：`LegacyIphoneLink.kt:21-39`（`open()`）、`:42-82`（`openNcm()`）。

### 3.3 有线协议栈关键行

- **usbmux 组帧**：`connection/carplaynative/usb/UsbmuxCodec.kt:10,25,32,43,45`（`versionPacket/frame/setupFrame/isVersionReply`）；会话 `UsbmuxHost.kt:11,19,36`；TCP 回退 `UsbmuxTcp.kt`。
- **lockdown 配对/开服务**：`connection/carplaynative/lockdown/LockdownClient.kt:32-52`
  ```kotlin
  fun open(serial: String, label: String, isCancelled: () -> Boolean): BlockingDuplexByteStream {
      val saved = store.load(serial)
      val systemBuid = saved?.systemBuid ?: newId()
      var keys = if (saved == null) PairRecordFactory.newKeyPair() to PairRecordFactory.newKeyPair() else null
      val session = LockdownSession(label, systemBuid, saved) { ... PairRecordFactory.generate(...) }
      ...
  }
  ```
  服务裁决 `:108`（`openService(action: Action.OpenService)`）；配对记录持久化 `PairRecordStore.kt`。
- **iAP2 控制状态机**：`connection/carplaynative/iap2/Iap2Control.kt:14,55,62,70,77,80`（`start/tick/onFrame/resendStart/stop`）；链路 `Iap2Link.kt`、泵 `Iap2Pump.kt`、消息 `Iap2Messages.kt`。
- **CDC-NCM**：`usb/NcmUsbLink.kt:32`（`NcmUsbLink`）、`usb/Ntb16Codec.kt:7,20,40,43`（NTB16 组帧/重组）、`usb/NtbReassembler.kt:10`、`usb/NcmDescriptors.kt:8`、`usb/AndroidNcm.kt:18`（21+ 侧）。

### 3.4 USB 过滤条目现状（与预期不一致，按源码如实记录）

**结论（已随补丁更新）：Apple VID 1452（0x05AC）条目已在最终源码中撤回——`res/xml/usb_device_filter.xml:32-33` 与 `UsbManifestFilter.kt:25-26` 仅保留盒子 0x1314:0x1520/1521 与原有 AA accessory 条目（详见文末 §八 补丁后状态）。本节下文为补丁前取证记录。**

- 过滤 XML：`app/src/main/res/xml/usb_device_filter.xml:32-33`（盒子）、`:37`（Apple）
  ```xml
  <usb-device vendor-id="4884" product-id="5408" />  <!-- 0x1314:0x1520 CarPlay box -->
  <usb-device vendor-id="4884" product-id="5409" />  <!-- 0x1314:0x1521 CarPlay box (CPC200-CCPA) -->
  <usb-device vendor-id="1452" />  <!-- 0x05AC Apple -->
  ```
  Kotlin 副本 `connection/usb/UsbManifestFilter.kt:25-27`
  ```kotlin
  Entry(vendorId = 4884, productId = 5408),
  Entry(vendorId = 4884, productId = 5409),
  Entry(vendorId = 1452),
  ```
- 应用内手动 USB 入口：**存在**。首页 USB 磁贴 → `HomeFragment.onUsbClicked()`（`:2035-2043`）→ AA 隐藏时走 `handleCarPlayOnlyAction(wireless = false)`（`:1951`）→ `AapService.checkAlreadyConnectedUsb()`（`aap/AapService.kt:233-235` → `usbLauncherManager.checkAlreadyConnected(force = true)`）。
  - 即：插 iPhone 充电仍可能被系统按过滤拉起应用；有线侧的自动/手动连接均经上述 `checkAlreadyConnected` 走 `UsbLauncherManager` 裁决。

---

## 四、首页 / 首启入口与平台可见性

### 4.1 首页 CarPlay 入口与点击去向

**结论：首页主按钮/USB 磁贴/Wi-Fi 磁贴在「CarPlay-only」平台下直接进入 CarPlay 动作；已会话则打开 CarPlay 投影屏；Wi-Fi 磁贴无线启动，USB 磁贴手动触发 USB 连接；已识别 iPhone 列表支持显式拨号。**

- 监听绑定：`main/HomeFragment.kt:1889-1891`
  ```kotlin
  selfModeTile.setOnClickListener { onSelfModeClicked() }
  usbTile.setOnClickListener { onUsbClicked() }
  wifiTile.setOnClickListener { onWifiClicked() }
  ```
- 主按钮裁决：`HomeFragment.kt:1957-1974`（`!showsAndroidAuto()` → `handleCarPlayOnlyAction(wireless = decision.primary == WIFI)`；否则 AA 路由）。
- CarPlay-only 动作分发：`HomeFragment.kt:1922-1954`
  ```kotlin
  private fun handleCarPlayOnlyAction(wireless: Boolean) {
      if (isCarPlayLive()) { openCarPlayProjection(); return }
      ...
      if (wireless) {
          if (!CarPlayNativeWiring.enabled(ctx)) { startActivity(Intent(ctx, SettingsActivity::class.java)); return }
          ...
          viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
              val started = svc.carPlayWirelessManager?.start() == true
              ...
          }
      } else {
          AapService.instance?.checkAlreadyConnectedUsb()
          ...
      }
  }
  ```
- 投影屏选择（盒子优先，否则原生屏）：`HomeFragment.kt:1914-1920`
  ```kotlin
  private fun openCarPlayProjection() {
      if (AapService.instance?.carPlayBoxManagerIfMade?.isLive == true) {
          startActivity(CarPlayBoxActivity.intent(requireContext())); return
      }
      startActivity(CarPlayNativeActivity.intent(requireContext()))
  }
  ```
- 指定 iPhone 显式无线拨号：`HomeFragment.kt:3203-3224`
  ```kotlin
  svc.carPlayWirelessManager?.connectToPhone(mac)
  ```
- 已会话判定（盒子/有线/无线任一在线）：`HomeFragment.kt:1907-1912`。

### 4.2 CarPlay 平台下 Android Auto 入口隐藏

**结论：平台枚举 `CARPLAY` 时 `showsAndroidAuto()=false`、`showsCarPlay()=true`；设置页按该开关隐藏 AA 专属行与无线 AA 分类。**

- 平台枚举与开关：`utils/Settings.kt:1716-1742`
  ```kotlin
  enum class ProjectionPlatform(val key: String) {
      ANDROID_AUTO("android_auto"), CARPLAY("carplay"), BOTH("both");
      val includesAndroidAuto: Boolean get() = this != CARPLAY
      val includesCarPlay: Boolean get() = this != ANDROID_AUTO
  }
  ...
  fun showsAndroidAuto(): Boolean = projectionPlatform.includesAndroidAuto
  fun showsCarPlay(): Boolean = projectionPlatform.includesCarPlay
  ```
- 车机版默认平台：`Settings.kt:1729-1736`（未存值时落 `CARPLAY`）
  ```kotlin
  projectionPlatform = ProjectionPlatform.CARPLAY
  return ProjectionPlatform.CARPLAY
  ```
- 设置过滤：`main/settings/SettingsFilterPolicy.kt`
  - AA 专属行集合 `:30-49`；隐藏规则 `:219-229`（CarPlay 分类看 `showsCarPlay`；无线 AA 分类 `!showsWifi || !showsAndroidAuto`；导航分类 `!showsAndroidAuto`；AA 专属行 `!showsAndroidAuto` 时隐藏）。

### 4.3 首启 / 向导现状

**结论（已随补丁更新）：补丁后 `App.kt:51` 调用 `CarPlayBundledIdentity.seed(this)` 内置身份，且 `App.kt:153-162` 对全新安装预置 `hasAcceptedDisclaimer=true / connectionModes={WIFI} / onboardingVersion=2`，首启跳过 `OnboardingActivity` 直接进入主界面（详见文末 §八）。本节下文为补丁前取证记录。**

- 向导结束触发：`OnboardingActivity.kt:933`、`:1057`（见 §1.1）。
- 全目录未检索到 `CarPlayBundledIdentity` / 内置证书播种（`assets/` 下无 `.p7b/.pk8/.p12`；`res/raw/` 仅 `usertrust_ecc_root.pem`、`usertrust_rsa_root.pem` 两个 CA 根）。
- 身份来源现状见 §5。

---

## 五、身份文件、签名与内置身份现状

### 5.1 身份文件落盘位置与判定

**结论：导入身份存应用私有目录（API21+ `noBackupFilesDir`，以下 `filesDir`），证书 `certificate.p7b`、私钥 `identity.pk8`；`present()` 只做两个文件存在性 stat，不解析；`signer()` 解析校验后构造 `FileSigner`。**

- 对象与路径：`connection/carplaynative/CarPlayIdentityImport.kt:163-181`
  ```kotlin
  object CarPlayIdentityFile {
      fun storable(sdk: Int, backupAllowed: Boolean): Boolean = sdk >= Build.VERSION_CODES.LOLLIPOP || !backupAllowed
      fun privateDir(context: Context): File =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) context.noBackupFilesDir else context.filesDir
      private fun dir(context: Context): File = File(privateDir(context), "carplay")
      fun certificateFile(context: Context): File = File(dir(context), "certificate.p7b")
      fun keyFile(context: Context): File = File(dir(context), "identity.pk8")
  ```
- 存在性判定：`CarPlayIdentityImport.kt:195-196`
  ```kotlin
  fun present(context: Context, sdk: Int = Build.VERSION.SDK_INT, backupAllowed: Boolean = backupAllowed(context)): Boolean =
      storable(sdk, backupAllowed) && certificateFile(context).isFile && keyFile(context).isFile
  ```
- 签名器构造：`CarPlayIdentityImport.kt:199-206`
  ```kotlin
  fun signer(...): FileSigner? {
      if (!storable(sdk, backupAllowed)) return null
      val cert = certificateFile(context); val key = keyFile(context)
      if (!cert.isFile || !key.isFile) return null
      val ok = CarPlayIdentityImport.parse(cert.readBytes(), key.readBytes(), base64) as? CarPlayIdentityImport.Result.Ok
      return ok?.let { FileSigner(it.certificate, it.key) }
  }
  ```
- 备份开关资源：`res/values/bools_backup.xml`（默认 `allow_backup=false`，API<21 靠关闭备份保密钥）；`res/values-v21/bools_backup.xml`（`allow_backup=true`，21+ 用 `noBackupFilesDir`）。

### 5.2 导入校验

**结论：支持单文件 PEM 合并 / 双文件任意顺序；校验 PKCS#7 SignedData、PKCS#8、P-256 曲线序、叶证书与公钥匹配，返回 `Ok/WrongKey/Corrupt/WrongFormat`。**

- 解析入口：`CarPlayIdentityImport.kt:69-92`
  ```kotlin
  fun parse(certificate: ByteArray, key: ByteArray, base64: (String) -> ByteArray): Result {
      try {
          val cert = decode(certificate, base64)
          val keyDer = decode(key, base64)
          ...
          val privateKey = parseKey(keyDer.der) ?: return Result.Corrupt
          if (privateKey is ECPrivateKey && privateKey.params.order != P256_ORDER) return Result.WrongFormat
          val leaf = leafOf(cert.der) ?: return Result.Corrupt
          val signer = FileSigner(cert.der, privateKey)
          return if (matches(signer, leaf)) Result.Ok(cert.der, signer.protocolMajor(), privateKey) else Result.WrongKey
      } catch (f: Failure) { return f.result }
  }
  ```
- 文件分发：`CarPlayIdentityImport.kt:44-53`；注释明确未用 `java.util.Base64`（API26），base64 由注入函数提供：`:68`。

### 5.3 签名来源优先级与调用点

**结论：签名来源优先级为「已确认 MFi 芯片 → 导入文件 → 无」；无线 `start()` 先取 `CarPlaySigners.create(...)`，为 null 直接不启动；文件签名器 `FileSigner` 用 P-256 裸 r||s 或 RSA PKCS#1 v1.5 签挑战。**

- 签名工厂：`connection/carplaynative/CarPlaySigners.kt:20-34`
  ```kotlin
  fun create(context: Context, base64: (String) -> ByteArray): CarPlaySignerSource? = create(
      chip = MfiChipFile.read(context),
      imported = { CarPlayIdentityFile.signer(context, base64) },
      forget = { MfiChipFile.write(context, null) },
  )
  fun create(chip: Location?, imported: () -> CarPlaySigner?, ...): CarPlaySignerSource? =
      if (chip == null) imported() else ChipFirstSource(chip, imported, forget, calls, nanoClock, sleepNanos)
  ```
- 优先级策略：`CarPlaySignerPolicy.kt:11-16`
  ```kotlin
  fun choose(chipConfirmed: Boolean, linkReachable: Boolean, identityFileValid: Boolean, chipSignFailed: Boolean): Choice = when {
      chipConfirmed -> if (chipSignFailed && identityFileValid) Choice.FILE else Choice.CHIP
      linkReachable -> Choice.LINK
      identityFileValid -> Choice.FILE
      else -> Choice.NONE
  }
  ```
- 无线启动取签名：`CarPlayWirelessManager.kt:235-241`
  ```kotlin
  signerRevision = CarPlaySigners.revision.get()
  val signer = CarPlaySigners.create(appContext, base64)
  if (signer == null) {
      AppLog.i("CarPlayWireless: not started (no MFi signer is set up)")
      running.set(false); return false
  }
  ```
- 文件签名器：`FileSigner.kt:11-32`（`protocolMajor` EC=3/RSA=2；`certificate()`；`sign(challenge)` 走 `signEc`/`signRsa`）。
- 启用判定（含身份文件有效性）：`CarPlayNativeAndroid.kt:239-252`
  ```kotlin
  fun enabled(context: Context): Boolean {
      val settings = App.provide(context).settings
      if (!settings.showsCarPlay() || !settings.carPlayNativeEnabled) return false
      val sdk = android.os.Build.VERSION.SDK_INT
      val signer = CarPlaySignerPolicy.choose(
          chipConfirmed = MfiChipFile.read(context) != null,
          linkReachable = false,
          identityFileValid = CarPlayIdentityFile.present(context, sdk),
          chipSignFailed = CarPlaySigners.chipSignFailed,
      )
      val unavailable = CarPlayNativeAvailability.check(sdk, signerChoice = signer)
      return CarPlayNativeAvailability.effectiveEnabled(true, unavailable)
  }
  ```
- **内置 offline-MFI 身份（已随补丁更新：现已内置，见文末 §八）**。补丁前源码未内置；设备要么走 I2C MFi 芯片（`MfiChipClient`/`MfiChipProbe`），要么用户在设置页导入文件（`CarPlayIdentityImport`）。`LinkSigner`（Link 来源）在 `enabled()` 中 `linkReachable=false`，当前不参与选择。

---

## 六、清单、权限与 USB 广播

### 6.1 USB 附件入口过滤

**结论：`UsbAttachedActivity` 监听 `USB_DEVICE_ATTACHED`，并以 `@xml/usb_device_filter` 作为系统级设备过滤；服务内 `UsbReceiver` 运行时注册 attach/detach 过滤。**

- Activity 清单：`app/src/main/AndroidManifest.xml:164-179`
  ```xml
  <activity android:name=".app.UsbAttachedActivity" ... android:exported="true" ...>
      <intent-filter>
          <action android:name="android.hardware.usb.action.USB_DEVICE_ATTACHED" />
      </intent-filter>
      <meta-data
          android:name="android.hardware.usb.action.USB_DEVICE_ATTACHED"
          android:resource="@xml/usb_device_filter" />
  </activity>
  ```
- 运行时接收器：`connection/usb/UsbLauncherManager.kt:226-234`（`UsbReceiver(...)` + `ContextCompat.registerReceiver` 两参/权限过滤器）
- 接收器动作分发：`connection/usb/UsbReceiver.kt:43-60`（ATTACHED→`onUsbAttach`；DETACHED→`onUsbDetach`；自定义 `ACTION_USB_DEVICE_PERMISSION`→权限回调）
- 权限 PendingIntent：`UsbReceiver.kt:65,69-74`（`ACTION_USB_DEVICE_PERMISSION`，按 token 分实例）；权限结果静态接收器 `AndroidManifest.xml:311-319`（scheme `ohu-usb-ask` / `ohu-usb-recovery`）。

### 6.2 蓝牙 / Wi-Fi / 网络相关权限

**结论：蓝牙（经典 + 31 新增 CONNECT/SCAN/ADVERTISE）、Wi-Fi 状态与变更、网络状态、网络变更、INTERNET 均在清单声明；31/33/34+ 权限在 4.4.2 安装即忽略，无害。**

- Wi-Fi / 网络：`AndroidManifest.xml:67-68,80-82`
  ```xml
  <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
  <uses-permission android:name="android.permission.CHANGE_WIFI_STATE" />
  <uses-permission android:name="android.permission.CHANGE_NETWORK_STATE" />
  <uses-permission android:name="android.permission.INTERNET" />
  <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
  ```
- 蓝牙：`AndroidManifest.xml:86-90`
  ```xml
  <uses-permission android:name="android.permission.BLUETOOTH" />
  <uses-permission android:name="android.permission.BLUETOOTH_ADMIN" />
  <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
  <uses-permission android:name="android.permission.BLUETOOTH_SCAN" />
  <uses-permission android:name="android.permission.BLUETOOTH_ADVERTISE" />
  ```
- 定位（Wi-Fi 扫描/配对相关）：`:69-70`（`ACCESS_FINE_LOCATION`/`ACCESS_COARSE_LOCATION`）、`:71-74`（`NEARBY_WIFI_DEVICES`，`neverForLocation`，targetApi S）。
- 后台/服务/音频相关（无线会话保活、麦克风、通知）：`:75-80,86-102`（`SYSTEM_ALERT_WINDOW`、`WAKE_LOCK`、`TURN_SCREEN_ON`、`MODIFY_AUDIO_SETTINGS`、`RECORD_AUDIO`、`FOREGROUND_SERVICE*`、`POST_NOTIFICATIONS` 等）。
- 硬件特性（均 `required="false"`）：`:38-61`（usb.host、wifi、bluetooth、location、microphone、landscape 等）。

### 6.3 自启动/唤醒接收器

**结论：开机/ACC 唤醒/蓝牙连接/Wi-Fi 状态变化均有接收器拉起服务，服务 onCreate 再触发无线 CarPlay 裁决。**

- 开机/ACC 接收器：`AndroidManifest.xml:430-457`（`BOOT_COMPLETED`、`LOCKED_BOOT_COMPLETED`、`USER_UNLOCKED`、QuickBoot/IPO、FYT/GLSX/MTCD/Cayboy/XYAuto/Autochips ACC 动作）；实现 `app/BootCompleteReceiver.kt:18-69,104-105`。
- 蓝牙连接自启：`AndroidManifest.xml:459-466`（`ACL_CONNECTED` → `AutoStartReceiver`）。
- Wi-Fi 状态自启：`AndroidManifest.xml:468-475`（`WIFI.STATE_CHANGE` → `WifiAutoStartReceiver`）。

---

## 七、备注与未决项

1. 本报告所有行号基于当前工作区源码；协议桩（`protocol/proto/*.java`）为生成代码，未逐条取证。
2. 无线路径的 2.4GHz 可用性：代码不强制频段，但 P2P 组能否在 2.4GHz 起来、NCM/音频在 2.4GHz 上的实时性，需车机实测（AA 侧的 5GHz 偏好策略不适用于 CarPlay，见 §2.3）。
3. 身份现状已更新为「内置 offline-mfi 身份 + 用户导入可覆盖 + MFi 芯片」，见文末 §八。
4. 与 `api19-audit.md` 的分工：该文件负责 API>19 兼容性风险分级；本文件只记录功能链路与配置取值。


---

## 八、补丁后状态更正（最终交付口径）

> 本节记录所有魔改补丁落地后的最终源码状态，与本报告前文「补丁前取证」冲突处以本节为准。

### 8.1 内置 offline-mfi 身份
- 资产：`app/src/main/assets/offline-mfi/certificate.p7b`（607 B，sha256 634a93dd…e844e，Apple Accessories PKCS#7 SIGNED_DATA，EC P-256）与 `identity.pk8`（67 B，sha256 bd50eda2…21a75，PKCS#8 EC P-256），来源 DiPlay v0.2.23 release APK。
- 播种类：`app/src/main/java/com/andrerinas/openheadunit/connection/carplaynative/CarPlayBundledIdentity.kt`（`object CarPlayBundledIdentity.seed(context)`：`CarPlayIdentityFile.present(context)` 为 true 则保留用户身份；否则读 assets 写入 `certificateFile/keyFile`（空文件不写、失败清理半成品），成功后 `CarPlaySigners.revision.incrementAndGet()`；异常只记 AppLog 不抛）。
- 调用点：`App.kt:51`（`onCreate()` 内 `instance = this` 之后、`registerActivityLifecycleCallbacks` 之前；`MultiDex.install` 在 `attachBaseContext` 中先执行）。
- 生效链：`present()` = `storable(sdk, backupAllowed) && cert.isFile && key.isFile`（`CarPlayIdentityImport.kt:195-196`），API 19 下 `storable(19, false)=true`（`values/bools_backup.xml` 的 `allow_backup=false`），故 seed 后 `CarPlayNativeWiring.enabled()` 走 FILE signer → 无线/有线原生 CarPlay 均无需导入证书、无需 MFi 芯片。

### 8.2 USB 过滤撤回 Apple VID
- `res/xml/usb_device_filter.xml:32-33`：仅新增 0x1314:0x1520（4884:5408）、0x1314:0x1521（4884:5409）两条盒子条目；1452 条目已删。
- `connection/usb/UsbManifestFilter.kt:25-26` 与 `UsbManifestFilterTest.kt` 同步；插 iPhone 充电/连电脑不再由系统拉起本应用。

### 8.3 首启免引导播种
- `App.kt:153-162`（`initUnlockedOnce()` 内，`AppLog.init` 之后）：`!hasCompletedSetupWizard && onboardingVersion == 0` 时写 `hasAcceptedDisclaimer=true`、`connectionModes={WIFI}`（仅当为空）、`onboardingVersion=OnboardingActivity.CURRENT_ONBOARDING_VERSION(=2)` 并 `commit()`；已存配置不覆盖。
- 效果：全新安装首启不进 `OnboardingActivity`，`MainActivity.checkSetupFlow()` 直接走 `requestPermissions()`；`AapService.onCreate` 以 `StartTrigger.LAUNCH` 启动无线 listener（`AapService.kt:1563`）。

### 8.4 2.4GHz 文案
- `values-zh-rCN/strings.xml:902-903,2102`：`Wi-Fi Direct（2.4GHz 自动）` / `车机热点（2.4GHz 推荐）` / `蓝牙 + 2.4GHz Wi-Fi`；`values/strings.xml:1794-1795,1831` 与 `values-zh-rTW` 对应同步。默认 `carPlayWirelessLink` 仍为 `WIFI_DIRECT`。

### 8.5 默认值与单测
- `Settings.kt` 默认：`projectionPlatform=CARPLAY`、`carPlayNativeEnabled=true`、`carPlayBoxEnabled=true`、`autoStartOnBoot=true`、`autoStartOnUsb=true`；`SettingsPendingCopyTest.kt` 两处旧默认断言已随新默认翻转。
- 图标：`res/mipmap-*/ic_launcher*.png` 已替换为新生成图标（旧 `.webp` 已删除），`values/ic_launcher_background.xml=#252F42`。
