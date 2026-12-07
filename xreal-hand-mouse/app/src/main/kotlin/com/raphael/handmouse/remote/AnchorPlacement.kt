package com.raphael.handmouse.remote

/** One window, independent of how many other windows are visible. No invented minimum size:
 * Android's actual resize readback remains authoritative. The workspace is the real DeX work area. */
internal object AnchorPlacement {
    enum class Anchor(val x: Int, val y: Int) {
        TOP_LEFT(0,0), TOP(1,0), TOP_RIGHT(2,0),
        LEFT(0,1), CENTER(1,1), RIGHT(2,1),
        BOTTOM_LEFT(0,2), BOTTOM(1,2), BOTTOM_RIGHT(2,2), FULL(1,1)
    }
    data class Spec(val anchor: Anchor, val widthPercent: Int, val heightPercent: Int, val wide16x9: Boolean) {
        init { require(widthPercent in 1..100 && heightPercent in 1..100) }
    }
    fun bounds(work: DexTasks.Bounds, spec: Spec): DexTasks.Bounds {
        require(work.width > 0 && work.height > 0)
        if (spec.anchor == Anchor.FULL) return work
        var w = (work.width.toLong()*spec.widthPercent/100).toInt().coerceAtLeast(1)
        var h = (work.height.toLong()*spec.heightPercent/100).toInt().coerceAtLeast(1)
        if (spec.wide16x9) {
            // Largest integral 16:9 rectangle contained in the requested width/height.
            val units = minOf(w/16,h/9)
            require(units > 0) { "Requested 16:9 area is too small" }
            w=16*units; h=9*units
        }
        val left = work.left + (work.width-w)*spec.anchor.x/2
        val top = work.top + (work.height-h)*spec.anchor.y/2
        return DexTasks.Bounds(left,top,left+w,top+h)
    }
}
