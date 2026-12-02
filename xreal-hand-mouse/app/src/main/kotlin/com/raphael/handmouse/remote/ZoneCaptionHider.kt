package com.raphael.handmouse.remote

/** Verified Samsung DeX sequence: enter native immersive mode, then restore Zone bounds. */
internal class ZoneCaptionHider(
    private val task: DexTasks.Task,
    private val full: DexTasks.Bounds,
    private val command: (Array<String>, (Int, String) -> Unit) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val targetOnTop: () -> Boolean,
    private val complete: (Boolean) -> Unit,
) {
    fun run() {
        read { current, input, immersive ->
            when {
                current?.bounds != task.bounds -> complete(false)
                immersive -> complete(true)
                else -> {
                    val point = button(input, task)
                    if (point != null && targetOnTop()) enter(point)
                    else command(DexTasks.focusCommand(task.id)) { code, _ ->
                        if (code != 0) complete(false)
                        else later(120) {
                            read { afterFocus, frames, alreadyHidden ->
                                val focusedButton = button(frames, task)
                                when {
                                    afterFocus?.bounds != task.bounds -> complete(false)
                                    alreadyHidden -> complete(true)
                                    focusedButton != null && targetOnTop() -> enter(focusedButton)
                                    else -> complete(false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun enter(point: Pair<Int, Int>) {
        command(arrayOf("/system/bin/input", "-d", task.displayId.toString(), "tap",
            point.first.toString(), point.second.toString())) { _, _ ->
            later(180) { verifyEntry(retry = true) }
        }
    }

    private fun verifyEntry(retry: Boolean) {
        read { current, _, immersive ->
            when {
                current == null -> complete(false)
                current.bounds == full || immersive -> restore()
                retry -> later(250) { verifyEntry(retry = false) }
                else -> complete(false)
            }
        }
    }

    private fun restore() {
        command(DexTasks.resizeCommand(task.id, task.bounds)) { _, _ ->
            later(155) {
                read { current, _, immersive ->
                    complete(current?.bounds == task.bounds && immersive)
                }
            }
        }
    }

    private fun read(result: (DexTasks.Task?, String, Boolean) -> Unit) {
        command(QUERY) { code, output ->
            val sections = output.split(INPUT_MARKER, SHELL_MARKER, limit = 3)
            if (code != 0 || sections.size != 3) {
                result(null, "", false)
            } else {
                val snapshot = DexTasks.snapshot(sections[0])
                val current = if (snapshot.completeFor(task.displayId)) snapshot.tasks.singleOrNull {
                    it.id == task.id && it.component == task.component && it.displayId == task.displayId && it.visible
                } else null
                result(current, sections[1], immersiveTask(sections[2], task.displayId) == task.id)
            }
        }
    }

    companion object {
        private const val INPUT_MARKER = "---ZONE-CAPTION-INPUT---"
        private const val SHELL_MARKER = "---ZONE-CAPTION-SHELL---"
        private val QUERY = arrayOf("/system/bin/sh", "-c",
            "am stack list && echo '$INPUT_MARKER' && " +
                "dumpsys input | sed '/Input Dispatcher State at time of last ANR/,\$d' | grep 'frame=\\['; " +
                "echo '$SHELL_MARKER'; wm shell dump | grep -E 'Display #[0-9]+:|fullImmersiveTaskId='")
        private val display = Regex("""^Display #(\d+):$""")
        private val frame = Regex("""frame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")
        private val region = Regex("""touchableRegion=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")

        internal fun immersiveTask(output: String, displayId: Int): Int? {
            var activeDisplay = -1
            val found = mutableSetOf<Int>()
            for (line in output.lineSequence().map(String::trim)) {
                display.matchEntire(line)?.let { activeDisplay = it.groupValues[1].toInt() }
                if (activeDisplay == displayId && line.startsWith("fullImmersiveTaskId="))
                    line.substringAfter('=').toIntOrNull()?.let(found::add)
            }
            return found.singleOrNull()
        }

        private fun bounds(match: MatchResult): DexTasks.Bounds {
            val (l, t, r, b) = match.destructured
            return DexTasks.Bounds(l.toInt(), t.toInt(), r.toInt(), b.toInt())
        }

        /** This coordinate is calibrated for the Samsung 60 px / 240 dpi DeX control row. */
        internal fun button(input: String, task: DexTasks.Task): Pair<Int, Int>? {
            val zone = task.bounds
            if (zone.width < 360 || zone.height < 120) return null
            val x = zone.right - 114
            val y = zone.top + 30
            val strip = zone.copy(bottom = zone.top + 60)
            val windows = input.lineSequence().filter {
                "displayId=${task.displayId}," in it && "frame=" in it &&
                    "NOT_VISIBLE" !in it && "NOT_TOUCHABLE" !in it && "NO_INPUT_CHANNEL" !in it
            }.toList()
            val index = windows.indexOfFirst {
                ("name=Embedded{Caption of Task=" in it || "name=Embedded{View root of ReusableWindowDecorViewHost" in it) &&
                    frame.find(it)?.let(::bounds) == strip &&
                    region.find(it)?.let(::bounds)?.contains(x.toFloat(), y.toFloat()) == true
            }
            if (index < 0) return null
            val hitsOtherWindow = windows.take(index).any {
                "Decor container of Task=${task.id}#" !in it &&
                    frame.find(it)?.let(::bounds)?.contains(x.toFloat(), y.toFloat()) == true
            }
            return if (hitsOtherWindow) null else x to y
        }
    }
}
