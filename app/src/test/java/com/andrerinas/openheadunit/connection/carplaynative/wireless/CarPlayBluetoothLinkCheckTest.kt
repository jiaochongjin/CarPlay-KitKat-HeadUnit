package com.andrerinas.openheadunit.connection.carplaynative.wireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CarPlayBluetoothLinkCheckTest {

    @Test
    fun `instant connect without bytes looks unreal, slow or answered links do not`() {
        assertTrue(CarPlayBluetoothLinkCheck.looksUnreal(17L, 0L))
        assertFalse(CarPlayBluetoothLinkCheck.looksUnreal(17L, 1L))
        assertFalse(CarPlayBluetoothLinkCheck.looksUnreal(400L, 0L))
    }

    @Test
    fun `control connect to a service no phone offers decides the verdict`() {
        assertEquals(
            CarPlayBluetoothLinkCheck.Verdict.UNREAL,
            CarPlayBluetoothLinkCheck.verdict(controlConnected = true, controlMillis = 11L, adapterProven = false),
        )
        assertEquals(
            CarPlayBluetoothLinkCheck.Verdict.ADAPTER_PROVEN,
            CarPlayBluetoothLinkCheck.verdict(controlConnected = true, controlMillis = 11L, adapterProven = true),
        )
        assertEquals(
            CarPlayBluetoothLinkCheck.Verdict.PASSED,
            CarPlayBluetoothLinkCheck.verdict(controlConnected = false, controlMillis = 300L, adapterProven = false),
        )
        assertEquals(
            CarPlayBluetoothLinkCheck.Verdict.PASSED,
            CarPlayBluetoothLinkCheck.verdict(controlConnected = true, controlMillis = 300L, adapterProven = false),
        )
    }

    @Test
    fun `only an unreal verdict stops retries, a proven adapter retries a silent link`() {
        assertNotNull(CarPlayBluetoothLinkCheck.failure(CarPlayBluetoothLinkCheck.Verdict.UNREAL, CarPlayBluetoothLinkCheck.Trigger.SILENCE, 11L))
        assertNull(CarPlayBluetoothLinkCheck.failure(CarPlayBluetoothLinkCheck.Verdict.PASSED, CarPlayBluetoothLinkCheck.Trigger.SILENCE, 300L))
        assertNull(CarPlayBluetoothLinkCheck.failure(CarPlayBluetoothLinkCheck.Verdict.ADAPTER_PROVEN, CarPlayBluetoothLinkCheck.Trigger.FAILURE, 11L))
        assertNotNull(CarPlayBluetoothLinkCheck.failure(CarPlayBluetoothLinkCheck.Verdict.ADAPTER_PROVEN, CarPlayBluetoothLinkCheck.Trigger.SILENCE, 11L))
    }

    @Test
    fun `socket service missing failure is recognised and wrapped`() {
        val npe = NullPointerException("IBluetoothSocketManager.connectSocket failed")
        assertTrue(CarPlayBluetoothLinkCheck.socketServiceMissing(npe))
        val wrapped = CarPlayBluetoothLinkCheck.connectFailure(npe, "AA:BB:CC:DD:EE:FF")
        assertTrue(wrapped.message!!.contains(CarPlayBluetoothLinkCheck.NO_SOCKETS_MARK))
        val io = IOException("read failed")
        assertEquals(io, CarPlayBluetoothLinkCheck.connectFailure(io, "AA:BB:CC:DD:EE:FF"))
    }

    @Test
    fun `permission ioctl refusal is detected`() {
        assertTrue(CarPlayBluetoothLinkCheck.refusedIoctl(IOException("ioctl failed: EACCES (Permission denied)")))
        assertTrue(CarPlayBluetoothLinkCheck.refusedIoctl(IOException("flush", IOException("ioctl failed: EPERM"))))
        assertFalse(CarPlayBluetoothLinkCheck.refusedIoctl(IOException("Broken pipe")))
    }
}
