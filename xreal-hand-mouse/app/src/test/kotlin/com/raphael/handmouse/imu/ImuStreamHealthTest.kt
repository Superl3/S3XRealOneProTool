package com.raphael.handmouse.imu

import org.junit.Assert.*
import org.junit.Test

class ImuStreamHealthTest {
    private fun sample(t: Long, gx: Float = 0f) = ImuSample(t, gx, 0f, 0f, 0f, 9.81f, 0f, 20f)
    @Test fun tcpWithoutReportsExpires() {
        val h = ImuStreamHealth(100)
        assertFalse(h.expired(2_000_000_099L))
        assertTrue(h.expired(2_000_000_100L))
    }
    @Test fun invalidAndDuplicateReportsDoNotRefresh() {
        val h = ImuStreamHealth(0)
        assertTrue(h.accept(sample(1), 10))
        assertFalse(h.accept(sample(2, Float.POSITIVE_INFINITY), 1_000_000_000L))
        assertFalse(h.accept(sample(1), 1_000_000_000L))
        assertFalse(h.accept(sample(0), 1_000_000_000L))
        assertEquals(10L, h.lastValidNs)
        assertTrue(h.expired(2_000_000_010L))
    }
    @Test fun newConnectionStartsNewClockAndBackoffIsBounded() {
        assertTrue(ImuStreamHealth(10).accept(sample(0), 10))
        assertEquals(500L, ImuStreamHealth.backoffMs(0))
        assertEquals(8000L, ImuStreamHealth.backoffMs(999))
    }
}
