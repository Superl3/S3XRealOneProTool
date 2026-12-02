package com.raphael.handmouse.remote

/** Manual layout is stable across app launches and independent of the number of tasks. */
internal object ManualZonePlan {
    data class Move(val task: DexTasks.Task, val destination: DexTasks.Bounds)
    data class Plan(val moves: List<Move>, val reason: String)
    data class SlotState(val slot: FovZones.Slot, val occupants: List<DexTasks.Task>)

    fun layout(work: DexTasks.Bounds, config: FovZones.Config, count: Int, minimum: FovZones.Minimum): FovZones.Layout {
        val requested = FovZones.layout(work, config, count.coerceIn(1,8), minimum)
        return if (requested.feasible || requested.capacity == 0) requested
        else FovZones.layout(work, config, requested.capacity, minimum)
    }

    fun apps(snapshot: DexTasks.Snapshot, display: Int, ownPackage: String): List<DexTasks.Task> =
        snapshot.tasks.filter {
            val pkg = it.component.substringBefore('/')
            it.displayId == display && it.visible && '/' in it.component &&
                it.bounds.width > 0 && it.bounds.height > 0 && pkg != ownPackage &&
                pkg != "com.android.systemui" && !DexTasks.isLauncher(it.component)
        }.sortedBy { it.id }

    private fun intersection(a: DexTasks.Bounds, b: DexTasks.Bounds): Long =
        (minOf(a.right,b.right)-maxOf(a.left,b.left)).coerceAtLeast(0).toLong() *
            (minOf(a.bottom,b.bottom)-maxOf(a.top,b.top)).coerceAtLeast(0)

    /** Recognize prior caption-overlap layout, or a substantially matching freeform window.
     * A maximized window that happens to cover all slots is not an occupant of every slot. */
    fun belongs(bounds: DexTasks.Bounds, slot: DexTasks.Bounds): Boolean {
        if (DexTasks.near(bounds,slot)) return true
        if (kotlin.math.abs(bounds.left-slot.left)<=8 && kotlin.math.abs(bounds.right-slot.right)<=8 &&
            kotlin.math.abs(bounds.bottom-slot.bottom)<=8 && bounds.top in (slot.top-120)..(slot.top+8)) return true
        val overlap = intersection(bounds,slot)
        return bounds.area > 0 && slot.area > 0 &&
            overlap.toDouble()/bounds.area >= 0.75 && overlap.toDouble()/slot.area >= 0.75
    }

    fun states(slots: List<FovZones.Slot>, tasks: List<DexTasks.Task>) =
        slots.map { s -> SlotState(s,tasks.filter { belongs(it.bounds,s.content) }) }

    private fun inside(b: DexTasks.Bounds, work: DexTasks.Bounds) =
        b.left>=work.left && b.top>=work.top && b.right<=work.right && b.bottom<=work.bottom

    /** Never close or minimize the displaced window. Only source and at most one occupant move.
     * For a full grid and a source outside it, use a deterministic freeform parking rectangle:
     * prefer a clear area and then least overlap, but never cover the requested destination. */
    private fun parking(work: DexTasks.Bounds, minimum: FovZones.Minimum, target: DexTasks.Bounds,
                        others: List<DexTasks.Bounds>): DexTasks.Bounds? {
        val w = maxOf(minimum.width,work.width/3)
        val h = maxOf(minimum.height,work.height/3)
        if (w>work.width || h>work.height) return null
        val xs = listOf(work.left,(work.left+work.right-w)/2,work.right-w).distinct()
        val ys = listOf(work.top,(work.top+work.bottom-h)/2,work.bottom-h).distinct()
        return xs.flatMap { x -> ys.map { y -> DexTasks.Bounds(x,y,x+w,y+h) } }
            .filter { !FovZones.intersects(it,target) && !DexTasks.near(it,work) }
            .minWithOrNull(compareBy<DexTasks.Bounds> { b -> others.sumOf { intersection(b,it) } }
                .thenBy { kotlin.math.abs((it.left+it.right)-(work.left+work.right)) }
                .thenBy { kotlin.math.abs((it.top+it.bottom)-(work.top+work.bottom)) }
                .thenBy { it.top }.thenBy { it.left })
    }

    fun plan(work: DexTasks.Bounds, minimum: FovZones.Minimum, slots: List<FovZones.Slot>,
             tasks: List<DexTasks.Task>, source: DexTasks.Task, key: String): Plan? {
        if (tasks.distinctBy { it.id }.size != tasks.size || source !in tasks) return null
        val states = states(slots,tasks)
        val to = states.singleOrNull { it.slot.cell == key } ?: return null
        val sourceSlots = states.filter { source in it.occupants }
        if (sourceSlots.size>1 || to.occupants.size>1) return null
        val from = sourceSlots.singleOrNull()
        if ((from?.occupants?.size ?: 0) > 1) return null
        if (source in to.occupants) return Plan(emptyList(),"ALREADY_IN_ZONE")
        val target = to.slot.content
        val other = to.occupants.singleOrNull()
        if (other == null) return Plan(listOf(Move(source,target)),"MOVE")
        if (states.count { other in it.occupants }!=1) return null
        val untouched = tasks.filter { it!=source && it!=other }
        val swap = from?.slot?.content
        val empty = states.firstOrNull { it.slot.cell!=key && it.occupants.isEmpty() }?.slot?.content
        val original = source.bounds.takeIf { inside(it,work) && minimum.accepts(it) &&
            !DexTasks.near(it,work) && !FovZones.intersects(it,target) &&
            untouched.none { t -> belongs(t.bounds,it) } }
        val displaced = swap ?: empty ?: original ?: parking(work,minimum,target,untouched.map { it.bounds })
            ?: return null
        return Plan(listOf(Move(other,displaced),Move(source,target)),
            if (swap!=null) "SWAP" else if (empty!=null) "MOVE_OCCUPANT_TO_EMPTY" else "PARK_OCCUPANT")
    }
}
