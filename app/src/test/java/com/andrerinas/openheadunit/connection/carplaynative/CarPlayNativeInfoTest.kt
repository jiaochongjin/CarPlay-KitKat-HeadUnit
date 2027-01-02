package com.andrerinas.openheadunit.connection.carplaynative

import com.andrerinas.openheadunit.connection.carplaynative.airplay.InfoPlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayNativeInfoTest {

    private val product = CarPlayNativeProduct("Open Headunit", "OpenHeadunit1,1", "Open Headunit", "4.2.0", "1.0")

    @Test
    fun `default options keep 60 fps, audio enabled, left-hand drive, and display dpi`() {
        val cfg = CarPlayNativeInfo.config(product, "AA:BB:CC:DD:EE:FF", 1280, 736, 160)
        assertEquals(60L, cfg.main.fps)
        assertFalse(cfg.disableAudioOutput)
        assertFalse(cfg.rightHandDrive)
        assertFalse(cfg.main.uiNight)
        assertFalse(cfg.main.mapNight)
        assertEquals(InfoPlist.mmAtDpi(cfg.main.widthPixels, 160.0), cfg.main.widthPhysicalMm)
    }

    @Test
    fun `custom options forward RHD, night mode, audio sink off, clamped fps, and override dpi`() {
        val opts = CarPlayNativeOptions(
            rightHandDrive = true,
            nightMode = true,
            disableAudioOutput = true,
            fps = 30,
            overrideDpi = 240,
        )
        val cfg = CarPlayNativeInfo.config(product, "AA:BB:CC:DD:EE:FF", 1280, 736, 160, opts)
        assertTrue(cfg.rightHandDrive)
        assertTrue(cfg.disableAudioOutput)
        assertTrue(cfg.main.uiNight)
        assertTrue(cfg.main.mapNight)
        assertEquals(30L, cfg.main.fps)
        assertEquals(InfoPlist.mmAtDpi(cfg.main.widthPixels, 240.0), cfg.main.widthPhysicalMm)
    }

    @Test
    fun `fps is clamped to valid range`() {
        val low = CarPlayNativeInfo.config(product, "AA:BB:CC:DD:EE:FF", 1280, 720, 160, CarPlayNativeOptions(fps = 5))
        val high = CarPlayNativeInfo.config(product, "AA:BB:CC:DD:EE:FF", 1280, 720, 160, CarPlayNativeOptions(fps = 120))
        assertEquals(CarPlayNativeOptions.MIN_FPS.toLong(), low.main.fps)
        assertEquals(CarPlayNativeOptions.MAX_FPS.toLong(), high.main.fps)
    }

    @Test
    fun `auto CarPlay DPI uses recommended density for screen preset`() {
        val opts = CarPlayNativeOptions(
            overrideDpi = 0,
            displaySizePreset = com.andrerinas.openheadunit.utils.SystemOptimizer.DisplaySizePreset.STANDARD_9_10,
        )
        val cfg = CarPlayNativeInfo.config(product, "AA:BB:CC:DD:EE:FF", 1920, 1200, 320, opts)
        assertEquals(InfoPlist.mmAtDpi(cfg.main.widthPixels, 200.0), cfg.main.widthPhysicalMm)
    }

    @Test
    fun `smooth display scale shrinks the declared picture and keeps the density ratio`() {
        val opts = CarPlayNativeOptions(fps = 24, displayScalePercent = 75)
        val cfg = CarPlayNativeInfo.config(product, "AA:BB:CC:DD:EE:FF", 1024, 600, 160, opts)
        assertEquals(24L, cfg.main.fps)
        assertEquals(768L, cfg.main.widthPixels)
        assertEquals(450L, cfg.main.heightPixels)
        assertEquals(InfoPlist.mmAtDpi(768L, 160.0), cfg.main.widthPhysicalMm)
    }

    @Test
    fun `wireless config offers Opus and wired does not`() {
        val wired = CarPlayNativeInfo.config(product, "AA:BB:CC:DD:EE:FF", 1920, 720, 160, wireless = false)
        val wireless = CarPlayNativeInfo.config(product, "AA:BB:CC:DD:EE:FF", 1920, 720, 160, wireless = true)
        assertFalse(wired.offerOpus)
        assertTrue(wired.offerMainHighMedia.not())
        assertTrue(wireless.offerOpus)
        assertTrue(wireless.offerMainHighMedia)
    }

    @Test
    fun `scaledEven keeps dimensions even and at least two`() {
        assertEquals(768, CarPlayNativeInfo.scaledEven(1024, 75))
        assertEquals(450, CarPlayNativeInfo.scaledEven(600, 75))
        assertEquals(2, CarPlayNativeInfo.scaledEven(2, 50))
        assertEquals(1024, CarPlayNativeInfo.scaledEven(1024, 100))
    }
}
