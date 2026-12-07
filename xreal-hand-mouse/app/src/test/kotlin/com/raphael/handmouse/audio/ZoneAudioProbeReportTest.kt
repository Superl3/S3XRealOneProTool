package com.raphael.handmouse.audio

import org.junit.Assert.*
import org.junit.Test

class ZoneAudioProbeReportTest {
    @Test fun aggregateReplyIsStrictAndDoesNotEnableControl() {
        val r=ZoneAudioProbeReport(ZoneAudioProbeReport.Access.READ,5,3,2,2,1,true,false)
        assertEquals(r,ZoneAudioProbeReport.decode(r.encode()))
        assertFalse(r.backendVerified)
        assertFalse(r.copy(getterDeclared=true).backendVerified)
        assertNull(ZoneAudioProbeReport.decode("ZA1|READ|3|4|1|2|1|1|0"))
        assertNull(ZoneAudioProbeReport.decode("ZA1|READ|3|3|4|2|1|1|0"))
        assertNull(ZoneAudioProbeReport.decode("ZA1|READ|3|3|2|2|3|1|0"))
        assertNull(ZoneAudioProbeReport.decode("ZA1|READ|3|3|2|2|1|2|0"))
        assertNull(ZoneAudioProbeReport.decode("ZA1|QUERY_DENIED|3|0|0|0|0|0|0"))
        assertNull(ZoneAudioProbeReport.decode(r.encode()+"|10042"))
    }
    @Test fun probeInputsBoundedAndNoSystemUid() {
        assertTrue(ZoneAudioProbeReport.validUids(intArrayOf()))
        assertTrue(ZoneAudioProbeReport.validUids(intArrayOf(10001,10002)))
        assertFalse(ZoneAudioProbeReport.validUids(intArrayOf(1000)))
        assertFalse(ZoneAudioProbeReport.validUids(intArrayOf(10001,10001)))
        assertFalse(ZoneAudioProbeReport.validUids(intArrayOf(10001,10002,10003)))
    }
}
