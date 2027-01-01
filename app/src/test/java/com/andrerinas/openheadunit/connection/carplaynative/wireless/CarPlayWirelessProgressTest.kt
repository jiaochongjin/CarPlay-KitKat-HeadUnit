package com.andrerinas.openheadunit.connection.carplaynative.wireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class CarPlayWirelessProgressTest {

    @Before
    fun reset() {
        CarPlayWirelessProgressTracker.clear()
    }

    @Test
    fun `clear leaves no progress so the home falls back to its default text`() {
        CarPlayWirelessProgressTracker.set(CarPlayWirelessStage.WAITING_FOR_PHONE, "网络 ca · 192.168.43.1 · 信道 6")
        CarPlayWirelessProgressTracker.clear()
        assertNull(CarPlayWirelessProgressTracker.progress.value)
    }

    @Test
    fun `advance walks the steps forward and keeps the last detail`() {
        CarPlayWirelessProgressTracker.set(CarPlayWirelessStage.WAITING_FOR_PHONE, "网络 ca · 192.168.43.1 · 信道 6")
        CarPlayWirelessProgressTracker.advance(CarPlayWirelessStage.BLUETOOTH)
        assertEquals(CarPlayWirelessStage.BLUETOOTH, CarPlayWirelessProgressTracker.progress.value?.stage)
        assertEquals("网络 ca · 192.168.43.1 · 信道 6", CarPlayWirelessProgressTracker.progress.value?.detail)
        CarPlayWirelessProgressTracker.advance(CarPlayWirelessStage.WIFI_SENT)
        assertEquals(CarPlayWirelessStage.WIFI_SENT, CarPlayWirelessProgressTracker.progress.value?.stage)
    }

    @Test
    fun `a late callback from an earlier step cannot rewind the card`() {
        CarPlayWirelessProgressTracker.set(CarPlayWirelessStage.STREAMING)
        CarPlayWirelessProgressTracker.advance(CarPlayWirelessStage.BLUETOOTH)
        assertEquals(CarPlayWirelessStage.STREAMING, CarPlayWirelessProgressTracker.progress.value?.stage)
    }

    @Test
    fun `a failure is shown even from an earlier step and outranks the progress before it`() {
        CarPlayWirelessProgressTracker.set(CarPlayWirelessStage.WIFI_SENT)
        CarPlayWirelessProgressTracker.advance(CarPlayWirelessStage.FAILED, "iPhone 拒绝了 MFi 认证")
        assertEquals(CarPlayWirelessStage.FAILED, CarPlayWirelessProgressTracker.progress.value?.stage)
        assertEquals("iPhone 拒绝了 MFi 认证", CarPlayWirelessProgressTracker.progress.value?.detail)
    }

    @Test
    fun `a new attempt set rewinds the steps and clears the old failure`() {
        CarPlayWirelessProgressTracker.set(CarPlayWirelessStage.FAILED, "蓝牙连接已断开（eof）")
        CarPlayWirelessProgressTracker.set(CarPlayWirelessStage.STARTING)
        assertEquals(CarPlayWirelessStage.STARTING, CarPlayWirelessProgressTracker.progress.value?.stage)
        assertNull(CarPlayWirelessProgressTracker.progress.value?.detail)
        CarPlayWirelessProgressTracker.advance(CarPlayWirelessStage.BLUETOOTH, "iPhone · 网络 ca")
        assertEquals("iPhone · 网络 ca", CarPlayWirelessProgressTracker.progress.value?.detail)
    }

    @Test
    fun `session end puts the card back on waiting with the network line`() {
        CarPlayWirelessProgressTracker.set(CarPlayWirelessStage.STREAMING, "网络 ca · 192.168.43.1 · 信道 6")
        CarPlayWirelessProgressTracker.set(CarPlayWirelessStage.WAITING_FOR_PHONE, "网络 ca · 192.168.43.1 · 信道 6")
        assertEquals(CarPlayWirelessStage.WAITING_FOR_PHONE, CarPlayWirelessProgressTracker.progress.value?.stage)
    }
}
