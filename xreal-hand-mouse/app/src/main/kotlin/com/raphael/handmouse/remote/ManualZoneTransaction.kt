package com.raphael.handmouse.remote

/** Main-thread, explicit two-window transaction with identity/geometry readback.
 * Unknown writes are not repeated. Best-effort rollback only touches a verified same task
 * still at the bounds we observed after our own command. Original session bounds remain available. */
internal class ManualZoneTransaction(
    private val displayId: Int,
    private val ownPackage: String,
    initial: List<DexTasks.Task>,
    private val plan: ManualZonePlan.Plan,
    private val session: FovZoneSession,
    private val command: (Array<String>,(Int,String)->Unit)->Unit,
    private val live: ()->Boolean,
    private val later: (Long,()->Unit)->Unit,
    private val log: (String)->Unit,
    private val onVerified: (List<DexTasks.Task>)->Unit = {},
    private val preflight: (DexTasks.Snapshot)->Boolean = { true },
    private val onRead: (DexTasks.Snapshot)->Unit = {},
    private val complete: (String,Set<Int>)->Unit,
) {
    private val expected = initial.associateBy { it.id }.toMutableMap()
    private val observed = linkedMapOf<Int,Pair<DexTasks.Task,DexTasks.Bounds>>()
    private val attempted = linkedSetOf<Int>()
    private var done = false
    private var token = 0
    private fun finish(status: String) {
        if(done) return
        done = true
        log("ZONE $status attempted=$attempted")
        complete(status,attempted.toSet())
    }
    private fun call(args: Array<String>, block: (Int,String)->Unit) {
        if(done) return
        if(!live()) { finish("CANCELLED · check window positions"); return }
        val id=++token
        later(10_000) { if(!done && token==id) finish("TIMEOUT · use Restore if needed") }
        try {
            command(args) { code,out ->
                if(!done && token==id) {
                    token++
                    if(!live()) finish("CANCELLED · check window positions")
                    else try { block(code,out) } catch(e: Exception) {
                        log("ZONE callback failure: "+e.javaClass.simpleName)
                        finish("ERROR · use Restore if needed")
                    }
                }
            }
        } catch(e: Exception) { finish("COMMAND_ERROR · use Restore if needed") }
    }
    private fun read(initial:Boolean=false,block: (List<DexTasks.Task>?)->Unit) {
        call(DexTasks.LIST_COMMAND) { code,out ->
            val snapshot=DexTasks.snapshot(out)
            val valid=code==0 && snapshot.completeFor(displayId)
            if(valid) onRead(snapshot)
            block(if(valid && (!initial || preflight(snapshot)))
                ManualZonePlan.apps(snapshot,displayId,ownPackage) else null)
        }
    }
    private fun same(tasks: List<DexTasks.Task>?, task: DexTasks.Task): DexTasks.Task? =
        tasks?.singleOrNull { it.id==task.id && it.component==task.component && it.displayId==task.displayId }
    private fun consistent(tasks: List<DexTasks.Task>?) =
        tasks!=null && tasks.size==expected.size && tasks.distinctBy { it.id }.size==tasks.size &&
            tasks.all { expected[it.id]==it }

    fun run() {
        read(initial=true) { tasks ->
            if (consistent(tasks)) next(0) else rollback("WINDOWS_CHANGED")
        }
    }

    // Each verified readback is also the preflight snapshot for the following move.
    private fun next(index: Int) {
        if(index==plan.moves.size) {
            onVerified(expected.values.sortedBy { it.id })
            finish(plan.reason+" · BOUNDS_VERIFIED"); return
        }
        val move=plan.moves[index]
        val before=expected[move.task.id]
        if(before==null || before!=move.task) { rollback("TASK_CHANGED"); return }
        if(before.bounds==move.destination) { next(index+1); return }
        session.remember(before)
        attempted += before.id
        log("ZONE task="+before.id+" "+before.bounds+" -> "+move.destination)
        call(DexTasks.resizeCommand(before.id,move.destination)) { code,_ ->
            // A rejected pre-dispatch lease proves this write did not run. Do not attribute
            // a later externally moved rectangle to this transaction and roll it back.
            if(code==RemoteShellBridge.COMMAND_NOT_RUN) {
                rollback("COMMAND_NOT_RUN")
                return@call
            }
            fun verify(attempt: Int) {
                read { after ->
                    val actual=same(after,before)
                    if(actual==null) { rollback("READBACK_UNKNOWN · task="+before.id, unknown=true); return@read }
                    if(actual.bounds==before.bounds && attempt < 2 && code==0) {
                        later(if (attempt == 0) 120 else 530) { verify(attempt+1) }
                        return@read
                    }
                    if(actual.bounds!=before.bounds) observed[before.id]=before to actual.bounds
                    if(code==0 && DexTasks.near(actual.bounds,move.destination)) {
                        expected[before.id]=actual
                        if(!consistent(after)) rollback("OTHER_WINDOW_CHANGED")
                        else next(index+1)
                    } else rollback("RESIZE_REJECTED_OR_CLAMPED · task="+before.id)
                }
            }
            verify(0)
        }
    }
    private fun rollback(reason: String, unknown: Boolean=false) {
        val entries=observed.values.toList().asReversed()
        fun restore(index: Int, failed: Boolean) {
            if(index==entries.size) {
                finish(reason+if(failed || unknown) " · PARTIAL/UNKNOWN · use Restore if needed" else " · ROLLED_BACK")
                return
            }
            val (original,at)=entries[index]
            read { tasks ->
                val current=same(tasks,original)
                if(current==null || current.bounds!=at) { restore(index+1,true); return@read }
                call(DexTasks.resizeCommand(original.id,original.bounds)) { code,_ ->
                    later(300) {
                        read { report ->
                            val ok=code==0 && same(report,original)?.bounds==original.bounds
                            restore(index+1,failed || !ok)
                        }
                    }
                }
            }
        }
        restore(0,false)
    }
}
