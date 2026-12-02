package com.raphael.handmouse.remote

/** Manual layout is stable across app launches and independent of the number of tasks. */
internal object ManualZonePlan {
    data class Move(val task: DexTasks.Task, val destination: DexTasks.Bounds)
    data class Plan(val moves: List<Move>, val reason: String)
    data class SlotState(val slot: FovZones.Slot, val occupants: List<DexTasks.Task>)

    private data class LayoutKey(val work: DexTasks.Bounds, val config: FovZones.Config, val count: Int,
                                 val minimum: FovZones.Minimum)
    private var cachedLayout: Pair<LayoutKey, FovZones.Layout>? = null

    @Synchronized
    fun layout(work: DexTasks.Bounds, config: FovZones.Config, count: Int, minimum: FovZones.Minimum): FovZones.Layout {
        val geometry = config.copy(overlapPx = 0, manualOverlap = false, clipTopCaption = false)
        val key = LayoutKey(work, geometry, count, minimum)
        cachedLayout?.let { if (it.first == key) return it.second }
        val requested = FovZones.layout(work, config, count.coerceIn(1,8), minimum)
        val resolved = if (requested.feasible || requested.capacity == 0) requested
        else FovZones.layout(work, config, requested.capacity, minimum)
        cachedLayout = key to resolved
        return resolved
    }

    /** Side midpoints are alternate manual destinations, never part of the automatic layout. */
    fun sideMidpoints(work: DexTasks.Bounds, slots: List<FovZones.Slot>): List<FovZones.Slot> =
        listOf(0 to "LM", 2 to "RM").mapNotNull { (column, key) ->
            val (upper, lower) = slots.filter { it.column == column }.sortedBy { it.content.top }
                .takeIf { it.size == 2 } ?: return@mapNotNull null
            val a = upper.content
            val b = lower.content
            if (a.top != work.top || b.bottom != work.bottom || a.bottom != b.top) return@mapNotNull null
            val height = minOf(a.height, b.height)
            val top = work.top + (work.height - height) / 2
            FovZones.Slot(key, a.copy(top = top, bottom = top + height), column, 1)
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

    /** For a full grid, keep parking out of the reserved FOV and the selected destination. */
    private fun parking(
        work: DexTasks.Bounds,
        clear: DexTasks.Bounds,
        minimum: FovZones.Minimum,
        target: DexTasks.Bounds,
        slots: List<FovZones.Slot>,
        others: List<DexTasks.Bounds>,
    ): DexTasks.Bounds? {
        val regions = listOf(
            work.copy(right = clear.left),
            work.copy(left = clear.right),
            work.copy(bottom = clear.top),
            work.copy(top = clear.bottom),
        )
        return regions.filter(minimum::accepts).flatMap { region ->
            val width = maxOf(minimum.width, work.width / 3).coerceAtMost(region.width)
            val height = maxOf(minimum.height, work.height / 3).coerceAtMost(region.height)
            val xs = listOf(region.left, (region.left + region.right - width) / 2, region.right - width).distinct()
            val ys = listOf(region.top, (region.top + region.bottom - height) / 2, region.bottom - height).distinct()
            xs.flatMap { x -> ys.map { y -> DexTasks.Bounds(x, y, x + width, y + height) } }
        }.filter { bounds ->
            !FovZones.intersects(bounds, target) && slots.none { belongs(bounds, it.content) }
        }
            .minWithOrNull(compareBy<DexTasks.Bounds> { b -> others.sumOf { intersection(b,it) } }
                .thenBy { kotlin.math.abs((it.left+it.right)-(work.left+work.right)) }
                .thenBy { kotlin.math.abs((it.top+it.bottom)-(work.top+work.bottom)) }
                .thenBy { it.top }.thenBy { it.left })
    }

    fun plan(work: DexTasks.Bounds, config: FovZones.Config, minimum: FovZones.Minimum, slots: List<FovZones.Slot>,
             tasks: List<DexTasks.Task>, source: DexTasks.Task, key: String,
             states: List<SlotState> = states(slots,tasks)): Plan? {
        if (tasks.distinctBy { it.id }.size != tasks.size || source !in tasks) return null
        val to = states.singleOrNull { it.slot.cell == key } ?: return null
        if (to.occupants.size > 1) return null
        if (source in to.occupants) return Plan(emptyList(),"ALREADY_IN_ZONE")
        val target = to.slot.content
        val other = to.occupants.singleOrNull()
        if (other == null) return Plan(listOf(Move(source,target)),"MOVE")
        if (key == "LM" || key == "RM") return null
        val sourceSlots = states.filter { source in it.occupants }
        val from = sourceSlots.singleOrNull()
        if (sourceSlots.size > 1 || (from?.occupants?.size ?: 0) > 1) return null
        if (states.count { other in it.occupants }!=1) return null
        val untouched = tasks.filter { it!=source && it!=other }
        val swap = from?.slot?.content?.takeUnless { FovZones.intersects(it, target) }
        val empty = states.firstOrNull {
            it.slot.cell != "LM" && it.slot.cell != "RM" && it.slot.cell != key && it.occupants.isEmpty() &&
                !FovZones.intersects(it.slot.content, target)
        }?.slot?.content
        val clear = FovZones.clearArea(work, config)
        val original = source.bounds.takeIf { inside(it,work) && minimum.accepts(it) &&
            !FovZones.intersects(it,clear) && !FovZones.intersects(it,target) &&
            untouched.none { t -> belongs(t.bounds,it) } }
        val displaced = swap ?: empty ?: original ?: parking(work,clear,minimum,target,slots,untouched.map { it.bounds })
            ?: return null
        return Plan(listOf(Move(other,displaced),Move(source,target)),
            if (swap!=null) "SWAP" else if (empty!=null) "MOVE_OCCUPANT_TO_EMPTY" else "PARK_OCCUPANT")
    }
}
