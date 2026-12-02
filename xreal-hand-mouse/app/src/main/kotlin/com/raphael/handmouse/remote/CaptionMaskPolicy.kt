package com.raphael.handmouse.remote

/** Exact current caption frames only. Not a pixel compositor or a general SystemUI mask. */
internal object CaptionMaskPolicy {
    const val KEY = "dim_exposed_caption"
    const val MARKER = "---CAPTIONS---"
    fun alpha(key: String?) = when(key) { "soft" -> 0.8f; "black" -> 1f; else -> 0f }

    // Stop at the old ANR snapshot; accept only the actual measured Samsung decoration host.
    val COMMAND = arrayOf("/system/bin/sh","-c",
        "am stack list && echo '$MARKER' && dumpsys input | " +
        "sed '/Input Dispatcher State at time of last ANR/,$"+"d' | " +
        "grep -F 'View root of ReusableWindowDecorViewHost' | grep 'frame=\\['")

    fun frames(output: String,displayId: Int): List<SystemCursorQuery.Frame> =
        SystemCursorQuery.parseDecor(output.lineSequence().filter {
            "View root of ReusableWindowDecorViewHost" in it && "NOT_VISIBLE" !in it &&
                "visible=false" !in it && "DROP_INPUT" !in it
        }.joinToString("\n"),displayId)

    fun bounds(f: SystemCursorQuery.Frame) = DexTasks.Bounds(f.left,f.top,f.right,f.bottom)
    private fun intersect(a: DexTasks.Bounds,b: DexTasks.Bounds): DexTasks.Bounds? =
        DexTasks.Bounds(maxOf(a.left,b.left),maxOf(a.top,b.top),minOf(a.right,b.right),minOf(a.bottom,b.bottom))
            .takeIf { it.width>0 && it.height>0 }
    private fun subtract(a: DexTasks.Bounds,b: DexTasks.Bounds): List<DexTasks.Bounds> {
        val i=intersect(a,b) ?: return listOf(a)
        return listOf(DexTasks.Bounds(a.left,a.top,a.right,i.top),DexTasks.Bounds(a.left,i.bottom,a.right,a.bottom),
            DexTasks.Bounds(a.left,i.top,i.left,i.bottom),DexTasks.Bounds(i.right,i.top,a.right,i.bottom))
            .filter { it.width>0 && it.height>0 }
    }
    fun matches(task: DexTasks.Task,frame: SystemCursorQuery.Frame): Boolean {
        val b=task.bounds
        return frame.displayId==task.displayId && frame.left==b.left && frame.right==b.right &&
            frame.top==b.top && frame.bottom<=b.bottom && frame.bottom-frame.top in 12..120
    }

    /** Only exposed pieces remain. Unknown/ambiguous layers block all masking; arbitrary system
     * windows are blockers, not targets. A fully offscreen caption yields no mask. */
    fun regions(full: DexTasks.Bounds,tasks: List<DexTasks.Task>,frames: List<SystemCursorQuery.Frame>,
                layers: Map<Int,Int>,blockers: List<DexTasks.Bounds>): List<DexTasks.Bounds> {
        if(tasks.isEmpty() || layers.keys!=tasks.map { it.id }.toSet() ||
            layers.values.distinct().size!=layers.size) return emptyList()
        val result=mutableListOf<DexTasks.Bounds>()
        for(task in tasks) {
            val frame=frames.filter { matches(task,it) }.singleOrNull() ?: continue
            if(tasks.count { matches(it,frame) }!=1) continue
            val visible=intersect(bounds(frame),full) ?: continue
            var parts=listOf(visible)
            for(b in tasks.filter { it.id!=task.id && layers.getValue(it.id)>layers.getValue(task.id) }.map { it.bounds }+blockers) {
                parts=parts.flatMap { subtract(it,b) }
                if(parts.isEmpty()) break
            }
            for(p in parts) {
                var unique=listOf(p)
                for(r in result) unique=unique.flatMap { subtract(it,r) }
                result.addAll(unique)
            }
        }
        return result.sortedWith(compareBy<DexTasks.Bounds>{it.top}.thenBy{it.left}.thenBy{it.bottom}.thenBy{it.right})
    }
}
