package com.raphael.handmouse.capture

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import org.junit.Test

class AuraRgbExperimentTest {
    private fun frame(id: Int, bytes: ByteArray): ByteArray = ByteBuffer.allocate(6 + bytes.size)
        .putShort(id.toShort()).putInt(bytes.size).put(bytes).array()
    private fun reply(id: Int, tx: Int, bytes: ByteArray) =
        frame(id, ByteBuffer.allocate(4 + bytes.size).putInt(tx).put(bytes).array())
    private val ok = byteArrayOf(0x22, 0)
    private fun version(): ByteArray {
        val v = "16.1.04".toByteArray()
        return reply(0x271d, 1, byteArrayOf(0x22, (v.size + 2).toByte(), 0x12, v.size.toByte()) + v)
    }
    private fun nal(t: Int) = byteArrayOf(0, 0, 0, 1, (t shl 1).toByte(), 1, 42)
    private fun cameraBytes(): ByteArray = frame(0x2785, ByteArray(97).apply {
        // A start-code-like string in metadata must not be included in the 97-byte layout.
        nal(39).copyInto(this, 10)
    } + nal(32) + nal(33) + nal(34)) + frame(0x2785, ByteArray(97) + nal(19))

    private inner class Rig(
        private val firstReplies: ByteArray,
        private val extraReplies: ByteArray = byteArrayOf(),
        private val stream: ByteArray = byteArrayOf(),
        private val baseline: Boolean = false,
        private val cancelOnStart: Boolean = false,
        private val detachOnStart: Boolean = false,
    ) {
        val trace = mutableListOf<String>()
        val logs = mutableListOf<String>()
        var attached = true
        var active = true
        private var starts = 0
        private var controls = 0
        private fun open(port: Int): Socket {
            trace += "open:$port"
            if (port == AuraControlWire.PORT) {
                val n = ++controls
                val input = ByteArrayInputStream(if (n == 1) firstReplies else extraReplies)
                return object : Socket() {
                    override fun getInputStream(): InputStream = input
                    override fun getOutputStream(): OutputStream = object : OutputStream() {
                        override fun write(b: Int) { error("Unexpected one-byte write") }
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            val id = ByteBuffer.wrap(b, off, len).short.toInt() and 65535
                            trace += "tx:${id.toString(16)}"
                            if (id == 0x2781) {
                                starts++
                                if (cancelOnStart) active = false
                                if (detachOnStart) attached = false
                            }
                        }
                    }
                    override fun close() { trace += "close:control$n" }
                }
            }
            check(port == AuraNetworkEvidence.RGB_PORT)
            val data = ByteArrayInputStream(stream)
            return object : Socket() {
                override fun getInputStream(): InputStream = object : InputStream() {
                    override fun read(): Int = error("Unexpected one-byte read")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (starts > 0) return data.read(b, off, len)
                        if (baseline) { b[off] = 1; return 1 }
                        Thread.sleep(1020)
                        throw SocketTimeoutException("Idle baseline")
                    }
                }
                override fun close() { trace += "close:video" }
            }
        }
        fun run(mode: AuraRgbExperiment.Mode = AuraRgbExperiment.Mode.RGB_TRIAL) =
            AuraRgbExperiment(::open, { attached }, { active }, { logs += it }).run(mode)
        fun mutations() = trace.filter { it == "tx:2781" || it == "tx:2782" }
        fun cleanup(value: String) = logs.any { it.startsWith("Cleanup=$value.") }
    }
    @Test fun versionAndRejectedVersionNeverStartCamera() {
        val good = Rig(version())
        check(good.run(AuraRgbExperiment.Mode.VERSION).verdict == "CONTROL_VERSION_CONFIRMED")
        check(good.trace == listOf("open:52999", "tx:271d", "close:control1"))
        val bad = Rig(reply(0x271d, 1, ok))
        check(bad.run().verdict == "CONTROL_OR_VIDEO_ERROR")
        check(bad.mutations().isEmpty() && "open:52995" !in bad.trace)
    }
    @Test fun alreadyStreamingAbortsWithoutMutations() {
        val rig = Rig(version(), baseline = true)
        check(rig.run().verdict == "BASELINE_ACTIVE_ABORT")
        check(rig.mutations().isEmpty() && rig.cleanup("NOT_REQUIRED"))
    }
    @Test fun explicitRejectionDoesNotStopAnotherSession() {
        val rig = Rig(version() + reply(0x2781, 2, byteArrayOf(0x22, 2, 8, 1)))
        check(rig.run().verdict == "START_REJECTED")
        check(rig.mutations() == listOf("tx:2781") && rig.cleanup("NOT_REQUIRED"))
    }
    @Test fun ackWithoutFramesIsNotSuccessButAlwaysStops() {
        val rig = Rig(version() + reply(0x2781, 2, ok) + reply(0x2782, 3, ok))
        check(rig.run().verdict == "START_ACK_NO_VIDEO")
        check(rig.trace.indexOf("open:52995") < rig.trace.indexOf("tx:2781"))
        check(rig.mutations() == listOf("tx:2781", "tx:2782") && rig.cleanup("STOP_ACK_ONLY"))
    }
    @Test fun candidateExtractsCompletePayloadAndStops() {
        val rig = Rig(version() + reply(0x2781, 2, ok) + reply(0x2782, 3, ok), stream = cameraBytes())
        val result = rig.run()
        check(result.verdict == "HEVC_CANDIDATE_ONLY")
        check(result.sample!!.contentEquals(nal(32) + nal(33) + nal(34) + nal(19)))
        check(rig.mutations() == listOf("tx:2781", "tx:2782") && rig.cleanup("STOP_ACK_ONLY"))
    }
    @Test fun lostStartReplyReopensOnlyForStop() {
        val rig = Rig(version(), extraReplies = reply(0x2782, 1, ok))
        check(rig.run().verdict == "START_OR_STREAM_UNCERTAIN")
        check(rig.trace.count { it == "open:52999" } == 2)
        check(rig.mutations() == listOf("tx:2781", "tx:2782") && rig.cleanup("STOP_ACK_ONLY"))
    }
    @Test fun cancelAfterStartStillStops() {
        val rig = Rig(version() + reply(0x2781, 2, ok) + reply(0x2782, 3, ok), cancelOnStart = true)
        check(rig.run().verdict == "CANCELLED_OR_DISCONNECTED")
        check(rig.mutations() == listOf("tx:2781", "tx:2782") && rig.cleanup("STOP_ACK_ONLY"))
    }
    @Test fun detachedTargetDoesNotStopOnDifferentRoute() {
        val rig = Rig(version() + reply(0x2781, 2, ok), detachOnStart = true)
        check(rig.run().verdict == "CANCELLED_OR_DISCONNECTED")
        check(rig.mutations() == listOf("tx:2781") && rig.cleanup("TARGET_GONE_UNVERIFIED"))
    }
}
