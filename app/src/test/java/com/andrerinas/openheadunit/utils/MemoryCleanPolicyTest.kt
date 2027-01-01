package com.andrerinas.openheadunit.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryCleanPolicyTest {

    private val own = "com.carplay.kitkat"

    @Test
    fun `own app and system stacks are never candidates`() {
        assertTrue(MemoryCleanPolicy.isProtected(own, own))
        assertTrue(MemoryCleanPolicy.isProtected("android", own))
        assertTrue(MemoryCleanPolicy.isProtected("com.android.systemui", own))
        assertTrue(MemoryCleanPolicy.isProtected("com.android.phone", own))
        assertTrue(MemoryCleanPolicy.isProtected("com.android.bluetooth", own))
        assertTrue(MemoryCleanPolicy.isProtected("com.mediatek.bluetooth", own))
        assertTrue(MemoryCleanPolicy.isProtected("com.android.providers.telephony", own))
        // IMPORTANCE_BACKGROUND = 400
        assertFalse(MemoryCleanPolicy.isCandidate("com.android.bluetooth", own, 400, false))
        assertFalse(MemoryCleanPolicy.isCandidate(own, own, 400, false))
    }

    @Test
    fun `persistent and visible processes are kept, background ones are candidates`() {
        // IMPORTANCE_FOREGROUND = 100
        assertFalse(MemoryCleanPolicy.isCandidate("com.example.music", own, 100, false))
        // IMPORTANCE_VISIBLE = 200
        assertFalse(MemoryCleanPolicy.isCandidate("com.example.music", own, 200, false))
        // IMPORTANCE_SERVICE = 300
        assertTrue(MemoryCleanPolicy.isCandidate("com.example.music", own, 300, false))
        // IMPORTANCE_BACKGROUND = 400
        assertTrue(MemoryCleanPolicy.isCandidate("com.example.music", own, 400, false))
        assertFalse(MemoryCleanPolicy.isCandidate("com.example.music", own, 400, true))
    }
}
