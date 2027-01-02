package com.andrerinas.openheadunit.connection.carplaynative.wireless

import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.HotspotManager

/**
 * 车机热点（NAMED_NETWORK 链路）的启停与读取，参考 DiPlay 的 CarHotspotConfigRead /
 * ManualHotspotManager / WirelessHotspotManager 做法补齐：
 *
 * - 车机热点没开时主动打开（Android 4.4 走隐藏的 WifiManager.setWifiApEnabled，其他版本走
 *   open-headunit 现有的 HotspotManager 反射路径）；
 * - 尽量按设置里的 SSID / 密码（默认 ca / 123456789）配置并启动热点，这样车机热点不需要用户
 *   手动在系统设置里改名字；
 * - 读取系统当前热点配置（SSID / 密码 / 信道），热点处于开启状态时以系统实际配置为准，
 *   避免设置里的名字与车机实际热点不一致导致 iPhone 去连一个不存在的网络。
 *
 * 所有调用都可能触发系统隐藏 API，失败只记录日志并返回 null/false，由调用方回退到原有逻辑。
 */
object CarHotspotController {

    data class ApConfig(
        val ssid: String,
        val passphrase: String?,
        val channel: Int,
    )

    /** Reads the system hotspot configuration (`WifiManager.getWifiApConfiguration`), or null when hidden/denied. */
    fun readApConfig(context: Context): ApConfig? {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            val method = wm.javaClass.getMethod("getWifiApConfiguration")
            val cfg = method.invoke(wm) as? WifiConfiguration ?: return null
            val ssid = unquote(cfg.SSID) ?: return null
            if (ssid.isEmpty() || ssid == "<unknown ssid>") return null
            val pass = unquote(cfg.preSharedKey)?.takeIf { it.isNotEmpty() }
            // WifiConfiguration.channel is @hide in the public SDK; read it reflectively and fall back to auto.
            val channel = try {
                WifiConfiguration::class.java.getField("channel").getInt(cfg).takeIf { it in 1..14 } ?: 0
            } catch (e: Exception) {
                0
            }
            ApConfig(ssid, pass, channel)
        } catch (e: Exception) {
            AppLog.w("CarPlayWireless: reading car hotspot config failed (${e.javaClass.simpleName}: ${e.message})")
            null
        }
    }

    /**
     * Makes sure a car hotspot is up. First tries to configure and start it with [ssid] / [password]
     * (API 19 hidden `setWifiApEnabled(WifiConfiguration, true)`), then falls back to simply
     * enabling whatever hotspot configuration the unit already has. Blocking: call off the main thread.
     */
    fun ensureHotspot(context: Context, ssid: String, password: String): Boolean {
        val app = context.applicationContext
        if (startApWithConfig(app, ssid, password)) {
            AppLog.i("CarPlayWireless: car hotspot start requested with configured SSID '$ssid'")
            return true
        }
        val enabled = HotspotManager.setHotspotEnabled(app, true)
        AppLog.i("CarPlayWireless: car hotspot enable via HotspotManager -> $enabled")
        return enabled
    }

    private fun startApWithConfig(context: Context, ssid: String, password: String): Boolean {
        val cleanSsid = CarPlayWirelessLinkPolicy.cleanSsid(ssid)
        if (cleanSsid.isEmpty()) return false
        val cleanPass = unquote(password)?.trim().orEmpty()
        if (cleanPass.length !in 8..63) return false
        return try {
            val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return false
            val cfg = WifiConfiguration().apply {
                SSID = "\"$cleanSsid\""
                preSharedKey = "\"$cleanPass\""
                @Suppress("DEPRECATION")
                allowedKeyManagement.clear()
                @Suppress("DEPRECATION")
                allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA2_PSK)
                @Suppress("DEPRECATION")
                allowedAuthAlgorithms.clear()
                @Suppress("DEPRECATION")
                allowedProtocols.clear()
                @Suppress("DEPRECATION")
                allowedProtocols.set(WifiConfiguration.Protocol.RSN)
                @Suppress("DEPRECATION")
                allowedPairwiseCiphers.clear()
                @Suppress("DEPRECATION")
                allowedPairwiseCiphers.set(WifiConfiguration.PairwiseCipher.CCMP)
                @Suppress("DEPRECATION")
                allowedGroupCiphers.clear()
                @Suppress("DEPRECATION")
                allowedGroupCiphers.set(WifiConfiguration.GroupCipher.CCMP)
                @Suppress("DEPRECATION")
                allowedGroupCiphers.set(WifiConfiguration.GroupCipher.TKIP)
            }
            // Android 4.4 public-but-hidden API: setWifiApEnabled(WifiConfiguration, boolean).
            val method = wm.javaClass.getMethod(
                "setWifiApEnabled",
                WifiConfiguration::class.java,
                Boolean::class.javaPrimitiveType,
            )
            val result = method.invoke(wm, cfg, true) as? Boolean ?: false
            if (result) {
                // Persist the config so later starts and reads see the same SSID/password.
                runCatching {
                    val save = wm.javaClass.getMethod("setWifiApConfiguration", WifiConfiguration::class.java)
                    save.invoke(wm, cfg)
                }
            }
            result
        } catch (e: Exception) {
            AppLog.w("CarPlayWireless: setWifiApEnabled(config) failed (${e.javaClass.simpleName}: ${e.message})")
            false
        }
    }

    /** 去掉 WifiConfiguration 保存的 ASCII 引号，也兼容旧固件/手动配置误带的中文引号与括号。 */
    private fun unquote(value: String?): String? =
        value?.let { CarPlayWirelessLinkPolicy.cleanSsid(it) }

    /** Fixture-friendly view of the credentials for logs (never prints the password). */
    fun describe(config: ApConfig?): String =
        if (config == null) "unreadable" else "'${config.ssid}' ch=${config.channel} wpa=${config.passphrase != null}"
}
