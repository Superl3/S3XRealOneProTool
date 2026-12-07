package com.raphael.handmouse

/**
 * A horizontal preference row needs a flexible content child before we append a fixed info action.
 * The Android LayoutParams.MATCH_PARENT value is -1. Keep this policy JVM-testable.
 * Returns a child index to convert to weight-based width, -1 to keep existing weights,
 * or null to keep the original visible summary instead of clipping an information control.
 */
internal object PreferenceInfoRowWidth {
    data class Child(val width: Int, val weight: Float)

    fun plan(children: List<Child>): Int? {
        val full = children.indices.filter { children[it].width == -1 }
        if (full.size > 1) return null
        if (full.size == 1) {
            // Avoid splitting an unfamiliar row between competing weighted content children.
            val index = full.single()
            if (children.indices.any { it != index && children[it].weight > 0f }) return null
            return index
        }
        return if (children.any { it.width == 0 && it.weight > 0f }) -1 else null
    }
}
