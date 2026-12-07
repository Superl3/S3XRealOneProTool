package com.raphael.handmouse.imu

import org.junit.Assert.*
import org.junit.Test

class AuraImuMeasurementTest {
    private fun sample(t:Long)=ImuSample(t,0f,0f,0f,0f,0f,9.8f,25f)
    @Test fun measuredTimingUsesObservedDurationAndDeviceIntervals() {
        val m=AuraImuMeasurement(1_000_000L)
        for(i in 0..999) {
            val t=1_000_000L+i*1_000_000L
            m.sample(sample(t),t,t+2_000_000L)
        }
        val r=m.result(1_001_000_000L)
        assertEquals(1000,r.samples)
        assertEquals(1000.0,r.rate!!,.001)
        assertEquals(1000.0,r.deviceRate!!,.001)
        assertEquals(1.0,r.gapMeanMs!!,.001)
        assertEquals(2.0,r.arrivalAgeMeanMs!!,.001)
        assertEquals(9.8,r.accelerationNorm!!,.001)
        assertFalse(r.discontinuity)
    }
    @Test fun emptyAndNegativeClockAgeAreNotInventedLatency() {
        val m=AuraImuMeasurement(100)
        val empty=m.result(1_000_000)
        assertNull(empty.rate);assertNull(empty.deviceRate);assertNull(empty.arrivalAgeMeanMs)
        m.sample(sample(100),300,200)
        val r=m.result(1000)
        assertEquals(1,r.negativeAge);assertNull(r.arrivalAgeMeanMs)
        assertNull(r.deviceRate)
    }
    @Test fun backwardsDeviceClockInvalidatesCadenceAndRecordsFailure() {
        val m=AuraImuMeasurement(0)
        m.sample(sample(100),100,100)
        m.sample(sample(99),200,200)
        m.failure()
        val r=m.result(1000)
        assertTrue(r.discontinuity);assertNull(r.deviceRate);assertEquals(1,r.failures)
    }
}
