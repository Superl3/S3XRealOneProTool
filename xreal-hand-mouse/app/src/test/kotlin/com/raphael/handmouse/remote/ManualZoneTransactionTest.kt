package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class ManualZoneTransactionTest {
    private val a=DexTasks.Task(1,2,"app.a/.A",DexTasks.Bounds(0,0,500,500),true)
    private val b=DexTasks.Task(2,2,"app.b/.B",DexTasks.Bounds(1000,0,1500,500),true)
    private val plan=ManualZonePlan.Plan(listOf(ManualZonePlan.Move(b,a.bounds),ManualZonePlan.Move(a,b.bounds)),"SWAP")
    private var reads = 0
    private fun execute(failSource:Boolean=false,changed:Boolean=false): Pair<String,Map<Int,DexTasks.Task>> {
        val state=linkedMapOf(a.id to a,b.id to b)
        if(changed) state[a.id]=a.copy(bounds=a.bounds.copy(right=510))
        var outcome=""
        val runner=ManualZoneTransaction(2,"own",listOf(a,b),plan,FovZoneSession(),
            command={ args,cb ->
                val cmd=args.last()
                if(cmd=="am stack list") {
                    reads++
                    val dump="RootTask id=1 displayId=2\n"+state.values.joinToString("\n") {
                        val x=it.bounds
                        "taskId="+it.id+": "+it.component+" bounds=["+x.left+","+x.top+"]["+x.right+","+x.bottom+"] visible=true"
                    }
                    cb(0,dump)
                } else {
                    val p=cmd.split(" ")
                    val id=p[3].toInt()
                    if(id==a.id && failSource) cb(1,"rejected")
                    else {
                        val rect=DexTasks.Bounds(p[4].toInt(),p[5].toInt(),p[6].toInt(),p[7].toInt())
                        state[id]=state.getValue(id).copy(bounds=rect)
                        cb(0,"")
                    }
                }
            },live={true},later={delay,run -> if(delay<10_000) run()},log={},
            complete={status,_->outcome=status})
        runner.run()
        return outcome to state
    }
    @Test fun swapRequiresBothReadbacks() {
        val (status,state)=execute()
        assertTrue(status.endsWith("BOUNDS_VERIFIED"))
        assertEquals(b.bounds,state[1]?.bounds)
        assertEquals(a.bounds,state[2]?.bounds)
        assertEquals(3, reads)
    }
    @Test fun secondFailureRestoresFirstWindow() {
        val (status,state)=execute(failSource=true)
        assertTrue(status.endsWith("ROLLED_BACK"))
        assertEquals(a.bounds,state[1]?.bounds)
        assertEquals(b.bounds,state[2]?.bounds)
    }
    @Test fun returnsActualVerifiedBoundsAndRejectsDuplicateTaskSet() {
        val requested=DexTasks.Bounds(10,0,510,500)
        val observed=requested.copy(right=514)
        var current=a
        var read=0
        var verified:List<DexTasks.Task>?=null
        var result=""
        val runner=ManualZoneTransaction(2,"own",listOf(a,b),
            ManualZonePlan.Plan(listOf(ManualZonePlan.Move(a,requested)),"ANCHOR"),FovZoneSession(),
            command={ args,cb ->
                if(args.last()=="am stack list") {
                    read++
                    cb(0,"RootTask id=1 displayId=2\n"+listOf(current,b).joinToString("\n") {
                        val x=it.bounds
                        "taskId=${it.id}: ${it.component} bounds=[${x.left},${x.top}][${x.right},${x.bottom}] visible=true"
                    })
                } else { current=a.copy(bounds=observed); cb(0,"") }
            },live={true},later={delay,run -> if(delay<10_000) run()},log={},
            onVerified={verified=it},complete={status,_->result=status})
        runner.run()
        assertEquals(2,read)
        assertTrue(result.endsWith("BOUNDS_VERIFIED"))
        assertEquals(observed,verified!!.single { it.id==a.id }.bounds)
        var writes=0
        ManualZoneTransaction(2,"own",listOf(a,b),plan,FovZoneSession(),
            command={args,cb ->
                if(args.last()=="am stack list") {
                    val line="taskId=1: app.a/.A bounds=[0,0][500,500] visible=true"
                    cb(0,"RootTask id=1 displayId=2\n$line\n$line")
                } else { writes++; cb(0,"") }
            },live={true},later={_,_->},log={},complete={status,_->result=status}).run()
        assertEquals(0,writes)
        assertTrue(result.startsWith("WINDOWS_CHANGED"))
    }
    @Test fun autoPreflightSeesHiddenTasksAndCanRejectBeforeAnyWrite() {
        var writes=0
        var result=""
        var sawHidden=false
        val dump="RootTask id=1 displayId=2\n"+
            "taskId=1: app.a/.A bounds=[0,0][500,500] visible=true\n"+
            "taskId=2: app.b/.B bounds=[1000,0][1500,500] visible=true\n"+
            "taskId=3: app.a/.A bounds=[0,0][500,500] visible=false"
        ManualZoneTransaction(2,"own",listOf(a,b),plan,FovZoneSession(),
            command={args,cb -> if(args.last()=="am stack list")cb(0,dump) else {writes++;cb(0,"")} },
            live={true},later={_,_->},log={},
            preflight={ snapshot -> sawHidden=snapshot.tasks.any { !it.visible }; !sawHidden },
            complete={status,_->result=status}).run()
        assertTrue(sawHidden)
        assertEquals(0,writes)
        assertTrue(result.startsWith("WINDOWS_CHANGED"))
    }
    @Test fun rejectedDispatchNeverReadsOrRestoresExternalBoundsAsOwnWrite() {
        var reads=0
        var writes=0
        var result=""
        val dump="RootTask id=1 displayId=2\n"+
            "taskId=1: app.a/.A bounds=[0,0][500,500] visible=true\n"+
            "taskId=2: app.b/.B bounds=[1000,0][1500,500] visible=true"
        ManualZoneTransaction(2,"own",listOf(a,b),plan,FovZoneSession(),
            command={args,cb ->
                if(args.last()=="am stack list"){reads++;cb(0,dump)}
                else {writes++;cb(RemoteShellBridge.COMMAND_NOT_RUN,"expired")}
            },live={true},later={_,_->},log={},complete={status,_->result=status}).run()
        assertEquals(1,reads);assertEquals(1,writes)
        assertTrue(result.startsWith("COMMAND_NOT_RUN"))
    }
    @Test fun changedSnapshotDoesNotMoveAnyWindow() {
        val (status,state)=execute(changed=true)
        assertTrue(status.startsWith("WINDOWS_CHANGED"))
        assertEquals(510,state[1]?.bounds?.right)
        assertEquals(b.bounds,state[2]?.bounds)
    }
}
