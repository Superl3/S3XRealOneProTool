package com.raphael.handmouse.capture

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

/** Independent implementation of the documented XREAL TCP control framing. Only this
 * closed command set is exposed; camera state/config are cross-model hypotheses on Aura. */
internal object AuraControlWire {
    const val PORT = 52999
    const val MAX_BODY = 512 * 1024
    enum class Command(val id: Int, val mutation: Boolean) {
        VERSION(0x271d, false), FACTORY_CALIBRATION(0x271f, false), SPATIAL_ANCHOR_STATE(10404, false),
        RGB_STATE(0x2784, false), RGB_CONFIG(0x2803, false),
        RGB_START(0x2781, true), RGB_STOP(0x2782, true)
    }
    data class Reply(val status: Int?, val number: Int?, val text: String?) {
        val accepted: Boolean get() = (status == null || status == 0) && number == null && text == null
    }
    data class Frame(val command: Int, val payload: ByteArray)

    fun request(command: Command, transaction: Int): ByteArray {
        require(transaction > 0)
        return ByteBuffer.allocate(12).putShort(command.id.toShort()).putInt(6)
            .putInt(transaction or Int.MIN_VALUE).put(if (command.mutation) 0x1a.toByte() else 0x18.toByte())
            .put(0.toByte()).array()
    }

    private fun readExact(input: InputStream, size: Int, deadline: Long): ByteArray {
        val bytes = ByteArray(size)
        var at = 0
        while (at < size) {
            if (System.nanoTime() - deadline >= 0) throw SocketTimeoutException("Control reply deadline")
            val n = try { input.read(bytes, at, size - at) } catch (_: SocketTimeoutException) { continue }
            if (n < 0) throw EOFException("Control link ended after $at/$size bytes")
            at += n
        }
        return bytes
    }

    fun exchange(input: InputStream, output: OutputStream, command: Command, transaction: Int,
                 timeoutMs: Long = 2500, event: (Int, Int) -> Unit = { _, _ -> }): ByteArray {
        require(timeoutMs in 1..10_000)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        output.write(request(command, transaction))
        output.flush()
        repeat(128) {
            val h = ByteBuffer.wrap(readExact(input, 6, deadline))
            val id = h.short.toInt() and 65535
            val length = h.int
            require(length in 0..MAX_BODY) { "Invalid control length $length" }
            val body = readExact(input, length, deadline)
            if (id == command.id && body.size >= 4 && ByteBuffer.wrap(body).int == transaction) {
                return body.copyOfRange(4, body.size)
            }
            // Notifications can have no transaction field, including 0x278a. Do not interpret their contents.
            event(id, length)
        }
        error("Too many unmatched control frames")
    }

    private class Reader(private val data: ByteArray) {
        var pos = 0
        val done get() = pos == data.size
        fun number(): Int {
            var value = 0L
            for (shift in 0..28 step 7) {
                require(pos < data.size) { "Truncated protobuf varint" }
                val b = data[pos++].toInt() and 255
                value = value or ((b and 127).toLong() shl shift)
                if (b and 128 == 0) {
                    require(value <= Int.MAX_VALUE) { "Protobuf integer overflow" }
                    return value.toInt()
                }
            }
            error("Oversized protobuf varint")
        }
        fun bytes(): ByteArray {
            val n = number()
            require(n <= data.size - pos) { "Truncated protobuf field" }
            return data.copyOfRange(pos, pos + n).also { pos += n }
        }
    }

    fun parse(body: ByteArray): Reply {
        val root = Reader(body)
        require(root.number() == 0x22) { "Unexpected response root" }
        val r = Reader(root.bytes())
        require(root.done) { "Trailing response data" }
        var status: Int? = null
        var number: Int? = null
        var text: String? = null
        while (!r.done) when (r.number()) {
            0x08 -> { require(status == null); status = r.number() }
            0x10 -> { require(number == null && text == null); number = r.number() }
            0x12 -> { require(text == null && number == null); text = r.bytes().toString(Charsets.UTF_8) }
            else -> error("Unrecognized response field")
        }
        return Reply(status, number, text)
    }

    fun version(body: ByteArray): String {
        val r = parse(body)
        require(r.status == null || r.status == 0) { "Version request rejected: ${r.status}" }
        val version = r.text ?: error("No software version in response")
        require(version.matches(Regex("[A-Za-z0-9._-]{1,100}")) && version.any { it.isDigit() }) {
            "Unexpected version string"
        }
        return version
    }
}
