package com.raphael.handmouse.fx

import kotlin.math.pow

/** SDR normalized display-code values, not physical luminance or HDR. The GLSL follows this math. */
data class FxSettings(
    val gamma: Float = 1f,
    val lift: Float = 0f,
    val gain: Float = 1f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
) {
    fun bounded() = FxSettings(
        gamma.safe(1f, 0.5f, 3f), lift.safe(0f, 0f, 0.4f),
        gain.safe(1f, 0.5f, 2f), contrast.safe(1f, 0.5f, 1.5f),
        saturation.safe(1f, 0f, 2f),
    )

    /** The direct DeX lift overlay implements this affine blend only. */
    fun direct(code: Float): Float {
        val v = bounded()
        return code.coerceIn(0f, 1f) * (1f - v.lift) + v.lift
    }

    fun rgb(r: Float, g: Float, b: Float): FloatArray {
        val v = bounded()
        val input = floatArrayOf(r, g, b)
        val c = input.map {
            ((v.lift + (1f - v.lift) * it.coerceIn(0f, 1f).pow(1f / v.gamma) * v.gain - 0.5f) *
                v.contrast + 0.5f).coerceIn(0f, 1f)
        }
        val y = c[0] * 0.2126f + c[1] * 0.7152f + c[2] * 0.0722f
        return FloatArray(3) { i -> (y + (c[i] - y) * v.saturation).coerceIn(0f, 1f) }
    }

    companion object {
        val ORIGINAL = FxSettings()
        val OUTDOOR = FxSettings(1.8f, 0.10f, 1.15f, 1f, 1.08f)
        val SUNLIGHT = FxSettings(2.5f, 0.20f, 1.30f, 1f, 1.15f)
        val SHADOW = FxSettings(3f, 0.05f, 1f, 1f, 1f)
        private fun Float.safe(default: Float, min: Float, max: Float) =
            if (isFinite()) coerceIn(min, max) else default
    }
}
