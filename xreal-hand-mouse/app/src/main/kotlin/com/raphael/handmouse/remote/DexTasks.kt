package com.raphael.handmouse.remote

/**
 * DeX window actions through the activity manager instead of the window caption (spec section Q).
 * The caption's buttons are not in the accessibility tree and tapping them by position needs a
 * guessed layout; `am` acts on the task itself. Measured 2026-11-19 on the SM-S937N (SDK 37) with
 * Settings in a freeform DeX window: `am task resize <id> 0 0 1920 1080` filled the DeX screen and
 * `am stack remove <id>` closed the window.
 */
internal object DexTasks {
    /** Lists every root task with its display, and each task's component, bounds and visibility. */
    val LIST_COMMAND = arrayOf("/system/bin/sh", "-c", "am stack list")

    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val area: Long get() = width.toLong() * height
        fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
    }

    data class Task(
        val id: Int,
        val displayId: Int,
        val component: String,
        val bounds: Bounds,
        val visible: Boolean,
    )

    private val ROOT = Regex("""^\s*(?:RootTask|Stack)\s+id=\d+\b.*?\bdisplayId\s*=\s*(-?\d+)\b""")
    private val TASK = Regex("""^\s*taskId\s*=\s*(\d+):\s*(\S+)\s+bounds=\[\s*(-?\d+),\s*(-?\d+)\s*\]\s*\[\s*(-?\d+),\s*(-?\d+)\s*\].*?\bvisible=(true|false)\b""")

    /** A parse report distinguishes an actual absent task from an unsupported/partial dump. */
    data class Snapshot(val tasks: List<Task>, val displays: Set<Int>, val incomplete: Set<Int>) {
        fun completeFor(displayId: Int) = displayId in displays && displayId !in incomplete &&
            tasks.any { it.displayId == displayId }
    }

    fun snapshot(output: String): Snapshot {
        var display: Int? = null
        val displays = mutableSetOf<Int>()
        val incomplete = mutableSetOf<Int>()
        val tasks = ArrayList<Task>()
        for (line in output.lineSequence()) {
            val root = ROOT.find(line)
            if (root != null) {
                display = root.groupValues[1].toIntOrNull()
                display?.let { displays += it }
                continue
            }
            if (line.trimStart().startsWith("RootTask ") || line.trimStart().startsWith("Stack ")) {
                // An unrecognised root header could hide the task we are about to verify.
                incomplete += displays
                display = null
                continue
            }
            val d = display ?: continue
            if (!line.trimStart().startsWith("taskId")) continue
            val m = TASK.find(line)
            if (m == null) { incomplete += d; continue }
            val g = m.groupValues
            val task = runCatching {
                Task(g[1].toInt(), d, g[2], Bounds(g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt()), g[7] == "true")
            }.getOrNull()
            if (task == null) incomplete += d else tasks += task
        }
        return Snapshot(tasks, displays, incomplete)
    }

    fun parse(output: String): List<Task> = snapshot(output).tasks

    /** Match the actual accessibility target by package and/or its bounds. Do not pick a
     * different overlapping app just because its window is smaller. */
    fun selectWindowTask(tasks: List<Task>, displayId: Int, x: Float?, y: Float?,
                         windowBounds: Bounds?, packageName: String?): Task? {
        val apps = tasks.filter {
            it.displayId == displayId && it.visible && it.bounds.width > 0 && it.bounds.height > 0 &&
                it.component != "unknown" && !isLauncher(it.component)
        }
        val candidates = if (packageName != null) apps.filter { it.component.substringBefore('/') == packageName } else apps
        if (windowBounds != null) {
            val same = candidates.filter { near(it.bounds, windowBounds) }
            if (same.size == 1) return same.single()
            if (same.size > 1) return null
            if (packageName == null) return null
        }
        if (packageName != null && candidates.size == 1) return candidates.single()
        if (x == null || y == null) return null
        return candidates.filter { it.bounds.contains(x, y) }.singleOrNull()
    }

    enum class Readback { APPLIED, UNCHANGED, OTHER_CHANGE, UNKNOWN }

    fun readback(before: Task, expected: Bounds?, report: Snapshot): Readback {
        if (!report.completeFor(before.displayId)) return Readback.UNKNOWN
        val sameId = report.tasks.filter { it.id == before.id }
        if (sameId.isEmpty()) return if (expected == null) Readback.APPLIED else Readback.OTHER_CHANGE
        val current = sameId.singleOrNull() ?: return Readback.UNKNOWN
        if (current.displayId != before.displayId ||
            current.component.substringBefore('/') != before.component.substringBefore('/')) return Readback.OTHER_CHANGE
        if (!current.visible) return Readback.OTHER_CHANGE
        if (expected != null && near(current.bounds, expected)) return Readback.APPLIED
        return if (near(current.bounds, before.bounds)) Readback.UNCHANGED else Readback.OTHER_CHANGE
    }

    /**
     * The task a window button acts on: a visible app task on [displayId] (not the empty "unknown"
     * desk container, not the DeX launcher). With [windowBounds] (the accessibility window under
     * the cursor, which knows the stacking order) the task with the same bounds wins; otherwise the
     * smallest task containing ([x], [y]); without a point, the smallest visible one.
     */
    fun target(
        tasks: List<Task>,
        displayId: Int,
        x: Float?,
        y: Float?,
        windowBounds: Bounds?,
    ): Task? {
        val apps = tasks.filter {
            it.displayId == displayId && it.visible && it.component != "unknown" && !isLauncher(it.component)
        }
        if (windowBounds != null) {
            apps.firstOrNull { near(it.bounds, windowBounds) }?.let { return it }
        }
        val under = if (x != null && y != null) apps.filter { it.bounds.contains(x, y) } else apps
        return under.minByOrNull { it.bounds.area }
    }

    /** Whether [bounds] fill a display of [displayWidth] × [displayHeight] (a maximized window), within a few pixels. */
    fun fillsDisplay(bounds: Bounds, displayWidth: Int, displayHeight: Int): Boolean =
        near(bounds, Bounds(0, 0, displayWidth, displayHeight))

    /** Bounds for a maximize toggle: the whole display, or back to [restore] (or a centred window). */
    fun toggleBounds(current: Bounds, displayWidth: Int, displayHeight: Int, restore: Bounds?): Bounds {
        val full = Bounds(0, 0, displayWidth, displayHeight)
        if (!fillsDisplay(current, displayWidth, displayHeight)) return full
        if (restore != null && !near(restore, full)) return restore
        val w = displayWidth * 2 / 3
        val h = displayHeight * 2 / 3
        val l = (displayWidth - w) / 2
        val t = (displayHeight - h) / 2
        return Bounds(l, t, l + w, t + h)
    }

    /** Recognize legacy fullscreen as well as taskbar-preserving work-area maximize. */
    fun isMaximized(current: Bounds, full: Bounds, work: Bounds?) =
        near(current,full) || (work != null && near(current,work))

    fun toggleWorkBounds(current: Bounds, full: Bounds, work: Bounds?, restore: Bounds?): Bounds {
        val target = work ?: full
        if (!isMaximized(current,full,work)) return target
        if (restore != null && !isMaximized(restore,full,work)) return restore
        val w = target.width * 2 / 3
        val h = target.height * 2 / 3
        val l = target.left + (target.width-w)/2
        val t = target.top + (target.height-h)/2
        return Bounds(l,t,l+w,t+h)
    }

    fun resizeCommand(taskId: Int, b: Bounds) =
        arrayOf("/system/bin/sh", "-c", "am task resize $taskId ${b.left} ${b.top} ${b.right} ${b.bottom}")

    /** AOSP task focus, verified on the target only by subsequent geometry/layer readback. */
    fun focusCommand(taskId: Int) = arrayOf("/system/bin/am", "task", "focus", taskId.toString())

    fun removeCommand(taskId: Int) = arrayOf("/system/bin/sh", "-c", "am stack remove $taskId")

    internal fun isLauncher(component: String) = "launcher" in component.lowercase()

    internal fun near(a: Bounds, b: Bounds, slack: Int = 8) =
        kotlin.math.abs(a.left - b.left) <= slack && kotlin.math.abs(a.top - b.top) <= slack &&
            kotlin.math.abs(a.right - b.right) <= slack && kotlin.math.abs(a.bottom - b.bottom) <= slack
}
