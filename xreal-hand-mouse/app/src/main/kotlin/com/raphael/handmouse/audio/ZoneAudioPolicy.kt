package com.raphael.handmouse.audio

import com.raphael.handmouse.remote.AnchorPlacement
import com.raphael.handmouse.remote.DexTasks

/** Desired app-local stereo gains only. No global balance or capture/replay fallback.
 * No Android backend may claim support until it can isolate and control the original app stream. */
internal object ZoneAudioPolicy {
    enum class Strength { OFF, SOFT, HARD }
    data class Gains(val left: Float, val right: Float)
    fun gains(anchor: AnchorPlacement.Anchor, strength: Strength): Gains = when {
        strength == Strength.OFF || anchor.x == 1 -> Gains(1f,1f)
        anchor.x == 0 -> if (strength == Strength.SOFT) Gains(.7f,.3f) else Gains(1f,0f)
        else -> if (strength == Strength.SOFT) Gains(.3f,.7f) else Gains(0f,1f)
    }
    /** A single app can own several windows. A conflicting/unknown placement must stay neutral. */
    fun forApp(anchors: List<AnchorPlacement.Anchor?>, strength: Strength): Gains {
        if(anchors.any { it==null }) return Gains(1f,1f)
        return anchors.filterNotNull().map { gains(it,strength) }.distinct().singleOrNull() ?: Gains(1f,1f)
    }

    /** Only verified bounds from the current display may feed a future audio backend. */
    fun side(work: DexTasks.Bounds, actual: DexTasks.Bounds): AnchorPlacement.Anchor? {
        if (work.width <= 0 || work.height <= 0 || actual.width <= 0 || actual.height <= 0 ||
            actual.left < work.left || actual.right > work.right ||
            actual.top < work.top || actual.bottom > work.bottom) return null
        val center = actual.left.toLong()+actual.right
        val screenCenter = work.left.toLong()+work.right
        // An anchored 60% window may cross the center but still clearly belong to one side.
        // Use its verified horizontal center; tolerate 8 px of DeX readback adjustment.
        return when {
            center < screenCenter-16L -> AnchorPlacement.Anchor.LEFT
            center > screenCenter+16L -> AnchorPlacement.Anchor.RIGHT
            else -> AnchorPlacement.Anchor.CENTER
        }
    }
}
