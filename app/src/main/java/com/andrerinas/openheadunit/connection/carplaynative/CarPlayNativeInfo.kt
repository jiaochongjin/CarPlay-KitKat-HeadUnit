package com.andrerinas.openheadunit.connection.carplaynative

import android.content.Context
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.BuildConfig
import com.andrerinas.openheadunit.connection.carplaybox.CarPlayBoxMessages
import com.andrerinas.openheadunit.connection.carplaynative.airplay.InfoPlist
import com.andrerinas.openheadunit.utils.CarPlayDpiPolicy
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.SystemOptimizer

/** What this unit tells the phone about itself. */
class CarPlayNativeProduct(
    val name: String,
    val modelIdentifier: String,
    val manufacturer: String,
    val firmwareVersion: String,
    val hardwareVersion: String,
) {
    companion object {
        /**
         * What native CarPlay reports as the accessory / vehicle name (iPhone shows it in the car list).
         * Follows 设置 → 车辆信息 → 显示名称, whose default is the app name ("CarPlay 车机版"), instead of
         * the upstream "Open Headunit".
         */
        fun fromContext(context: Context): CarPlayNativeProduct {
            val ctx = context.applicationContext
            val name = runCatching { App.provide(ctx).settings.vehicleDisplayName.trim() }
                .getOrNull()?.takeIf { it.isNotEmpty() } ?: "CarPlay"
            return CarPlayNativeProduct(name, "Openheadunit1,1", name, BuildConfig.VERSION_NAME, "1.0")
        }
    }
}

/**
 * User-configurable session options forwarded into the CarPlay `/info` plist.
 * Pure data class so unit tests can verify every setting without an Android Context.
 */
data class CarPlayNativeOptions(
    val rightHandDrive: Boolean = false,
    val nightMode: Boolean = false,
    val disableAudioOutput: Boolean = false,
    val fps: Int = DEFAULT_FPS,
    val overrideDpi: Int = 0,
    val displaySizePreset: SystemOptimizer.DisplaySizePreset? = null,
    val showOemIcon: Boolean = true,
    val oemIcons: List<InfoPlist.Icon> = emptyList(),
    /** 车机版魔改：流畅模式向 iPhone 声明的画面缩放百分比（100 = 面板原始分辨率，75 = 0.75×，车机端放大显示）。 */
    val displayScalePercent: Int = 100,
) {
    companion object {
        // Must match Settings.fpsLimit's default; 60 overloads the Android 4.x units this fork targets.
        const val DEFAULT_FPS = 30
        const val MIN_FPS = 15
        const val MAX_FPS = 60
        /** 车机版魔改：流畅模式的帧率上限（24 帧）与画面缩放（0.75×）。 */
        const val SMOOTH_FPS = 24
        const val SMOOTH_DISPLAY_SCALE_PERCENT = 75
        const val MIN_DISPLAY_SCALE_PERCENT = 50

        fun fromSettings(
            settings: Settings,
            systemNightNow: Boolean,
            displaySizePreset: SystemOptimizer.DisplaySizePreset,
            oemIcons: List<InfoPlist.Icon> = emptyList(),
        ): CarPlayNativeOptions {
            val night = when (settings.nightMode) {
                Settings.NightMode.NIGHT -> true
                Settings.NightMode.DAY -> false
                else -> systemNightNow
            }
            val showOem = !settings.hideExitButton
            val smooth = settings.smoothMode
            return CarPlayNativeOptions(
                rightHandDrive = settings.rightHandDrive,
                nightMode = night,
                disableAudioOutput = !settings.enableAudioSink,
                fps = if (smooth) minOf(settings.fpsLimit, SMOOTH_FPS) else settings.fpsLimit,
                overrideDpi = settings.carPlayDpi,
                displaySizePreset = displaySizePreset,
                showOemIcon = showOem,
                oemIcons = if (showOem) oemIcons else emptyList(),
                displayScalePercent = if (smooth) SMOOTH_DISPLAY_SCALE_PERCENT else 100,
            )
        }
    }
}

/** The /info input of a session. No HEVC or cluster; wireless offers AAC-LC on 102 media and Opus on the type 100/101 streams (decoded in software). */
object CarPlayNativeInfo {
    const val SOURCE_VERSION = "950.7.1"
    const val WIRELESS_SOURCE_VERSION = "950.7.1"
    private const val ENTERTAINMENT_SAMPLE_RATE = 48_000

    fun config(
        product: CarPlayNativeProduct,
        deviceId: String,
        displayWidth: Int,
        displayHeight: Int,
        densityDpi: Int,
        options: CarPlayNativeOptions = CarPlayNativeOptions(),
        wireless: Boolean = false,
    ): InfoPlist.Config {
        val (openWidth, openHeight) = CarPlayBoxMessages.openSize(displayWidth, displayHeight)
        // 车机版魔改：流畅模式按比例缩小声明的画面尺寸（宽高保持偶数），物理尺寸按同一 DPI 同步换算，
        // 因此 iPhone 端的界面缩放比例不变，只是像素更少、码率更低、老车机解码更轻。
        val scalePercent = options.displayScalePercent.coerceIn(CarPlayNativeOptions.MIN_DISPLAY_SCALE_PERCENT, 100)
        val width = scaledEven(openWidth, scalePercent)
        val height = scaledEven(openHeight, scalePercent)
        val effectiveDpi = CarPlayDpiPolicy.effectiveDpi(
            storedCarPlayDpi = options.overrideDpi,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            systemDensityDpi = densityDpi,
            preset = options.displaySizePreset,
        )
        val effectiveFps = options.fps.coerceIn(CarPlayNativeOptions.MIN_FPS, CarPlayNativeOptions.MAX_FPS).toLong()
        return InfoPlist.Config(
            deviceName = product.name,
            deviceId = deviceId,
            btMac = deviceId,
            sourceVersion = if (wireless) WIRELESS_SOURCE_VERSION else SOURCE_VERSION,
            model = product.modelIdentifier,
            manufacturer = product.manufacturer,
            hevc = false,
            main = InfoPlist.Display(
                widthPixels = width.toLong(),
                heightPixels = height.toLong(),
                widthPhysicalMm = InfoPlist.mmAtDpi(width.toLong(), effectiveDpi.toDouble()),
                fps = effectiveFps,
                viewArea = InfoPlist.Insets(),
                uiNight = options.nightMode,
                mapNight = options.nightMode,
            ),
            cluster = null,
            entertainmentSampleRate = ENTERTAINMENT_SAMPLE_RATE,
            disableAudioOutput = options.disableAudioOutput,
            oemLabel = product.name,
            icons = if (options.showOemIcon) options.oemIcons else emptyList(),
            rightHandDrive = options.rightHandDrive,
            appearanceSetting = 1,
            offerMainHighMedia = wireless,
            // Wireless CarPlay refuses a PCM-only audio offer and then opens no audio stream at all; DiPlay offers
            // Opus on the type 100/101 streams and AAC-LC on 102 media. Opus is decoded in software (Concentus).
            offerOpus = wireless,
            wirelessMediaAudio = wireless,
        )
    }

    /** Scales an even dimension by [scalePercent], keeping it even (H.264 requires even dimensions) and at least 2. */
    internal fun scaledEven(size: Int, scalePercent: Int): Int =
        if (scalePercent >= 100) size else maxOf(2, (size * scalePercent / 100) and 1.inv())
}
