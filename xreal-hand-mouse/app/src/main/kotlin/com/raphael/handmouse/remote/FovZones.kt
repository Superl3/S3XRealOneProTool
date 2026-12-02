package com.raphael.handmouse.remote

import kotlin.math.abs
import kotlin.math.roundToInt

/** Real DeX display pixels. Side rows are independent of the reserved center rows. */
internal object FovZones {
    enum class Mode { CENTER, UPPER_CENTER, ALL_CENTER }
    data class Config(
        val mode: Mode = Mode.ALL_CENTER,
        val centerWidth: Int = 46,
        val centerHeight: Int = 32,
        val overlapPx: Int = 60,
        val manualOverlap: Boolean = false,
        val clipTopCaption: Boolean = false,
        val centerTop: Int = -1,
        val centerBottom: Int = -1,
    ) {
        val hasCustomCenter get() = centerTop >= 0 && centerBottom >= 0
        fun centerBands(): Pair<Int, Int> {
            if (hasCustomCenter) return centerTop to centerBottom
            val band = (100 - centerHeight) / 2
            return (if (mode == Mode.CENTER) band else 0) to (if (mode != Mode.ALL_CENTER) band else 0)
        }
        fun valid() = centerWidth in 20..65 && centerHeight in 25..75 && overlapPx in 0..120 &&
            ((centerTop == -1 && centerBottom == -1) ||
                (centerTop in 0..60 && centerBottom in 0..60 && centerTop + centerBottom <= 92))
    }

    /** 456 px measured height floor; 518 px is a known accepted width, NOT a measured
     * minimum width. Use it conservatively until a narrower width is verified.
     * Scale the baseline with the external display density. */
    data class Minimum(val width: Int = 518, val height: Int = 456) {
        init { require(width > 0 && height > 0) }
        companion object {
            fun forDensity(dpi: Int): Minimum {
                require(dpi > 0)
                return Minimum((518.0*dpi/240).roundToInt().coerceAtLeast(1),
                    (456.0*dpi/240).roundToInt().coerceAtLeast(1))
            }
        }
        fun accepts(b: DexTasks.Bounds) = b.width >= width && b.height >= height

        /** Learn a conservative floor only from anchored size expansion. Do not interpret
         * an unchanged, relocated or full-work-area task as a measured minimum. */
        fun learnedFrom(requested: DexTasks.Bounds, actual: DexTasks.Bounds, before: DexTasks.Bounds,
                        work: DexTasks.Bounds): Minimum {
            if (actual == before || actual == work || actual.left != requested.left ||
                actual.top != requested.top || actual.width < requested.width ||
                actual.height < requested.height || actual.width > work.width ||
                actual.height > work.height) return this
            return Minimum(
                if (actual.width > requested.width) maxOf(width,actual.width) else width,
                if (actual.height > requested.height) maxOf(height,actual.height) else height)
        }
    }
    data class Slot(val cell: String, val content: DexTasks.Bounds, val column: Int, val row: Int) {
        val landscape get() = content.width >= content.height
        val ratio get() = content.width.toDouble()/content.height
    }
    data class Layout(val slots: List<Slot>, val capacity: Int, val requested: Int, val minimum: Minimum) {
        val feasible get() = requested > 0 && slots.size == requested
        fun failure() = "INFEASIBLE_LAYOUT requested=$requested capacity=$capacity required=${minimum.width}x${minimum.height}px"
    }
    data class Placement(val task: DexTasks.Task, val slot: Slot, val bounds: DexTasks.Bounds, val overlap: Int,
                         val topClip: Int = 0)

    private fun rect(l: Int, t: Int, r: Int, b: Int) = DexTasks.Bounds(l,t,r,b)
    fun intersects(a: DexTasks.Bounds, b: DexTasks.Bounds) =
        a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    private data class Grid(val x: List<Int>, val y: List<Int>)
    private fun grid(work: DexTasks.Bounds, config: Config): Grid {
        require(config.valid() && work.width >= 20 && work.height >= 20)
        val center = work.width * config.centerWidth / 100
        val left = work.left + (work.width-center)/2
        if (config.hasCustomCenter) {
            val (top, bottom) = config.centerBands()
            return Grid(listOf(work.left,left,left+center,work.right),
                listOf(work.top, work.top + work.height * top / 100,
                    work.bottom - work.height * bottom / 100, work.bottom))
        }
        val middle = work.height * config.centerHeight / 100
        val top = work.top + (work.height-middle)/2
        return Grid(listOf(work.left,left,left+center,work.right), listOf(work.top,top,top+middle,work.bottom))
    }
    fun clearArea(work: DexTasks.Bounds, config: Config): DexTasks.Bounds {
        val (x,y) = grid(work,config)
        if (config.hasCustomCenter) return rect(x[1],y[1],x[2],y[2])
        return rect(x[1],if (config.mode == Mode.CENTER) y[1] else y[0],x[2],
            if (config.mode == Mode.ALL_CENTER) y[3] else y[2])
    }

    private fun subsets(slots: List<Slot>): List<List<Slot>> =
        (0 until (1 shl slots.size)).map { mask -> slots.filterIndexed { i,_ -> (mask and (1 shl i)) != 0 } }

    /** Consider equal side rows (up to 3, within floor(height/minHeight)).
     * Unoccupied cells are allowed: two landscape windows can beat two tall columns.
     * Center top/bottom cells are independent and must also meet both minima. */
    fun layout(work: DexTasks.Bounds, config: Config, count: Int, minimum: Minimum = Minimum()): Layout {
        val (x,y) = grid(work,config)
        val rows = minOf(3,work.height/minimum.height)
        fun sideOptions(col: Int,label: String): List<List<Slot>> {
            if (x[col+1]-x[col] < minimum.width || rows == 0) return listOf(emptyList())
            val options = mutableListOf<List<Slot>>(emptyList())
            for (n in 1..rows) {
                val cells = (0 until n).map { i ->
                    Slot(label+(i+1),rect(x[col],work.top+work.height*i/n,x[col+1],
                        work.top+work.height*(i+1)/n),col,i)
                }
                if (cells.all { minimum.accepts(it.content) }) options.addAll(subsets(cells).drop(1))
            }
            return options
        }
        val central = if (config.hasCustomCenter) {
            listOf(0,2).filter { y[it] < y[it+1] }
        } else when(config.mode) {
            Mode.CENTER -> listOf(0,2)
            Mode.UPPER_CENTER -> listOf(2)
            Mode.ALL_CENTER -> emptyList()
        }
        val centerSlots = central.map { i -> Slot("C"+(i+1),rect(x[1],y[i],x[2],y[i+1]),1,i) }
            .filter { minimum.accepts(it.content) }
        val left = sideOptions(0,"L")
        val right = sideOptions(2,"R")
        val capacity = left.maxOf { it.size } + right.maxOf { it.size } + centerSlots.size
        if (count !in 1..capacity) return Layout(emptyList(),capacity,count,minimum)

        // Landscape count first, then side use, balance, less portrait distortion, area,
        // upper cells and a deterministic left preference. Ratio describes the visible
        // slot; an overlapped lower task's outer bounds include its covered caption.
        val compare = compareBy<List<Slot>> { if (config.hasCustomCenter) it.count { s -> s.column == 1 } else 0 }
            .thenBy { it.count { s -> s.landscape } }
            .thenBy { it.count { s -> s.column != 1 } }
            .thenBy { -abs(it.count { s -> s.column == 0 }-it.count { s -> s.column == 2 }) }
            .thenBy { it.sumOf { s -> minOf(1.0,s.ratio) } }
            .thenBy { it.sumOf { s -> s.content.area } }
            .thenBy { -it.sumOf { s -> s.content.top.toLong() } }
            .thenBy { it.count { s -> s.column == 0 } }
        var best: List<Slot>? = null
        val centerOptions = subsets(centerSlots)
        for (a in left) for (b in right) for (cc in centerOptions) {
            if (a.size+b.size+cc.size != count) continue
            val candidate = a+b+cc
            val prior = best
            if (prior == null || compare.compare(candidate,prior) > 0) best = candidate
        }
        val result = best.orEmpty().sortedWith(compareBy<Slot> { if (it.column == 1) 1 else 0 }
            .thenBy { it.content.top }.thenBy { it.column })
        val clear = clearArea(work,config)
        require(result.none { intersects(it.content,clear) || !minimum.accepts(it.content) })
        return Layout(result,capacity,count,minimum)
    }

    fun plan(work: DexTasks.Bounds, config: Config, tasks: List<DexTasks.Task>,
             minimum: Minimum = Minimum(), topCaption: (DexTasks.Task) -> Int = { 0 },
             fixedSlots: List<Slot>? = null,
             caption: (DexTasks.Task) -> Int): List<Placement> {
        require(tasks.map { it.id }.distinct().size == tasks.size)
        val ordered = tasks.sortedBy { it.id }
        val slots = fixedSlots ?: layout(work,config,ordered.size,minimum).let {
            require(it.feasible) { it.failure() }
            it.slots
        }
        require(slots.size == ordered.size)
        val result = ordered.zip(slots).map { (task,slot) ->
            val above = slots.singleOrNull { it.column == slot.column && it.content.bottom == slot.content.top &&
                it.content.left == slot.content.left && it.content.right == slot.content.right }
            val overlap = if (above != null) minOf(config.overlapPx,caption(task).coerceAtLeast(0),
                slot.content.height/3,above.content.height/3) else 0
            // Only physically topmost slots may extend offscreen. No manual guesses here.
            val clip = if (config.clipTopCaption && work.top == 0 && slot.content.top == 0)
                minOf(config.overlapPx,topCaption(task).coerceIn(0,120),slot.content.height/3) else 0
            Placement(task,slot,slot.content.copy(top=slot.content.top-overlap-clip),overlap,clip)
        }
        val clear = clearArea(work,config)
        require(result.none { intersects(it.bounds,clear) })
        require(result.all { it.bounds.left >= work.left && it.bounds.right <= work.right &&
            it.bounds.top >= work.top-it.topClip && it.bounds.bottom <= work.bottom && minimum.accepts(it.bounds) })
        return result
    }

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
