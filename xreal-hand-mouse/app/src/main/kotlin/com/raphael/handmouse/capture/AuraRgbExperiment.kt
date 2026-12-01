package com.raphael.handmouse.capture

import java.io.EOFException
import java.net.Socket
import java.net.SocketTimeoutException

/** An explicitly authorized, single-link experiment. No retries of START, no USB config or
 * firmware writes, no arbitrary command entry. Control and video sockets stay on one route. */
internal class AuraRgbExperiment(
    private val open: (Int) -> Socket,
    private val sameTarget: () -> Boolean,
    private val continueReading: () -> Boolean,
    private val log: (String) -> Unit,
) {
    enum class Mode { VERSION, RGB_STATE, RGB_CONFIG, RGB_TRIAL }
    data class Result(val verdict: String, val sample: ByteArray? = null)
    private class Control(val socket: Socket, private val log: (String) -> Unit) : AutoCloseable {
        var usable = true
            private set
        private var tx = 0
        fun call(command: AuraControlWire.Command): ByteArray {
            check(usable) { "Control connection is no longer synchronized" }
            val id = ++tx
            log("Control TX ${command.name} 0x${command.id.toString(16)} tx=$id")
            val body = try {
                AuraControlWire.exchange(socket.getInputStream(), socket.getOutputStream(), command, id) { cmd, len ->
                    log("Ignored unmatched/event 0x${cmd.toString(16)} length=$len")
                }
            } catch (e: Exception) { usable = false; throw e }
            log("Control RX ${command.name} tx=$id bodyBytes=${body.size}")
            if (command == AuraControlWire.Command.RGB_START || command == AuraControlWire.Command.RGB_STOP ||
                command == AuraControlWire.Command.RGB_STATE) {
                if (body.size <= 24) log("Reply body hex=" + body.joinToString(" ") { "%02x".format(it.toInt() and 255) })
            }
            return body
        }
        override fun close() { runCatching { socket.close() } }
    }

    private fun newControl() = Control(open(AuraControlWire.PORT), log)
    private fun live() = sameTarget() && continueReading()
    private fun requireLive() { check(live()) { "Cancelled, permission changed, or USB route changed" } }

    fun run(mode: Mode): Result {
        var control: Control? = null
        var video: Socket? = null
        var stopNeeded = false
        var cleanup = "NOT_REQUIRED"
        var result = Result("CONTROL_UNVERIFIED")
        try {
            requireLive()
            val session = newControl()
            control = session
            val version = AuraControlWire.version(session.call(AuraControlWire.Command.VERSION))
            log("VERSION_CONFIRMED software=$version (compare with OSD; not USB bcdDevice)")
            requireLive()
            when (mode) {
                Mode.VERSION -> result = Result("CONTROL_VERSION_CONFIRMED")
                Mode.RGB_STATE -> {
                    // SDK-derived getter; numeric values are not interpreted as camera on/off.
                    val state = AuraControlWire.parse(session.call(AuraControlWire.Command.RGB_STATE))
                    log("RGB_STATE reply status=${state.status} number=${state.number} hasText=${state.text != null}; meaning unverified")
                    result = Result(if (state.status == null || state.status == 0) "STATE_REPLY_ONLY" else "STATE_REJECTED")
                }
                Mode.RGB_CONFIG -> {
                    val config = AuraControlWire.parse(session.call(AuraControlWire.Command.RGB_CONFIG))
                    // The payload can contain unit-specific calibration/identifiers. Never log it.
                    val data = config.text
                    log("RGB_CONFIG reply status=${config.status} textBytes=${data?.toByteArray(Charsets.UTF_8)?.size ?: 0} (content withheld)")
                    result = Result(if ((config.status == null || config.status == 0) && !data.isNullOrEmpty()) "CONFIG_REPLY_ONLY" else "CONFIG_UNAVAILABLE")
                }
                Mode.RGB_TRIAL -> {
                    val v = open(AuraNetworkEvidence.RGB_PORT)
                    video = v
                    val input = v.getInputStream()
                    val buffer = ByteArray(32 * 1024)
                    val baselineEnd = System.nanoTime() + 1_000_000_000L
                    var baselineBytes = 0
                    while (live() && System.nanoTime() < baselineEnd) {
                        val n = try { input.read(buffer) } catch (_: SocketTimeoutException) { continue }
                        if (n < 0) throw EOFException("Video socket closed before START")
                        if (n > 0) { baselineBytes += n; break }
                    }
                    requireLive()
                    if (baselineBytes > 0) {
                        log("Baseline received $baselineBytes bytes; existing producer possible. No START or STOP sent.")
                        result = Result("BASELINE_ACTIVE_ABORT")
                    } else {
                        log("Video connected first; baseline 0 bytes. Sending one experimental RGB_START.")
                        // A lost ACK can still mean the device started the camera. Mark before writing.
                        stopNeeded = true
                        val beforeStart = System.nanoTime()
                        val ack = AuraControlWire.parse(session.call(AuraControlWire.Command.RGB_START))
                        if (ack.status != null && ack.status != 0) {
                            stopNeeded = false
                            log("START rejected status=${ack.status}; no further mutation.")
                            result = Result("START_REJECTED")
                        } else if (!ack.accepted) {
                            result = Result("START_REPLY_UNRECOGNIZED")
                        } else {
                            log("START_ACK_ONLY. Observe LED and scene; ACK is not camera proof.")
                            val evidence = AuraNetworkEvidence()
                            val end = System.nanoTime() + 8_000_000_000L
                            var first = false
                            var eof = false
                            while (live() && System.nanoTime() < end && evidence.bytes < AuraNetworkEvidence.MAX_SAMPLE) {
                                val n = try { input.read(buffer, 0, minOf(buffer.size,
                                    (AuraNetworkEvidence.MAX_SAMPLE - evidence.bytes).toInt())) }
                                    catch (_: SocketTimeoutException) { continue }
                                if (n < 0) { eof = true; break }
                                if (n == 0) continue
                                if (!first) {
                                    first = true
                                    log("First received video bytes after ${(System.nanoTime() - beforeStart) / 1_000_000} ms")
                                }
                                evidence.feed(buffer, n)
                                if (evidence.framingRejected) break
                            }
                            log("RGB evidence ${evidence.summary()} eof=$eof")
                            result = when {
                                !live() -> Result("CANCELLED_OR_DISCONNECTED")
                                evidence.candidate -> Result("HEVC_CANDIDATE_ONLY", evidence.sample())
                                evidence.bytes > 0 -> Result("START_ACK_DATA_ONLY")
                                else -> Result("START_ACK_NO_VIDEO")
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            log("Experiment error ${e.javaClass.simpleName}: ${e.message}")
            result = Result(if (stopNeeded) "START_OR_STREAM_UNCERTAIN" else if (!live()) "CANCELLED_OR_DISCONNECTED" else "CONTROL_OR_VIDEO_ERROR")
        } finally {
            if (stopNeeded) {
                if (!sameTarget()) {
                    cleanup = "TARGET_GONE_UNVERIFIED"
                } else {
                    try {
                        // A timeout may have consumed part of a reply. Never reuse an unsynchronized
                        // stream; reconnect once, only to the identical attached USB route, for STOP.
                        val old = control
                        if (old?.usable != true) {
                            old?.close()
                            control = null
                            check(sameTarget()) { "Original target gone" }
                            control = newControl()
                            log("Reopened original control route for cleanup only")
                        }
                        check(sameTarget()) { "Original target gone" }
                        val ack = AuraControlWire.parse(checkNotNull(control).call(AuraControlWire.Command.RGB_STOP))
                        cleanup = if (ack.accepted) "STOP_ACK_ONLY" else "STOP_REJECTED_OR_UNRECOGNIZED"
                    } catch (e: Exception) {
                        cleanup = "STOP_UNVERIFIED"
                        log("Cleanup error ${e.javaClass.simpleName}: ${e.message}")
                    }
                }
            }
            runCatching { video?.close() }
            control?.close()
            log("Cleanup=$cleanup. Verify LED/DeX/IMU; unplug Aura if stop remains uncertain.")
        }
        return result
    }
}
