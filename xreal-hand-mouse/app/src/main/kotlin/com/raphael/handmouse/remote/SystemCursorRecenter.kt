package com.raphael.handmouse.remote

import kotlin.math.hypot

/** Relative mouse motion goes through Android's acceleration curve. Estimate its gain from readback. */
internal class SystemCursorRecenter(width: Int, height: Int) {
    private val centerX = width / 2f
    private val centerY = height / 2f
    private var previous: Step? = null

    private data class Step(val x: Float, val y: Float, val distance: Float, val gain: Float)

    fun next(x: Float, y: Float): Pair<Float, Float>? {
        val remainingX = centerX - x
        val remainingY = centerY - y
        if (hypot(remainingX, remainingY) <= 8f) return null

        val gain = previous?.let {
            val actual = hypot(x - it.x, y - it.y)
            if (actual > 0f) (actual / it.distance).coerceIn(0.5f, 12f) else it.gain
        } ?: 4f
        val dx = remainingX / gain
        val dy = remainingY / gain
        previous = Step(x, y, hypot(dx, dy), gain)
        return dx to dy
    }
}
