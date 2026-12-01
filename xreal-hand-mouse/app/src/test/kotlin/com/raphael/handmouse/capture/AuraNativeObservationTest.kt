package com.raphael.handmouse.capture

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test

class AuraNativeObservationTest {
    private fun frame(id: Int, data: ByteArray) = ByteBuffer.allocate(6 + data.size)
        .putShort(id.toShort()).putInt(data.size).put(data).array()
    private fun nal(t: Int) = byteArrayOf(0,0,0,1,(t shl 1).toByte(),1,42)
    private fun run(rgb: ByteArray, slam: ByteArray, fail: Boolean = false): AuraNativeObservation.Result {
        val closed = mutableListOf<Int>()
        val result = AuraNativeObservation(open = { port ->
            if (fail && port == 52997) error("unavailable")
            val input = ByteArrayInputStream(if (port == 52995) rgb else slam)
            object : Socket() {
                override fun getInputStream(): InputStream = input
                override fun getOutputStream(): OutputStream = error("Passive observation must never write")
                override fun close() { closed += port }
            }
        }, live = { true }, log = {}, observationMs = 1000).run()
        assertEquals(if (fail) listOf(52995) else listOf(52995,52997), closed)
        return result
    }

    @Test fun noBytesAndPartialConnectionRemainSeparate() {
        // A peer that closes immediately did not provide a full observation window.
        assertEquals("NATIVE_PARTIAL_NO_DATA", run(byteArrayOf(), byteArrayOf()).verdict)
        assertEquals("NATIVE_PARTIAL_NO_DATA", run(byteArrayOf(), byteArrayOf(), true).verdict)
    }
    @Test fun quietSocketsRemainOpenForObservation() {
        val r = AuraNativeObservation(open = {
            object : Socket() {
                override fun getInputStream(): InputStream = object : InputStream() {
                    override fun read(): Int {
                        Thread.sleep(15)
                        throw SocketTimeoutException("quiet")
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int = read()
                }
                override fun getOutputStream(): OutputStream = error("Must not write")
                override fun close() = Unit
            }
        }, live = { true }, log = {}, observationMs = 50).run()
        assertEquals("NATIVE_NO_DATA", r.verdict)
        assertNull(r.bundle)
    }

    @Test fun slamFramingOnlyAndExplicitRawBundle() {
        val data = frame(0x2748, ByteArray(8)) + frame(0x2748, ByteArray(8))
        val r = run(byteArrayOf(), data)
        assertEquals("NATIVE_SLAM_FRAMING_CANDIDATE", r.verdict)
        ZipInputStream(ByteArrayInputStream(r.bundle!!)).use {
            assertEquals("port-52997-raw-prefix.bin", it.nextEntry.name)
            assertArrayEquals(data, it.readBytes())
            assertEquals("summary.txt", it.nextEntry.name)
        }
    }
    @Test fun rgbCandidateAndRawBundle() {
        val data = frame(0x2785, ByteArray(97) + nal(32)+nal(33)+nal(34)) +
            frame(0x2785, ByteArray(97) + nal(19))
        val r = run(data, byteArrayOf())
        assertEquals("NATIVE_HEVC_CANDIDATE_ONLY", r.verdict)
        ZipInputStream(ByteArrayInputStream(r.bundle!!)).use {
            assertEquals("port-52995-raw-prefix.bin", it.nextEntry.name)
            it.readBytes()
            assertEquals("rgb-candidate.hevc", it.nextEntry.name)
            assertArrayEquals(nal(32)+nal(33)+nal(34)+nal(19), it.readBytes())
        }
    }
    @Test fun getterFramesNeverContainSetBody() {
        val version = AuraControlWire.request(AuraControlWire.Command.FACTORY_CALIBRATION, 1)
        assertArrayEquals(byteArrayOf(0x27,0x1f,0,0,0,6,0x80.toByte(),0,0,1,0x18,0), version)
        val anchor = AuraControlWire.request(AuraControlWire.Command.SPATIAL_ANCHOR_STATE, 1)
        assertArrayEquals(byteArrayOf(0x28,0xa4.toByte(),0,0,0,6,0x80.toByte(),0,0,1,0x18,0), anchor)
    }
}
