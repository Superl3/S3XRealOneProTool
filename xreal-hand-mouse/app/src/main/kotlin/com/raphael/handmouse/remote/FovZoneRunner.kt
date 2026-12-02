package com.raphael.handmouse.remote

/** Serialized, explicitly initiated task operations on one verified physical DeX display.
 * All callbacks run on the main thread, including [later]. Never click app contents or relaunch apps.
 * The task list is re-read before each mutation and after every resize. Partial results retain
 * session-local original bounds for explicit Restore. No blind retry or automatic focus loop. */
internal class FovZoneRunner(
    private val displayId: Int,
    private val work: DexTasks.Bounds,
    private val config: FovZones.Config,
    private val minimum: FovZones.Minimum,
    private val session: FovZoneSession,
    private val ownPackage: String,
    private val command: (Array<String>, (Int,String)->Unit)->Unit,
    private val layers: (List<DexTasks.Task>)->Map<Int,Int>,
    private val live: ()->Boolean,
    private val later: (Long,()->Unit)->Unit,
    private val log: (String)->Unit,
    private val complete: (String,Set<Int>)->Unit,
    private val onTaskCount: (Int)->Unit = {},
    private val onLearn: (FovZones.Minimum)->Unit = {},
    private val configuredCount: Int? = null,
    private val onArranged: (DexTasks.Task?) -> Unit = {},
) {
    private val changed = linkedSetOf<Int>()
    private var finished = false
    private var pending = 0
    private var captionMissing = false
    private var missingOriginals = 0
    private var focusUnavailable = false
    private var topClipClamped = false
    private var initialTasks = emptySet<Int>()
    private var selectedCount = 0

    private fun finish(status: String) {
        if (finished) return
        finished = true
        log("FOV $status changed=$changed")
        val remaining = initialTasks.size - selectedCount
        val suffix = if (configuredCount != null && status.startsWith("BOUNDS_VERIFIED") && remaining > 0)
            " · 미배치 ${remaining}개" else ""
        complete("FOV: $status$suffix",changed.toSet())
    }
    private fun valid() = !finished && live()
    private fun call(args: Array<String>, callback: (Int,String)->Unit) {
        if (!valid()) { finish("CANCELLED"); return }
        val token = ++pending
        // RemoteShellBridge has its own command timeout; never accept a late callback as success.
        later(10_000) { if (!finished && pending == token) finish("COMMAND_TIMEOUT · 복원 필요") }
        try {
            command(args) { code, output ->
                if (finished || pending != token) return@command
                pending++
                if (!valid()) { finish("CANCELLED"); return@command }
                try { callback(code,output) }
                catch (e: Exception) { log("Callback error ${e.javaClass.simpleName}: ${e.message}"); finish("EXPERIMENT_ERROR · 복원 필요") }
            }
        } catch (_: Exception) { finish("COMMAND_ERROR · 복원 필요") }
    }
    private fun read(callback: (DexTasks.Snapshot)->Unit) {
        call(DexTasks.LIST_COMMAND) { code, output ->
            val snap = DexTasks.snapshot(output)
            if (code != 0 || !snap.completeFor(displayId)) finish("TASK_LIST_UNAVAILABLE")
            else callback(snap)
        }
    }
    private fun same(s: DexTasks.Snapshot, task: DexTasks.Task): DexTasks.Task? =
        s.tasks.singleOrNull { it.id == task.id && it.displayId == displayId &&
            it.component == task.component && it.visible && it.bounds.width > 0 && it.bounds.height > 0 }

    private fun apps(s: DexTasks.Snapshot): List<DexTasks.Task> = s.tasks.filter {
        val pkg = it.component.substringBefore('/')
        it.displayId == displayId && it.visible && it.bounds.width > 0 && it.bounds.height > 0 &&
            '/' in it.component && pkg != ownPackage && pkg != "com.android.systemui" && !DexTasks.isLauncher(it.component)
    }
    fun run(restore: Boolean) {
        log("Begin restore=$restore display=$displayId work=$work config=$config minimum=$minimum")
        read { snap ->
            if (restore) {
                val items = session.entries().mapNotNull { original ->
                    same(snap,original.task)?.let { it to original.bounds }
                }
                missingOriginals = session.entries().size - items.size
                if (items.isEmpty()) { finish("NO_RESTORABLE_WINDOWS"); return@read }
                restoreNext(items,0)
                return@read
            }
            val tasks = apps(snap)
            initialTasks = tasks.map { it.id }.toSet()
            onTaskCount(tasks.size)
            if (tasks.isEmpty()) { finish("NO_APP_WINDOWS"); return@read }
            val layout = configuredCount?.let { ManualZonePlan.layout(work,config,it,minimum) }
                ?: FovZones.layout(work,config,tasks.size,minimum)
            log("Preflight requested=${tasks.size} capacity=${layout.capacity} minimum=$minimum")
            if (layout.slots.isEmpty()) { finish(layout.failure()); return@read }
            val stack = layers(tasks)
            // Layer order is needed for choosing which tasks to skip. Verify the resulting
            // overlap order separately after resizing the tasks with known IDs.
            if (tasks.size > layout.slots.size && stack.size != tasks.size) {
                finish("AMBIGUOUS_WINDOW_LIST")
                return@read
            }
            session.retainTasks(tasks)
            val selected = tasks.sortedByDescending { stack[it.id] }.take(layout.slots.size)
            selectedCount = selected.size
            val slots = layout.slots.take(selected.size)
            if (config.overlapPx == 0) prepare(selected, slots, emptyList())
            else call(SystemCursorQuery.COMMAND) { code, output ->
                val frames = if (code == 0) SystemCursorQuery.parse(output,displayId).decorFrames else emptyList()
                prepare(selected,slots,frames)
            }
        }
    }
    private fun prepare(tasks: List<DexTasks.Task>, slots: List<FovZones.Slot>, frames: List<SystemCursorQuery.Frame>) {
        val heights = tasks.associate { t ->
            val measured = SystemCursorQuery.captionHeight(t,frames)
            if (measured != null) session.rememberCaption(t,measured)
            val known = measured ?: session.caption(t)
            if (known != null) log("Caption task=${t.id} px=$known source=${if (measured != null) "measured" else "same-session cache"}")
            else if (config.manualOverlap) log("Caption task=${t.id} manual px=${config.overlapPx}; content may be obscured")
            t.id to known
        }
        val plan = try {
            FovZones.plan(work,config,tasks,minimum,
                topCaption={ heights[it.id] ?: if (config.manualOverlap) config.overlapPx else 0 },
                fixedSlots=slots) {
                if (config.manualOverlap && configuredCount != null) config.overlapPx else
                    heights[it.id] ?: if (config.manualOverlap) config.overlapPx else 0
            }.toMutableList()
        } catch (_: Exception) { finish("INVALID_LAYOUT"); return }
        captionMissing = config.overlapPx > 0 && plan.any { p ->
            p.overlap == 0 && plan.any { q -> q.slot.column == p.slot.column && q.slot.content.bottom == p.slot.content.top }
        }
        plan.forEach { log("Plan task=${it.task.id} slot=${it.slot.cell} bounds=${it.bounds} overlap=${it.overlap} topClip=${it.topClip}") }
        resizeNext(plan,0)
    }
    private fun resizeNext(plan: MutableList<FovZones.Placement>, index: Int) {
        if (!valid()) { finish("CANCELLED"); return }
        if (index == plan.size) { focusNext(plan,FovZones.focusOrder(plan),0); return }
        val p = plan[index]
        read { snap ->
            val current = same(snap,p.task)
            if (current == null || apps(snap).map { it.id }.toSet() != initialTasks) {
                finish("TASK_SET_CHANGED · 복원 필요"); return@read
            }
            if (current.bounds == p.bounds) { resizeNext(plan,index+1); return@read }
            session.remember(current)
            changed += current.id // also retain for an unconfirmed mutation
            call(DexTasks.resizeCommand(current.id,p.bounds)) { code, output ->
                if (code != 0) {
                    if (p.topClip > 0 && output.contains("bad top arg: ${p.bounds.top}")) {
                        log("TOP_CLIP_REJECTED task=${current.id} requested=${p.bounds}")
                        useUnclippedSlot(plan, index)
                    } else finish("RESIZE_REJECTED task=${current.id} · 복원 필요")
                    return@call
                }
                later(300) {
                    read { report ->
                        val actual = same(report,current)
                        if (p.topClip > 0 && actual?.bounds == p.slot.content) {
                            log("TOP_CLIP_CLAMPED task=${p.task.id} actual=${actual?.bounds}")
                            useUnclippedSlot(plan, index)
                        } else if (actual?.bounds != p.bounds) {
                            log("RESIZE_MISMATCH task=${current.id} requested=${p.bounds} actual=${actual?.bounds}")
                            // Android min-size clamping can intrude into reserved FOV. Roll back this
                            // task only when identity is still known, and stop the batch.
                            if (actual == null) finish("PARTIAL_RESIZE · 복원 필요")
                            else {
                                val learned = if (p.topClip > 0) minimum else minimum.learnedFrom(p.bounds,actual.bounds,current.bounds,work)
                                if (learned != minimum) {
                                    log("MIN_SIZE_LEARNED old=$minimum new=$learned")
                                    onLearn(learned)
                                }
                                restoreOne(actual,current.bounds) { ok ->
                                    finish(if (ok) "MIN_SIZE_OR_CLAMP · 해당 창 원복, 나머지는 복원 가능 · minimum=$learned" else "PARTIAL_RESIZE · 복원 필요")
                                }
                            }
                        } else resizeNext(plan,index+1)
                    }
                }
            }
        }
    }
    private fun useUnclippedSlot(plan: MutableList<FovZones.Placement>, index: Int) {
        val placement = plan[index]
        plan[index] = placement.copy(bounds = placement.slot.content, topClip = 0)
        topClipClamped = true
        resizeNext(plan, index)
    }

    private fun focusNext(plan: List<FovZones.Placement>, order: List<FovZones.Placement>, index: Int) {
        if (!valid()) { finish("CANCELLED"); return }
        if (index == order.size) { verifyFinal(plan); return }
        val p = order[index]
        read { report ->
            if (apps(report).map { it.id }.toSet() != initialTasks ||
                same(report,p.task)?.bounds != p.bounds) { finish("GEOMETRY_CHANGED · 복원 필요"); return@read }
            call(DexTasks.focusCommand(p.task.id)) { code, output ->
                log("FOCUS task=${p.task.id} exit=$code output=${output.trim().take(300)}")
                if (code != 0) { focusUnavailable = true; verifyFinal(plan); return@call }
                later(150) { focusNext(plan,order,index+1) }
            }
        }
    }
    private fun verifyFinal(plan: List<FovZones.Placement>) {
        read { report ->
            if (apps(report).map { it.id }.toSet() != initialTasks ||
                plan.any { same(report,it.task)?.bounds != it.bounds }) {
                finish("GEOMETRY_CHANGED · 복원 필요"); return@read
            }
            val actual = plan.map { same(report,it.task)!! }
            val measuredLayers = layers(actual)
            onArranged(actual.filter { it.id in measuredLayers }.maxByOrNull { measuredLayers.getValue(it.id) })
            log("FINAL layers=$measuredLayers")
            val ok = FovZones.orderVerified(plan,measuredLayers)
            val status = when {
                focusUnavailable -> "BOUNDS_VERIFIED · Z_ORDER_UNAVAILABLE"
                !ok -> "BOUNDS_VERIFIED · Z_ORDER_UNVERIFIED"
                captionMissing -> "BOUNDS_VERIFIED · 일부 상단바 미확인"
                else -> "BOUNDS_VERIFIED · 시야/상단바 육안 확인"
            }
            finish(if (topClipClamped) "$status · TOP_CLIP_CLAMPED" else status)
        }
    }
    private fun restoreOne(task: DexTasks.Task, target: DexTasks.Bounds, callback: (Boolean)->Unit) {
        call(DexTasks.resizeCommand(task.id,target)) { code, _ ->
            if (code != 0) { callback(false); return@call }
            later(300) { read { callback(same(it,task)?.bounds == target) } }
        }
    }
    private fun restoreNext(items: List<Pair<DexTasks.Task,DexTasks.Bounds>>, i: Int) {
        if (i == items.size) {
            finish(if (missingOriginals == 0) "RESTORE_BOUNDS_VERIFIED" else "RESTORE_MATCHED_ONLY · missing=$missingOriginals")
            return
        }
        val (task,target) = items[i]
        read { snap ->
            val current = same(snap,task)
            if (current == null) { finish("RESTORE_TASK_CHANGED"); return@read }
            if (current.bounds == target) {
                session.forget(task.id)
                restoreNext(items,i+1)
            } else {
                changed += task.id
                restoreOne(current,target) { ok ->
                    if (!ok) finish("RESTORE_PARTIAL")
                    else { session.forget(task.id); restoreNext(items,i+1) }
                }
            }
        }
    }
}
