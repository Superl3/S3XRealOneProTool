package com.raphael.handmouse.capture

import org.junit.Assert.*
import org.junit.Test

class AuraNetworkEvidenceTest {
    private fun message(command: Int, body: ByteArray): ByteArray {
        val size = body.size
        return byteArrayOf((command shr 8).toByte(), command.toByte(), (size ushr 24).toByte(),
            (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()) + body
    }
    private fun nal(type: Int) = byteArrayOf(0, 0, 0, 1, (type shl 1).toByte(), 1, 42)
    @Test fun candidateNeedsFramingParameterSetsAndIrap() {
        val e = AuraNetworkEvidence()
        val first = message(0x2785, ByteArray(97) + nal(32) + nal(33) + nal(34))
        val second = message(0x2785, ByteArray(97) + nal(19))
        (first + second).forEach { e.feed(byteArrayOf(it)) }
        assertEquals(2, e.rgbMessages)
        assertTrue(e.candidate)
        assertNotNull(e.sample())
    }
    @Test fun rejectsInvalidOrUnrelatedData() {
        val e = AuraNetworkEvidence()
        e.feed(message(0x2785, nal(19)))
        assertFalse(e.candidate)
        e.feed(message(0x2786, nal(32) + nal(33) + nal(34)))
        assertFalse(e.candidate)
        assertNull(e.sample())
        e.feed(byteArrayOf(0x27, 0x85.toByte(), 0x7f, 0, 0, 0))
        assertTrue(e.framingRejected)
    }
    @Test fun onlyKnownLinkLocalSubnets() {
        assertEquals("169.254.1.1", AuraNetworkEvidence.peer("169.254.1.10"))
        assertEquals("169.254.2.1", AuraNetworkEvidence.peer("169.254.2.10"))
        assertNull(AuraNetworkEvidence.peer("192.168.1.10"))
        assertNull(AuraNetworkEvidence.peer("169.254.2.1"))
        assertNull(AuraNetworkEvidence.peer("169.254.3.10"))
    }
}
