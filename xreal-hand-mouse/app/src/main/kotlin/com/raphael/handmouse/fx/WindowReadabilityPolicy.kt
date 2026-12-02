package com.raphael.handmouse.fx

import com.raphael.handmouse.remote.DexTasks.Bounds

/** Only the affine white blend is supported on existing app windows. Preserve mode instead
 * excludes eligible windows from the black software-dim overlay, leaving their native colors. */
internal object WindowReadabilityPolicy {
    const val PRESET_KEY = "dim_window_readability"
    const val SCOPE_KEY = "dim_window_scope"
    enum class Preset(val key: String, val lift: Float, val bypassDim: Boolean) {
        OFF("off",0f,false), PRESERVE("preserve",0f,true),
        GENTLE("gentle",0.03f,true), OUTDOOR("outdoor",0.06f,true), STRONG("strong",0.10f,true);
        companion object {
            fun read(key: String?) = values().firstOrNull { it.key == key } ?: OFF
        }
        fun output(code: Float) = (1f-lift)*code.coerceIn(0f,1f)+lift
    }
    data class Layer(val id: Int, val layer: Int, val bounds: Bounds,
                     val region: List<Bounds>, val app: Boolean, val focused: Boolean)

    fun intersection(a: Bounds,b: Bounds): Bounds? =
        Bounds(maxOf(a.left,b.left),maxOf(a.top,b.top),minOf(a.right,b.right),minOf(a.bottom,b.bottom))
            .takeIf { it.width>0 && it.height>0 }

    /** Require a clearly floating, fully in-work-area window. Neither maximized nor nearly
     * full-area tasks are eligible. The threshold is a deliberate conservative policy. */
    fun eligible(bounds: Bounds,work: Bounds): Boolean =
        bounds.width>0 && bounds.height>0 && intersection(bounds,work)==bounds &&
            work.area>0 && bounds.area*100L <= work.area*85L &&
            (bounds.width*10L < work.width*9L || bounds.height*10L < work.height*9L)

    private fun subtract(a: Bounds,b: Bounds): List<Bounds> {
        val i=intersection(a,b) ?: return listOf(a)
        return listOf(Bounds(a.left,a.top,a.right,i.top),
            Bounds(a.left,i.bottom,a.right,a.bottom),
            Bounds(a.left,i.top,i.left,i.bottom),
            Bounds(i.right,i.top,a.right,i.bottom)).filter { it.width>0 && it.height>0 }
    }

    /** Intersect the touchable app region with the real work area; subtract every other window
     * at or above its layer (including system decorations). Unknown/non-app windows block,
     * never become targets. A touch region is not a pixel/opacity mask. */
    fun regions(work: Bounds,layers: List<Layer>,focusedOnly: Boolean): List<Bounds> {
        val result = mutableListOf<Bounds>()
        val focused = layers.filter { it.app && it.focused && eligible(it.bounds,work) }
        if (focusedOnly && focused.size != 1) return emptyList()
        for (target in layers) {
            if (!target.app || !eligible(target.bounds,work) || (focusedOnly && target.id!=focused.single().id)) continue
            var visible = target.region.mapNotNull { intersection(it,target.bounds)?.let { b -> intersection(b,work) } }
            for (block in layers) {
                if (block.id!=target.id && block.layer>=target.layer) {
                    visible = visible.flatMap { subtract(it,block.bounds) }
                    if (visible.isEmpty()) break
                }
            }
            // Avoid accidental duplicate alpha if platform returns duplicate regions.
            for (rect in visible) {
                var pieces = listOf(rect)
                for (existing in result) pieces = pieces.flatMap { subtract(it,existing) }
                result.addAll(pieces)
            }
        }
        return result.sortedWith(compareBy<Bounds>{it.top}.thenBy{it.left}.thenBy{it.bottom}.thenBy{it.right})
    }
}
