package com.andrerinas.openheadunit.connection.carplaynative.wireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayControlProbeTest {

    @Test
    fun `connect probe request matches DiPlay format`() {
        val req = CarPlayControlProbe.connectRequest(
            host = "192.168.43.55",
            port = 54123,
            sourceVersion = "320.17",
            deviceId = "aa:bb:cc:dd:ee:ff",
        )
        assertEquals(
            "GET /ctrl-int/1/connect HTTP/1.1\r\n" +
                "Host: 192.168.43.55:54123\r\n" +
                "User-Agent: AirPlay/320.17\r\n" +
                "AirPlay-Receiver-Device-ID: AABBCCDDEEFF\r\n" +
                "Connection: close\r\n" +
                "\r\n",
            req,
        )
    }

    @Test
    fun `outcome recognises 2xx status lines`() {
        assertTrue(CarPlayControlProbe.Outcome("HTTP/1.1 200 OK", 1).ok)
        assertTrue(CarPlayControlProbe.Outcome("HTTP/1.1 204 No Content", 2).ok)
        assertFalse(CarPlayControlProbe.Outcome("HTTP/1.1 404 Not Found", 3).ok)
        assertFalse(CarPlayControlProbe.Outcome(null, 7, "ConnectException").ok)
    }
}
