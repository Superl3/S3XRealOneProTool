package com.raphael.handmouse.imu

/** Monotonic watchdog, independent of TCP payload activity and Android. One instance per socket. */
internal class ImuStreamHealth(private val openedNs: Long) {
    var lastValidNs: Long? = null
        private set
    private var deviceNs: Long? = null

    fun accept(sample: ImuSample, nowNs: Long): Boolean {
        if (!sample.gx.isFinite() || !sample.gy.isFinite() || !sample.gz.isFinite() ||
            !sample.ax.isFinite() || !sample.ay.isFinite() || !sample.az.isFinite()) return false
        if (sample.deviceTimeNs < 0 || deviceNs?.let { sample.deviceTimeNs <= it } == true) return false
        deviceNs = sample.deviceTimeNs
        lastValidNs = nowNs
        return true
    }

    fun expired(nowNs: Long) = nowNs - (lastValidNs ?: openedNs) >= STALL_NS

    companion object {
        const val STALL_NS = 2_000_000_000L
        const val LIVE_NS = 1_000_000_000L
        fun backoffMs(failures: Int): Long = 500L shl failures.coerceIn(0, 4)
    }
}
