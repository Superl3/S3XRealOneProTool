package com.raphael.handmouse.capture

import java.io.ByteArrayOutputStream

/** Independent bounded parser for a *hypothesis*, not a validated Aura protocol.
 * Other XREAL hardware reports a six-byte BE header and command 0x2785 for RGB HEVC.
 * An open port, a header, or an Annex-B marker alone never establishes a camera frame. */
internal class AuraNetworkEvidence {
    companion object {
        const val RGB_PORT = 52995
        const val SLAM_PORT = 52997
        const val MAX_PAYLOAD = 4 * 1024 * 1024
        const val MAX_SAMPLE = 12 * 1024 * 1024

        /** Reference host candidates only when the local address is on a reported glasses subnet. */
        fun peer(local: String): String? {
            val parts = local.split('.')
            if (parts.size != 4 || parts[0] != "169" || parts[1] != "254" ||
                parts[2] !in listOf("1", "2") || (parts[3].toIntOrNull() ?: -1) !in 2..254) return null
            return "169.254.${parts[2]}.1"
        }
    }

    private var header = ByteArray(6)
    private var headerUsed = 0
    private var payload: ByteArray? = null
    private var used = 0
    private var command = 0
    private val types = mutableMapOf<Int, Int>()
    private val messageIds = mutableMapOf<Int, Int>()
    private val slamLengths = mutableMapOf<Int, Int>()
    var slamMessages = 0
        private set
    private val offsets = mutableMapOf<Int, Int>()
    private val retainedTypes = mutableSetOf<Int>()
    private var retainedMessages = 0
    private var sampleFull = false
    private val annex = ByteArrayOutputStream()
    var framingRejected = false
        private set
    var messages = 0
        private set
    var rgbMessages = 0
        private set
    var annexMessages = 0
        private set
    var bytes = 0L
        private set
    val nalTypes: Map<Int, Int> get() = types.toMap()
    val hasParameterSets get() = listOf(32, 33, 34).all { (types[it] ?: 0) > 0 }
    val hasIrap get() = (16..23).any { (types[it] ?: 0) > 0 }
    val candidate get() = retainedMessages >= 2 && listOf(32, 33, 34).all { it in retainedTypes } &&
        (16..23).any { it in retainedTypes }
    val sampleSize get() = annex.size()

    fun feed(data: ByteArray, count: Int = data.size) {
        require(count in 0..data.size)
        bytes += count
        if (framingRejected) return
        var at = 0
        while (at < count) {
            if (payload == null) {
                val n = minOf(6 - headerUsed, count - at)
                data.copyInto(header, headerUsed, at, at + n)
                at += n; headerUsed += n
                if (headerUsed < 6) continue
                command = ((header[0].toInt() and 255) shl 8) or (header[1].toInt() and 255)
                var length = 0L
                for (i in 2..5) length = (length shl 8) or (header[i].toLong() and 255L)
                if (length > MAX_PAYLOAD || command == 0) {
                    framingRejected = true
                    return
                }
                payload = ByteArray(length.toInt())
                used = 0
            }
            val p = payload ?: continue
            val n = minOf(p.size - used, count - at)
            data.copyInto(p, used, at, at + n)
            at += n; used += n
            if (used == p.size) {
                messages++
                if (command in messageIds || messageIds.size < 24) messageIds[command] = (messageIds[command] ?: 0) + 1
                if (command == 0x2748) {
                    slamMessages++
                    if (p.size in slamLengths || slamLengths.size < 16) slamLengths[p.size] = (slamLengths[p.size] ?: 0) + 1
                }
                if (command == 0x2785) {
                    rgbMessages++
                    inspect(p)
                }
                payload = null; headerUsed = 0
            }
        }
    }

    private fun inspect(p: ByteArray) {
        fun codeLength(i: Int): Int {
            if (i < 0 || i + 4 >= p.size || p[i] != 0.toByte() || p[i+1] != 0.toByte()) return 0
            val start = when {
                p[i+2] == 1.toByte() -> 3
                i + 5 < p.size && p[i+2] == 0.toByte() && p[i+3] == 1.toByte() -> 4
                else -> return 0
            }
            val h0 = p[i+start].toInt() and 255
            val h1 = p[i+start+1].toInt() and 255
            return if (h0 and 128 == 0 && h1 and 7 != 0 && (h0 shr 1) and 63 <= 40) start else 0
        }
        // 97 is the offset verified on 1S, not Aura. Prefer it to start-code-shaped
        // metadata; fall back to a bounded candidate search and report the offset distribution.
        val first = if (codeLength(97) > 0) 97 else (0..minOf(256, p.size - 5)).firstOrNull { codeLength(it) > 0 } ?: return
        val found = mutableListOf<Int>()
        var i = first
        while (i + 4 < p.size) {
            val len = codeLength(i)
            if (len == 0) i++
            else { found += (p[i+len].toInt() shr 1) and 63; i += len + 2 }
        }
        if (found.isEmpty()) return
        annexMessages++
        offsets[first] = (offsets[first] ?: 0) + 1
        found.forEach { types[it] = (types[it] ?: 0) + 1 }
        if (!sampleFull && annex.size() + p.size - first <= MAX_SAMPLE) {
            annex.write(p, first, p.size - first)
            retainedMessages++
            retainedTypes += found
        } else sampleFull = true // Never skip a message then append later ones to a broken sample.
    }

    /** Only explicit user export; never store or log camera bytes by default. */
    fun sample(): ByteArray? = if (candidate && annex.size() > 0) annex.toByteArray() else null

    fun summary() = "bytes=$bytes messages=$messages rgbHeaders=$rgbMessages annexMessages=$annexMessages " +
        "messageIds=" + messageIds.entries.joinToString(",") { "0x"+it.key.toString(16)+":"+it.value } +
        " slamHeaders=$slamMessages slamLengths=$slamLengths nalTypes=$nalTypes offsets=$offsets sampleBytes=$sampleSize " +
        "parameterSets=$hasParameterSets irap=$hasIrap framingRejected=$framingRejected"
}
