package com.raphael.handmouse.capture

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Independent implementation of the documented XREAL TCP control framing. Only this
 * closed command set is exposed; camera state/config are cross-model hypotheses on Aura. */
internal object AuraControlWire {
    const val PORT = 52999
    const val MAX_BODY = 512 * 1024
    enum class Command(val id: Int, val mutation: Boolean, val hardware: Boolean = false, val booleanSetter: Boolean = false) {
        VERSION(0x271d, false), FACTORY_CALIBRATION(0x271f, false), SPATIAL_ANCHOR_STATE(10404, false),
        RGB_STATE(0x2784, false), RGB_CONFIG(0x2803, false),
        RGB_START(0x2781, true), RGB_STOP(0x2782, true),
        STEREO_STATE(10273,false,true), STEREO_SET(10274,true,true,true),
        ULTRAWIDE_STATE(10277,false,true), ULTRAWIDE_SET(10278,true,true,true),
        SPATIAL_ANCHOR_SET(10405,true,true,true),
        // Explicit hardware getter uses the documented field-3 request. The legacy camera
        // observation command with the same numeric ID retains its existing wire encoding.
        ANCHOR_GET(10404,false,true),
        FILM_COUNT(10021,false,true), FILM_GET(10022,false,true), FILM_SET(10023,true,true),
        SCREEN_RANGE(10396,false,true), SCREEN_GET(10397,false,true), SCREEN_SET(10398,true,true),
        RECENTER(10279,true,true),
        SPACE_GET(10421,false,true), DUTY_GET(10065,false,true), EDID_GET(10078,false,true),
        // Only explicit follow recovery, never a hover/scene or EDID mutation.
        SPACE_FOLLOW(10284,true,true,true)
    }
    data class Reply(val status:Int?,val number:Int?,val text:String?,
                     val valueFloat:Float?=null,val rangeMax:Float?=null) {
        val success get()=status==null || status==0
        val accepted get()=success && number==null && text==null && valueFloat==null && rangeMax==null
    }
    data class Frame(val command: Int, val payload: ByteArray)

    fun request(command:Command,transaction:Int,enabled:Boolean?=null,level:Int?=null,
                size:Float?=null):ByteArray {
        require(transaction>0)
        require(command.booleanSetter==(enabled!=null))
        require(command!=Command.SPACE_FOLLOW || enabled==true)
        require((command==Command.FILM_SET)==(level!=null))
        require((command==Command.SCREEN_SET)==(size!=null))
        require(level==null || level in 0..15)
        require(size==null || size.isFinite() && size in .5f..1.5f)
        // Preserve legacy camera/version framing. Hardware settings are typed field-3
        // requests: integer field 1, or protobuf fixed32 field 1 (little endian).
        val payload=when {
            size!=null -> byteArrayOf(0x1a,5,0x0d)+ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(size).array()
            level!=null && level!=0 -> byteArrayOf(0x1a,2,8,level.toByte())
            enabled==true -> byteArrayOf(0x1a,2,8,1)
            else -> byteArrayOf(if(command.mutation || command.hardware) 0x1a else 0x18,0)
        }
        return ByteBuffer.allocate(10+payload.size).putShort(command.id.toShort()).putInt(4+payload.size)
            .putInt(transaction or Int.MIN_VALUE).put(payload).array()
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
                 timeoutMs: Long = 2500, enabled: Boolean? = null, level:Int?=null,
                 size:Float?=null,event: (Int, Int) -> Unit = { _, _ -> }): ByteArray {
        require(timeoutMs in 1..10_000)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        output.write(request(command, transaction, enabled,level,size))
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
        fun fixed32():Float {
            require(data.size-pos>=4) { "Truncated protobuf fixed32" }
            val value=ByteBuffer.wrap(data,pos,4).order(ByteOrder.LITTLE_ENDIAN).float
            pos+=4
            require(value.isFinite()) { "Nonfinite setting reply" }
            return value
        }
        fun bytes(): ByteArray {
            val n = number()
            require(n <= data.size - pos) { "Truncated protobuf field" }
            return data.copyOfRange(pos, pos + n).also { pos += n }
        }
    }

    fun parse(body:ByteArray,allowFloat:Boolean=false):Reply {
        val root = Reader(body)
        require(root.number() == 0x22) { "Unexpected response root" }
        val r = Reader(root.bytes())
        require(root.done) { "Trailing response data" }
        var status: Int? = null
        var number: Int? = null
        var text:String?=null
        var valueFloat:Float?=null
        var rangeMax:Float?=null
        while(!r.done) when(r.number()) {
            0x08 -> { require(status==null); status=r.number() }
            0x10 -> { require(number==null && text==null && valueFloat==null && rangeMax==null); number=r.number() }
            0x12 -> { require(text==null && number==null && valueFloat==null && rangeMax==null); text=r.bytes().toString(Charsets.UTF_8) }
            0x15 -> { require(allowFloat && valueFloat==null && number==null && text==null); valueFloat=r.fixed32() }
            0x1d -> { require(allowFloat && rangeMax==null && number==null && text==null); rangeMax=r.fixed32() }
            else -> error("Unrecognized response field")
        }
        return Reply(status,number,text,valueFloat,rangeMax)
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
