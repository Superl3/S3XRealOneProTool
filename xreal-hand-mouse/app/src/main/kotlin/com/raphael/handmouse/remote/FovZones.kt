package com.raphael.handmouse.remote

/** Pure geometry in real DeX display pixels. No virtual display, app rendering or window injection. */
internal object FovZones {
    enum class Mode { CENTER, UPPER_CENTER, ALL_CENTER }
    data class Config(
        val mode: Mode = Mode.ALL_CENTER,
        val centerWidth: Int = 46,
        val centerHeight: Int = 32,
        val overlapPx: Int = 60,
        val manualOverlap: Boolean = false,
    ) {
        fun valid() = centerWidth in 20..65 && centerHeight in 25..75 && overlapPx in 0..120
        val capacity get() = when (mode) { Mode.CENTER -> 8; Mode.UPPER_CENTER -> 7; Mode.ALL_CENTER -> 6 }
    }
    data class Slot(val cell: String, val content: DexTasks.Bounds, val column: Int, val row: Int)
    data class Placement(val task: DexTasks.Task, val slot: Slot, val bounds: DexTasks.Bounds, val overlap: Int)

    private fun rect(l: Int, t: Int, r: Int, b: Int) = DexTasks.Bounds(l,t,r,b)
    fun intersects(a: DexTasks.Bounds, b: DexTasks.Bounds) =
        a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    private data class Grid(val x: List<Int>, val y: List<Int>)
    private fun grid(work: DexTasks.Bounds, config: Config): Grid {
        require(config.valid() && work.width >= 20 && work.height >= 20)
        val center = work.width * config.centerWidth / 100
        val middle = work.height * config.centerHeight / 100
        val left = work.left + (work.width - center) / 2
        val top = work.top + (work.height - middle) / 2
        return Grid(listOf(work.left,left,left+center,work.right), listOf(work.top,top,top+middle,work.bottom))
    }
    fun clearArea(work: DexTasks.Bounds, config: Config): DexTasks.Bounds {
        val (x,y) = grid(work, config)
        return rect(x[1], if (config.mode == Mode.CENTER) y[1] else y[0], x[2],
            if (config.mode == Mode.ALL_CENTER) y[3] else y[2])
    }

    /** Alternate left/right and merge otherwise unused vertical cells into larger windows.
     * Fill central non-reserved cells only after six side windows. */
    fun slots(work: DexTasks.Bounds, config: Config, count: Int): List<Slot> {
        require(count in 1..config.capacity)
        val (x,y) = grid(work,config)
        val leftCount = (minOf(count,6)+1)/2
        val rightCount = minOf(count,6)/2
        fun side(column: Int, n: Int, label: String): List<Slot> {
            val cuts = when(n) { 0 -> return emptyList(); 1 -> listOf(0,3); 2 -> listOf(0,1,3); else -> listOf(0,1,2,3) }
            return (0 until n).map { i ->
                Slot(label+(i+1),rect(x[column],y[cuts[i]],x[column+1],y[cuts[i+1]]),column,i)
            }
        }
        val left = side(0,leftCount,"L")
        val right = side(2,rightCount,"R")
        val out = mutableListOf<Slot>()
        repeat(3) { i -> left.getOrNull(i)?.let(out::add); right.getOrNull(i)?.let(out::add) }
        val centerRows = when(config.mode) { Mode.CENTER -> listOf(0,2); Mode.UPPER_CENTER -> listOf(2); Mode.ALL_CENTER -> emptyList() }
        centerRows.take(count-out.size).forEach { i -> out += Slot("C"+(i+1),rect(x[1],y[i],x[2],y[i+1]),1,i) }
        return out
    }
    fun plan(work: DexTasks.Bounds, config: Config, tasks: List<DexTasks.Task>,
             caption: (DexTasks.Task) -> Int): List<Placement> {
        require(tasks.map { it.id }.distinct().size == tasks.size)
        val ordered = tasks.sortedBy { it.id } // independent of current focus or z order
        val slots = slots(work,config,ordered.size)
        val result = ordered.zip(slots).map { (task, slot) ->
            val above = slots.any { it.column == slot.column && it.content.bottom == slot.content.top &&
                it.content.left == slot.content.left && it.content.right == slot.content.right }
            val overlap = if (above) minOf(config.overlapPx, caption(task).coerceAtLeast(0), slot.content.height/3) else 0
            Placement(task,slot,slot.content.copy(top=slot.content.top-overlap),overlap)
        }
        val clear = clearArea(work,config)
        require(result.none { intersects(it.bounds, clear) })
        require(result.all { it.bounds.left >= work.left && it.bounds.right <= work.right &&
            it.bounds.top >= work.top && it.bounds.bottom <= work.bottom && it.bounds.width > 0 && it.bounds.height > 0 })
        return result
    }
    /** Focusing bottom first and upper last keeps the upper content above the lower caption.
     * Only columns with overlapping adjacent windows require ordering. */
    fun focusOrder(plan: List<Placement>): List<Placement> =
        plan.filter { p -> plan.any { q -> q.overlap > 0 && q.slot.column == p.slot.column } }
            .sortedWith(compareByDescending<Placement> { it.slot.content.top }.thenBy { it.slot.column })

    fun orderVerified(plan: List<Placement>, layers: Map<Int,Int>): Boolean =
        plan.filter { it.overlap > 0 }.all { lower ->
            val upper = plan.singleOrNull { it.slot.column == lower.slot.column && it.slot.content.bottom == lower.slot.content.top }
                ?: return@all false
            val a = layers[upper.task.id] ?: return@all false
            val b = layers[lower.task.id] ?: return@all false
            a > b
        }
}

/** Session only: no task-id restoration across an unplug, process death or display mode change. */
internal class FovZoneSession {
    data class Original(val task: DexTasks.Task, val bounds: DexTasks.Bounds)
    private val originals = linkedMapOf<Int,Original>()
    private data class Caption(val component: String, val display: Int, val height: Int)
    private val captions = mutableMapOf<Int,Caption>()
    fun remember(task: DexTasks.Task) {
        val old = originals[task.id]
        if (old == null || old.task.component != task.component || old.task.displayId != task.displayId)
            originals[task.id] = Original(task,task.bounds)
    }
    fun entries() = originals.values.toList()
    fun rememberCaption(task: DexTasks.Task, height: Int) {
        if (height in 12..120) captions[task.id] = Caption(task.component,task.displayId,height)
    }
    fun caption(task: DexTasks.Task): Int? = captions[task.id]?.takeIf {
        it.component == task.component && it.display == task.displayId
    }?.height
    fun retainTasks(tasks: List<DexTasks.Task>) {
        val ids = tasks.map { it.id }.toSet()
        captions.keys.retainAll(ids)
    }
    fun forget(id: Int) { originals.remove(id); captions.remove(id) }
    fun clear() { originals.clear(); captions.clear() }
}
