package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

/** Synchronous fake shell. Not Samsung hardware evidence. */
class FovZoneRunnerTest {
    private val work = DexTasks.Bounds(0,0,1920,1024)
    private val minimum = FovZones.Minimum()
    private val cfg = FovZones.Config(centerWidth=30)
    private class Fake(n: Int) {
        val tasks = (1..n).associateWith { id ->
            DexTasks.Task(id,22,"test.app$id/.Main",DexTasks.Bounds(50*id,20*id,50*id+700,20*id+600),true)
        }.toMutableMap()
        val original = tasks.toMap()
        val layers = tasks.keys.associateWith { it }.toMutableMap()
        val resize = mutableListOf<Pair<Int,DexTasks.Bounds>>()
        val focus = mutableListOf<Int>()
        var alive = true
        var clampFirst = false
        var clampNegativeTop = false
        var rejectNegativeTop = false
        var hideInitialLayers = false
        var cancelAfterFirstResize = false
        var rejectFocus = false
        var queries = 0
        var result = ""
        var changed: Set<Int> = emptySet()
        var learned: FovZones.Minimum? = null
        val session = FovZoneSession()

        private fun dump() = buildString {
            appendLine("RootTask id=1 bounds=[0,0][1920,1080] displayId=22 userId=0")
            for (task in tasks.values) {
                val b = task.bounds
                appendLine(" taskId=${task.id}: ${task.component} bounds=[${b.left},${b.top}][${b.right},${b.bottom}] userId=0 visible=true")
            }
        }
        private fun decor() = buildString {
            appendLine(SystemCursorQuery.DECOR_MARKER)
            for (task in tasks.values) {
                val b = task.bounds
                appendLine("name=WindowDecorViewHost, displayId=22 frame=[${b.left},${b.top}][${b.right},${b.top+60}]")
            }
        }
        fun command(args: Array<String>, reply: (Int,String)->Unit) {
            if (args.contentEquals(DexTasks.LIST_COMMAND)) { queries++; reply(0,dump()); return }
            if (args.contentEquals(SystemCursorQuery.COMMAND)) { reply(0,decor()); return }
            if (args.size == 3 && args[2].startsWith("am task resize ")) {
                val p = args[2].split(" ").drop(3).map { it.toInt() }
                val id = p[0]
                val requested = DexTasks.Bounds(p[1],p[2],p[3],p[4])
                resize += id to requested
                if (rejectNegativeTop && requested.top < 0) {
                    reply(255, "Error: bad top arg: ${requested.top}\nError: invalid input bounds")
                    return
                }
                val actual = if (clampFirst && resize.size == 1) requested.copy(bottom=requested.top+550)
                    else if (clampNegativeTop && requested.top<0) requested.copy(top=0) else requested
                tasks[id] = tasks.getValue(id).copy(bounds=actual)
                if (cancelAfterFirstResize && resize.size == 1) alive = false
                reply(0,"")
                return
            }
            if (args.size == 4 && args[1] == "task" && args[2] == "focus") {
                val id = args[3].toInt()
                focus += id
                if (rejectFocus) { reply(1,"unsupported"); return }
                layers[id] = layers.values.maxOrNull()!!+1
                reply(0,"")
                return
            }
            error("Unexpected command: "+args.joinToString(" "))
        }

        fun run(work: DexTasks.Bounds, cfg: FovZones.Config, min: FovZones.Minimum,
                restore: Boolean = false, count: Int? = null) {
            result = ""
            FovZoneRunner(displayId=22,work=work,config=cfg,minimum=min,session=session,
                ownPackage="test.own",command=::command,
                layers={ list ->
                    if (hideInitialLayers && resize.isEmpty()) emptyMap()
                    else list.associate { it.id to layers.getValue(it.id) }
                },
                live={ alive },later={ delay, next -> if (delay < 10_000) next() },
                log={},complete={ status, ids -> result=status; changed=ids },
                onLearn={ learned=it },configuredCount=count).run(restore)
            assertTrue("runner must complete",result.isNotEmpty())
        }
    }

    @Test fun configuredBatchUsesSixSlotsAndLeavesExtraWindowsUntouched() {
        val f = Fake(7)
        f.run(work, cfg.copy(centerWidth=46, centerTop=46, centerBottom=46,
            overlapPx=48, manualOverlap=true), minimum, count=6)
        assertTrue(f.result.contains("BOUNDS_VERIFIED"))
        assertEquals(f.original[1], f.tasks[1])
        assertEquals(setOf(2,3,4,5,6,7), f.changed)
        assertEquals(512-48,f.tasks.getValue(4).bounds.top)
        assertTrue(f.result.contains("미배치 1개"))
    }

    @Test fun impossibleFiveSixAndNarrowColumnsNeverMutate() {
        for (n in listOf(5,6)) {
            val f = Fake(n)
            f.run(work,cfg,minimum)
            assertTrue(f.result.contains("INFEASIBLE_LAYOUT"))
            assertTrue(f.result.contains("capacity=4"))
            assertTrue(f.resize.isEmpty() && f.focus.isEmpty())
            assertEquals(1,f.queries)
            assertEquals(f.original,f.tasks)
            assertTrue(f.session.entries().isEmpty())
        }
        val f = Fake(2)
        f.run(work,cfg.copy(centerWidth=65),minimum)
        assertTrue(f.result.contains("capacity=0"))
        assertTrue(f.resize.isEmpty() && f.focus.isEmpty())
    }

    @Test fun fourWindowsReapplyFocusOnlyAndRestore() {
        val f = Fake(4)
        f.run(work,cfg,minimum)
        assertTrue(f.result.contains("BOUNDS_VERIFIED"))
        assertEquals(4,f.resize.size)
        assertEquals(listOf(3,4,1,2),f.focus)
        val arranged = f.tasks.toMap()
        assertEquals(DexTasks.Bounds(0,452,672,1024),arranged.getValue(3).bounds)
        f.layers[3] = 100 // user clicked lower-left window
        f.focus.clear(); f.resize.clear()
        f.run(work,cfg,minimum)
        assertTrue(f.result.contains("BOUNDS_VERIFIED"))
        assertFalse(f.result.contains("Z_ORDER_UNVERIFIED"))
        assertEquals(listOf(3,4,1,2),f.focus)
        assertTrue(f.resize.isEmpty())
        assertEquals(arranged,f.tasks)
        f.run(work,cfg,minimum,restore=true)
        assertTrue(f.result.contains("RESTORE_BOUNDS_VERIFIED"))
        assertEquals(f.original,f.tasks)
        assertTrue(f.session.entries().isEmpty())
    }

    @Test fun clampLearnsThenRollsBackWithoutMovingOtherTasks() {
        val f = Fake(4)
        f.clampFirst = true
        f.run(work,cfg,minimum)
        assertTrue(f.result.contains("MIN_SIZE_OR_CLAMP"))
        assertEquals(FovZones.Minimum(518,550),f.learned)
        assertEquals(listOf(1,1),f.resize.map { it.first })
        assertTrue(f.focus.isEmpty())
        assertEquals(f.original,f.tasks)
        f.resize.clear()
        f.run(work,cfg,f.learned!!)
        assertTrue(f.result.contains("INFEASIBLE_LAYOUT"))
        assertTrue(f.resize.isEmpty())
    }

    @Test fun topClipClampKeepsVerifiedOrdinarySlotsAndOverlap() {
        val f=Fake(4)
        f.clampNegativeTop=true
        f.run(work,cfg.copy(clipTopCaption=true),minimum)
        assertTrue(f.result.contains("TOP_CLIP_CLAMPED"))
        assertEquals(DexTasks.Bounds(0,0,672,512),f.tasks.getValue(1).bounds)
        assertEquals(DexTasks.Bounds(0,452,672,1024),f.tasks.getValue(3).bounds)
        assertEquals(listOf(3,4,1,2),f.focus)
        assertNull(f.learned)
    }

    @Test fun negativeShellBoundsRejectionKeepsBatchAndLowerCaptionOverlap() {
        val f = Fake(4).apply {
            rejectNegativeTop = true
            hideInitialLayers = true
        }
        f.run(work, cfg.copy(clipTopCaption=true), minimum, count=4)
        assertTrue(f.result.contains("TOP_CLIP_CLAMPED"))
        assertTrue(f.result.contains("BOUNDS_VERIFIED"))
        assertEquals(DexTasks.Bounds(0,0,672,512), f.tasks.getValue(1).bounds)
        assertEquals(DexTasks.Bounds(0,452,672,1024), f.tasks.getValue(3).bounds)
        assertEquals(listOf(3,4,1,2), f.focus)
    }

    @Test fun focusRejectionDoesNotPretendStackingWorked() {
        val f = Fake(4)
        f.rejectFocus = true
        f.run(work,cfg,minimum)
        assertTrue(f.result.contains("BOUNDS_VERIFIED"))
        assertTrue(f.result.contains("Z_ORDER_UNAVAILABLE"))
        assertEquals(4,f.resize.size)
        assertEquals(listOf(3),f.focus)
    }

    @Test fun generationCancellationStopsFurtherMutations() {
        val f = Fake(4)
        f.cancelAfterFirstResize = true
        f.run(work,cfg,minimum)
        assertTrue(f.result.contains("CANCELLED"))
        assertEquals(1,f.resize.size)
        assertTrue(f.focus.isEmpty())
        // A command already delivered before the disconnect cannot be retroactively undone.
        assertEquals(setOf(1),f.changed)
    }
}
