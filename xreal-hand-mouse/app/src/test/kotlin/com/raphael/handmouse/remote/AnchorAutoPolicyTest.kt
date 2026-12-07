package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class AnchorAutoPolicyTest {
    private val work=DexTasks.Bounds(0,0,1920,1020)
    private val target=DexDisplayTuner.Target(9,42,"Aura",3,1,4)
    private val a=DexTasks.Task(1,9,"a/.A",DexTasks.Bounds(0,0,480,270),true)
    private val b=DexTasks.Task(2,9,"b/.B",DexTasks.Bounds(1440,300,1920,1020),true)
    private fun ws(vararg tasks:DexTasks.Task)=AnchorWorkspace(target,work,240,tasks.filter { it.visible },null,tasks.toList())
    private val slots=listOf(
        AnchorPlacement.Spec(AnchorPlacement.Anchor.TOP_LEFT,25,27,AnchorPlacement.Aspect.LANDSCAPE),
        AnchorPlacement.Spec(AnchorPlacement.Anchor.BOTTOM_RIGHT,25,70,AnchorPlacement.Aspect.PORTRAIT))
    @Test fun autoOnlyMovesNewTaskIntoUnoccupiedSlot() {
        val config=AnchorAutoPolicy.Config(AnchorAutoPolicy.Mode.SLOTS)
        val fresh=b.copy(bounds=DexTasks.Bounds(0,0,1920,1020))
        val action=AnchorAutoPolicy.newTask(ws(a,fresh),fresh,config,slots,null) as AnchorWorkspace.Action.Place
        assertEquals(AnchorPlacement.Aspect.PORTRAIT,action.spec.aspect)
        assertEquals(b.bounds,ws(a,fresh).plan(action)!!.moves.single().destination)
        assertEquals(listOf(2),ws(a,fresh).plan(action)!!.moves.map { it.task.id })
        assertNull(AnchorAutoPolicy.newTask(ws(a,fresh),fresh,config,listOf(slots[0],slots[0]),null))
        assertNull(AnchorAutoPolicy.newTask(ws(a,fresh),fresh,config,listOf(slots[0],null),null))
        assertNull(AnchorAutoPolicy.newTask(ws(a,fresh.copy(component=a.component)),fresh.copy(component=a.component),config,slots,null))
    }
    @Test fun lastPositionUsesExactRelativeRectangleAndAvoidsCollision() {
        val raw=DexTasks.Bounds(33,57,593,401)
        val relative=AnchorAutoPolicy.Relative.from(work,raw)!!
        assertEquals(raw,relative.bounds(work))
        assertEquals(relative,AnchorAutoPolicy.Relative.decode(relative.encode()))
        assertNull(AnchorAutoPolicy.Relative.decode("1,2,0,4"))
        val config=AnchorAutoPolicy.Config(AnchorAutoPolicy.Mode.LAST)
        assertNull(AnchorAutoPolicy.newTask(ws(a,b),b,config,slots,raw))
        assertEquals(b.bounds,(AnchorAutoPolicy.newTask(ws(a,b),b,config,slots,b.bounds) as AnchorWorkspace.Action.PlaceBounds).bounds)
    }
    @Test fun explicitArrangeUsesClosestSlotsAndRejectsAmbiguousLayout() {
        val w=ws(b,a)
        val plan=w.plan(AnchorWorkspace.Action.Arrange(slots))!!
        assertEquals(b.bounds,plan.moves.first().destination)
        assertEquals(a.bounds,plan.moves.last().destination)
        assertNull(w.plan(AnchorWorkspace.Action.Arrange(listOf(slots[0],slots[0]))))
        assertNull(ws(a,b,b.copy(id=3)).plan(AnchorWorkspace.Action.Arrange(slots)))
    }
    @Test fun initialCensusAndVisibilityChangeAreNotLaunches() {
        val tracker=AnchorAutoTracker()
        assertTrue(tracker.observe(ws(a,b.copy(visible=false))).candidates.isEmpty())
        assertTrue(tracker.observe(ws(a,b)).candidates.isEmpty())
        assertTrue(tracker.observe(ws(a,b)).candidates.isEmpty())
        tracker.observe(ws(a))
        assertTrue(tracker.observe(ws(a,b)).candidates.isEmpty())
        assertEquals(listOf(b),tracker.observe(ws(a,b)).candidates)
        tracker.consume(b,true)
        val after=tracker.observe(ws(a,b))
        assertTrue(after.candidates.isEmpty());assertFalse(b in after.stable)
        tracker.reset()
        assertTrue(tracker.observe(ws(a,b)).candidates.isEmpty())
    }
    @Test fun ambiguousLaunchIsConsumedAndDoesNotBecomeDelayedAutomaticMove() {
        val tracker=AnchorAutoTracker()
        val duplicate=b.copy(component=a.component)
        tracker.observe(ws(a))
        tracker.observe(ws(a,duplicate))
        val fresh=tracker.observe(ws(a,duplicate)).candidates.single()
        assertNull(AnchorAutoPolicy.newTask(ws(a,duplicate),fresh,AnchorAutoPolicy.Config(AnchorAutoPolicy.Mode.SLOTS),slots,null))
        tracker.consume(fresh,true)
        assertTrue(tracker.observe(ws(duplicate)).candidates.isEmpty())
        assertTrue(tracker.observe(ws(duplicate)).candidates.isEmpty())
    }
    @Test fun changedGeometryAndReusedIdDoNotTrigger() {
        val tracker=AnchorAutoTracker()
        tracker.observe(ws(a))
        tracker.observe(ws(a,b))
        val changed=ws(a,b).copy(target=target.copy(usbGeneration=4))
        assertTrue(tracker.observe(changed).candidates.isEmpty())
        val reused=b.copy(component="c/.C")
        tracker.observe(changed.copy(tasks=listOf(a,reused),observed=listOf(a,reused)))
        assertTrue(tracker.observe(changed.copy(tasks=listOf(a,reused),observed=listOf(a,reused))).candidates.isEmpty())
    }
    @Test fun groupedUndoPreservesOriginalAndUsesExactBounds() {
        val history=AnchorUndoHistory()
        val group=Any()
        val first=ws(a,b)
        val action=AnchorWorkspace.Action.PlaceBounds(1,DexTasks.Bounds(40,55,520,325))
        val after=ws(a.copy(bounds=action.bounds),b)
        history.record(first,after,first.plan(action)!!,action,group)
        val action2=action.copy(bounds=DexTasks.Bounds(60,75,540,345))
        val end=ws(a.copy(bounds=action2.bounds),b)
        history.record(after,end,after.plan(action2)!!,action2,group)
        val undo=history.undo(end,1)!!
        assertEquals(a.bounds,undo.bounds)
        history.record(end,first,end.plan(undo)!!,undo,null)
        assertNull(history.undo(first,1))
        history.record(first,after,first.plan(action)!!,action,null)
        assertNull(history.undo(after.copy(density=241),1))
    }
}
