package com.raphael.handmouse.capture

import kotlin.math.abs

/** Independently implemented device selection and standard UVC descriptor policy. */
object AuraCameraPolicy {
    fun isAura(vid: Int, pid: Int) = vid == 0x3318 && pid == 0x043A

    /** The legacy HID USB-configuration sequence is verified only for Gina, never for Aura. */
    fun permitsLegacyCameraControl(vid: Int, pid: Int) = vid == 0x3318 && pid == 0x0436

    /** Presence of a VideoStreaming descriptor is not evidence of a supported data path. */
    enum class UvcAvailability { NOT_EXPOSED, UNSUPPORTED_ENDPOINT, BULK_CANDIDATE }
    data class InterfaceShape(val interfaceClass: Int, val subclass: Int, val alternate: Int, val bulkIn: Boolean)

    fun uvcAvailability(interfaces: List<InterfaceShape>): UvcAvailability {
        val video = interfaces.filter { it.interfaceClass == 14 && it.subclass == 2 }
        return when {
            video.isEmpty() -> UvcAvailability.NOT_EXPOSED
            video.any { it.alternate == 0 && it.bulkIn } -> UvcAvailability.BULK_CANDIDATE
            else -> UvcAvailability.UNSUPPORTED_ENDPOINT
        }
    }

    fun isPuck(manufacturer: String, model: String): Boolean =
        manufacturer.equals("Google", ignoreCase = true) &&
            (model.equals("Aura", ignoreCase = true) || model.equals("Android XR Puck", ignoreCase = true))

    data class Mode(val format: Int, val frame: Int, val width: Int, val height: Int,
                    val subtype: Int, val interval100ns: Int)

    private const val TARGET_INTERVAL = 333_333L

    /** Only class-specific descriptors belonging to the selected VideoStreaming interface.
     * Do not assume format indices, codecs, frame dimensions or that a 60 fps mode exists. */
    fun modes(raw: ByteArray, interfaceId: Int): List<Mode> {
        val out = mutableListOf<Mode>()
        var inVideo = false
        var format = 0
        var subtype = 0
        var pos = 0
        while (pos + 2 <= raw.size) {
            val length = raw[pos].toInt() and 255
            if (length < 2 || length > raw.size - pos) break
            fun u8(offset: Int) = raw[pos + offset].toInt() and 255
            fun u16(offset: Int) = u8(offset) or (u8(offset + 1) shl 8)
            fun u32(offset: Int): Long = (0..3).fold(0L) { a, i -> a or (u8(offset + i).toLong() shl (8 * i)) }
            if (u8(1) == 4) {
                inVideo = length >= 9 && u8(2) == interfaceId && u8(3) == 0 && u8(5) == 14 && u8(6) == 2
                format = 0
                subtype = 0
            } else if (inVideo && length >= 3 && u8(1) == 0x24) {
                when (u8(2)) {
                    0x06 -> { format = if (length >= 7) u8(3) else 0; subtype = 0x06 }
                    0x10 -> {
                        val fourcc = if (length >= 23) (5..8).map { u8(it).toChar() }.joinToString("").uppercase() else ""
                        format = if (fourcc in setOf("HEVC", "H265", "HVC1", "HEV1")) u8(3) else 0
                        subtype = 0x10
                    }
                    0x04, 0x12, 0x13, 0x0a, 0x0c -> { format = 0; subtype = 0 }
                    0x07, 0x11 -> if (format > 0 && length >= 26 &&
                        ((u8(2) == 0x07 && subtype == 0x06) || (u8(2) == 0x11 && subtype == 0x10))) {
                        val width = u16(5)
                        val height = u16(7)
                        val count = u8(if (subtype == 0x06) 25 else 21)
                        val interval = if (count == 0 && length >= 38) {
                            val lo = u32(26); val hi = u32(30); val step = u32(34)
                            if (lo > 0 && hi >= lo && step > 0) {
                                val target = TARGET_INTERVAL.coerceIn(lo, hi)
                                (lo + ((target - lo + step / 2) / step) * step).let {
                                    if (it > hi) lo + ((hi - lo) / step) * step else it
                                }
                            } else null
                        } else if (count > 0 && length >= 26 + 4 * count) {
                            (0 until count).map { u32(26 + 4 * it) }.filter { it > 0 }
                                .minByOrNull { abs(it - TARGET_INTERVAL) }
                        } else null
                        if (width >= 640 && height > 0 && width >= height && u8(3) > 0 &&
                            interval != null && interval in 1L..Int.MAX_VALUE.toLong()) {
                            out += Mode(format, u8(3), width, height, subtype, interval.toInt())
                        }
                    }
                }
            }
            pos += length
        }
        return out.distinct()
    }

    fun order(modes: List<Mode>, preferHevc: Boolean, largestHevc: Boolean): List<Mode> =
        modes.sortedWith(compareBy<Mode> {
            if ((it.subtype == 0x10) == preferHevc) 0 else 1
        }.thenBy { abs(it.interval100ns.toLong() - TARGET_INTERVAL) }
            .thenBy { if (it.subtype == 0x10 && largestHevc) -it.width.toLong() * it.height else it.width.toLong() * it.height })
}
