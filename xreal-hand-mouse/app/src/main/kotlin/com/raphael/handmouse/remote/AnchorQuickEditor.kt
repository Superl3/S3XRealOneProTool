package com.raphael.handmouse.remote

import com.raphael.handmouse.remote.AnchorPlacement.Anchor
import com.raphael.handmouse.remote.AnchorPlacement.Aspect
import com.raphael.handmouse.remote.AnchorPlacement.Pixels

/** Clicks operate in pixels from real readback, not a repeatedly rounded percentage. */
internal object AnchorQuickEditor {
    enum class Axis { BOTH, WIDTH, HEIGHT }
    fun move(work:DexTasks.Bounds,current:Pixels,anchor:Anchor):Pixels {
        if(anchor==Anchor.FULL) return Pixels(anchor,work.width,work.height)
        // An explicit position click from Full is a useful restore-size action, not a no-op.
        return if(current.anchor==Anchor.FULL) Pixels(anchor,(work.width*3L/5).toInt().coerceAtLeast(1),
            (work.height*3L/5).toInt().coerceAtLeast(1),current.aspect)
        else current.copy(anchor=anchor)
    }
    fun aspect(current:Pixels,aspect:Aspect):Pixels =
        current.copy(anchor=if(current.anchor==Anchor.FULL) Anchor.CENTER else current.anchor,aspect=aspect)

    /** Presets are portable size intentions, not raw coordinates or task IDs. */
    fun toPreset(work:DexTasks.Bounds,current:Pixels):AnchorPlacement.Spec {
        require(work.width>0 && work.height>0)
        fun percent(v:Int,max:Int)=((100L*v+max/2)/max).coerceIn(1,100).toInt()
        return AnchorPlacement.Spec(current.anchor,percent(current.width,work.width),
            percent(current.height,work.height),current.aspect)
    }

    /** A locked ratio uses the same work-area WIDTH step for landscape and portrait.
     * Derived height is clamped only by the real workspace; no ratio-specific step scale. */
    fun resize(work:DexTasks.Bounds,current:Pixels,axis:Axis,direction:Int,stepPercent:Int=5):Pixels {
        require(direction==1 || direction==-1)
        require(stepPercent==1 || stepPercent==5)
        fun stepSize(limit:Int)=(limit.toLong()*stepPercent/100).toInt().coerceAtLeast(1)
        val anchor=if(current.anchor==Anchor.FULL) Anchor.CENTER else current.anchor
        val ratio=current.aspect
        if(ratio!=Aspect.FREE) {
            val maxUnits=AnchorPlacement.maxUnits(work,ratio)
            require(maxUnits>0)
            val units=(current.width/ratio.w).coerceIn(1,maxUnits)
            val deltaUnits=((stepSize(work.width).toLong()+ratio.w/2)/ratio.w).toInt().coerceAtLeast(1)
            val next=(units.toLong()+direction*deltaUnits).coerceIn(1L,maxUnits.toLong()).toInt()
            return Pixels(anchor,next*ratio.w,next*ratio.h,ratio)
        }
        fun step(value:Int,limit:Int)=(value.toLong()+direction*stepSize(limit))
            .coerceIn(1L,limit.toLong()).toInt()
        return Pixels(anchor,if(axis==Axis.HEIGHT) current.width else step(current.width,work.width),
            if(axis==Axis.WIDTH) current.height else step(current.height,work.height),ratio)
    }
}

/** A remembered anchor is valid only for the exact verified task, target and geometry.
 * Do not persist task IDs or reuse a previous display's pixel coordinates. */
internal class AnchorQuickMemory {
    private data class Scope(val target:DexDisplayTuner.Target,val work:DexTasks.Bounds,val density:Int)
    private var scope:Scope?=null
    private val edits=mutableMapOf<Int,Pair<DexTasks.Task,Pixels>>()
    fun clear() { scope=null; edits.clear() }
    private fun sync(w:AnchorWorkspace) {
        val next=Scope(w.target,w.work,w.density)
        if(scope!=next) { clear(); scope=next }
        edits.entries.removeAll { (id,pair) -> w.tasks.singleOrNull { it.id==id }!=pair.first }
    }
    fun resolve(w:AnchorWorkspace,taskId:Int):Pixels? {
        sync(w)
        val task=w.tasks.singleOrNull { it.id==taskId } ?: return null
        return edits[taskId]?.second ?: AnchorPlacement.fromBounds(w.work,task.bounds)
    }
    fun remember(w:AnchorWorkspace,taskId:Int,intent:Pixels) {
        sync(w)
        val task=w.tasks.singleOrNull { it.id==taskId } ?: return
        if(AnchorPlacement.fromBounds(w.work,task.bounds)==null) return
        val requested=runCatching { AnchorPlacement.bounds(w.work,intent) }.getOrNull() ?: return
        if(!DexTasks.near(requested,task.bounds)) return
        edits[taskId]=task to intent.copy(width=task.bounds.width,height=task.bounds.height)
    }
}
