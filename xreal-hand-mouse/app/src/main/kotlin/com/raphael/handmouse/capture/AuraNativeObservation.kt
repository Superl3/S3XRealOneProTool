package com.raphael.handmouse.capture

import java.io.ByteArrayOutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Observe streams produced by an already selected native OSD mode. Never writes to a socket.
 * Both inputs are opened on the same selected USB route and sampled within a shared deadline.
 * Samples are retained in memory only, for explicit local export. */
internal class AuraNativeObservation(
    private val open: (Int) -> Socket,
    private val live: () -> Boolean,
    private val log: (String) -> Unit,
    private val observationMs: Long = 8_000,
) {
    data class Result(val verdict: String, val bundle: ByteArray?)
    private class Port(val number: Int, val socket: Socket) {
        val input = socket.getInputStream()
        val evidence = AuraNetworkEvidence()
        val prefix = ByteArrayOutputStream()
        var ended = false
        var eof = false
        var firstMs: Long? = null
        var readFailed = false
    }

    fun run(): Result {
        require(observationMs in 1..8_000)
        val ports = mutableListOf<Port>()
        try {
            for (number in listOf(AuraNetworkEvidence.RGB_PORT, AuraNetworkEvidence.SLAM_PORT)) {
                if (!live()) break
                var socket: Socket? = null
                try {
                    val opened = open(number)
                    socket = opened
                    ports += Port(number, opened)
                    log("Native observe connected $number; no application payload sent")
                } catch (e: Exception) {
                    runCatching { socket?.close() }
                    log("Native observe $number connect failed: ${e.javaClass.simpleName}")
                }
            }
            if (!live()) return Result("NATIVE_CANCELLED", null)
            if (ports.isEmpty()) return Result("NATIVE_NO_LINK", null)
            val started = System.nanoTime()
            // Each stream has its own blocking reader (open() supplies a 250 ms SO_TIMEOUT).
            // Silence on SLAM must not throttle a busy RGB socket, or vice versa.
            val readers = ports.map { p ->
                Thread({ sample(p, started) }, "AuraNative-${p.number}").apply { start() }
            }
            try {
                readers.forEach { it.join() }
            } catch (e: InterruptedException) {
                ports.forEach { runCatching { it.socket.close() } }
                Thread.currentThread().interrupt()
                return Result("NATIVE_CANCELLED", null)
            }
            ports.forEach {
                log("Native observe ${it.number}: firstBytesMs=${it.firstMs} eof=${it.eof} readFailed=${it.readFailed} " +
                    it.evidence.summary())
            }
            if (!live()) return Result("NATIVE_CANCELLED", null)
            val rgb = ports.firstOrNull { it.number == AuraNetworkEvidence.RGB_PORT }?.evidence
            val slam = ports.firstOrNull { it.number == AuraNetworkEvidence.SLAM_PORT }?.evidence
            val verdict = when {
                rgb?.candidate == true -> "NATIVE_HEVC_CANDIDATE_ONLY"
                (slam?.slamMessages ?: 0) >= 2 -> "NATIVE_SLAM_FRAMING_CANDIDATE"
                ports.any { it.evidence.bytes > 0 } -> "NATIVE_DATA_ONLY"
                ports.size < 2 || ports.any { it.readFailed || it.eof } -> "NATIVE_PARTIAL_NO_DATA"
                else -> "NATIVE_NO_DATA"
            }
            if (ports.none { it.prefix.size() > 0 }) return Result(verdict, null)
            val output = ByteArrayOutputStream()
            ZipOutputStream(output).use { zip ->
                fun entry(name: String, bytes: ByteArray) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                }
                for (p in ports) {
                    if (p.prefix.size() > 0) entry("port-${p.number}-raw-prefix.bin", p.prefix.toByteArray())
                }
                rgb?.sample()?.let { entry("rgb-candidate.hevc", it) }
                val summary = ports.joinToString("\n") { "${it.number}: ${it.evidence.summary()}" }
                entry("summary.txt", "$verdict\n$summary\nRaw prefixes may end mid-message. No frames are confirmed.".toByteArray())
            }
            return Result(verdict, output.toByteArray())
        } finally {
            ports.forEach { runCatching { it.socket.close() } }
        }
    }

    private fun sample(p: Port, started: Long) {
        val buffer = ByteArray(32 * 1024)
        try {
            while (live() && !p.ended && (System.nanoTime() - started) / 1_000_000 < observationMs) {
                val remain = (AuraNetworkEvidence.MAX_SAMPLE - p.evidence.bytes).toInt()
                if (remain <= 0) break
                val count = try { p.input.read(buffer, 0, minOf(buffer.size, remain)) }
                catch (_: SocketTimeoutException) { continue }
                if (count < 0) { p.eof = true; break }
                if (count == 0) continue
                if (p.firstMs == null) p.firstMs = (System.nanoTime() - started) / 1_000_000
                p.evidence.feed(buffer, count)
                val prefixCount = minOf(count, RAW_PREFIX - p.prefix.size())
                if (prefixCount > 0) p.prefix.write(buffer, 0, prefixCount)
            }
        } catch (e: Exception) {
            p.readFailed = true
            log("Native observe ${p.number} read failed: ${e.javaClass.simpleName}")
        } finally {
            p.ended = true
        }
    }

    companion object { private const val RAW_PREFIX = 2 * 1024 * 1024 }
}
