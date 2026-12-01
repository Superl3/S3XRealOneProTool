package com.raphael.handmouse.capture

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class AuraControlWireTest {
    private val w = AuraControlWire
    private fun hex(s: String) = s.split(' ').map { it.toInt(16).toByte() }.toByteArray()
    private fun frame(cmd: Int, data: ByteArray) = ByteBuffer.allocate(6 + data.size)
        .putShort(cmd.toShort()).putInt(data.size).put(data).array()
    private fun reply(cmd: Int, tx: Int, body: ByteArray) =
        frame(cmd, ByteBuffer.allocate(4 + body.size).putInt(tx).put(body).array())

    @Test fun documentedPackets() {
        assertArrayEquals(hex("27 1d 00 00 00 06 80 00 00 01 18 00"),
            w.request(AuraControlWire.Command.VERSION, 1))
        assertArrayEquals(hex("27 81 00 00 00 06 80 00 00 02 1a 00"),
            w.request(AuraControlWire.Command.RGB_START, 2))
        assertArrayEquals(hex("27 82 00 00 00 06 80 00 00 03 1a 00"),
            w.request(AuraControlWire.Command.RGB_STOP, 3))
    }
    @Test fun replyStatusIsNotAFrame() {
        assertTrue(w.parse(hex("22 00")).accepted)
        assertTrue(w.parse(hex("22 02 08 00")).accepted)
        assertFalse(w.parse(hex("22 02 08 01")).accepted)
        assertFalse(w.parse(hex("22 02 10 01")).accepted)
        assertEquals(1, w.parse(hex("22 02 10 01")).number)
        val ver = "1.16.1.04".toByteArray()
        assertEquals("1.16.1.04", w.version(byteArrayOf(0x22, (ver.size + 2).toByte(), 0x12, ver.size.toByte()) + ver))
    }
    @Test fun notificationsAndWrongTransactionCannotBecomeAck() {
        val mixed = frame(0x278a, byteArrayOf(1, 2, 3)) +
            reply(0x2781, 1, hex("22 00")) +
            reply(0x2781, Int.MIN_VALUE or 2, hex("22 00")) +
            reply(0x2781, 2, hex("22 02 08 01"))
        val out = ByteArrayOutputStream()
        val events = mutableListOf<Int>()
        val input = object : ByteArrayInputStream(mixed) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(1, len))
        }
        val response = w.exchange(input, out, AuraControlWire.Command.RGB_START, 2) { cmd, _ -> events.add(cmd) }
        assertFalse(w.parse(response).accepted)
        assertEquals(listOf(0x278a, 0x2781, 0x2781), events)
        assertArrayEquals(w.request(AuraControlWire.Command.RGB_START, 2), out.toByteArray())
    }
    @Test fun malformedOrTruncatedFramesFailClosed() {
        for (bad in listOf("22 03 08 00", "22 00 00", "22 02 28 00"))
            assertTrue(runCatching { w.parse(hex(bad)) }.isFailure)
        assertTrue(runCatching { w.version(hex("22 00")) }.isFailure)
        for (bad in listOf("27 81 7f ff ff ff", "27 81 00 00 00 06 00"))
            assertTrue(runCatching {
                w.exchange(ByteArrayInputStream(hex(bad)), ByteArrayOutputStream(), AuraControlWire.Command.RGB_START, 1)
            }.isFailure)
    }
}
