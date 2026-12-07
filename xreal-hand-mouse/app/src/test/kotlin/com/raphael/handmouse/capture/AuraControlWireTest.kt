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
    @Test fun displayDiagnosticsAreReadOnlyAndFollowCannotRequestHover() {
        assertArrayEquals(hex("28 b5 00 00 00 06 80 00 00 01 1a 00"),
            w.request(AuraControlWire.Command.SPACE_GET,1))
        assertArrayEquals(hex("27 51 00 00 00 06 80 00 00 01 1a 00"),
            w.request(AuraControlWire.Command.DUTY_GET,1))
        assertArrayEquals(hex("28 2c 00 00 00 08 80 00 00 01 1a 02 08 01"),
            w.request(AuraControlWire.Command.SPACE_FOLLOW,1,enabled=true))
        assertThrows(IllegalArgumentException::class.java) {
            w.request(AuraControlWire.Command.SPACE_FOLLOW,1,enabled=false)
        }
        assertFalse(AuraControlWire.Command.EDID_GET.mutation)
    }
    @Test fun typedOpticalPacketsAndStrictFloatReplies() {
        assertArrayEquals(hex("27 27 00 00 00 08 80 00 00 01 1a 02 08 04"),
            w.request(AuraControlWire.Command.FILM_SET,1,level=4))
        assertArrayEquals(hex("27 27 00 00 00 06 80 00 00 01 1a 00"),
            w.request(AuraControlWire.Command.FILM_SET,1,level=0))
        assertArrayEquals(hex("28 9e 00 00 00 0b 80 00 00 01 1a 05 0d 00 00 80 3f"),
            w.request(AuraControlWire.Command.SCREEN_SET,1,size=1f))
        val body=hex("22 0a 15 00 00 00 3f 1d 00 00 c0 3f")
        assertThrows(IllegalArgumentException::class.java) { w.parse(body) }
        val r=w.parse(body,allowFloat=true)
        assertEquals(.5f,r.valueFloat!!,0f)
        assertEquals(1.5f,r.rangeMax!!,0f)
        assertFalse(r.accepted)
        assertThrows(IllegalArgumentException::class.java) { w.request(AuraControlWire.Command.FILM_SET,1,level=16) }
        assertThrows(IllegalArgumentException::class.java) { w.request(AuraControlWire.Command.SCREEN_SET,1,size=Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { w.request(AuraControlWire.Command.RGB_START,1,level=1) }
        assertThrows(IllegalArgumentException::class.java) { w.parse(hex("22 05 15 00 00 c0 7f"),allowFloat=true) }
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
