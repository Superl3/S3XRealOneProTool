package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class AnchorWorkspaceTest {
    private val work=DexTasks.Bounds(0,0,1920,1024)
    private val target=DexDisplayTuner.Target(9,42,"Aura",3,1,4)
    private val a=DexTasks.Task(1,9,"a/.A",DexTasks.Bounds(0,0,700,600),true)
    private val b=DexTasks.Task(2,9,"b/.B",DexTasks.Bounds(1000,100,1700,700),true)
    private val snapshot=AnchorWorkspace(target,work,240,listOf(a,b),1)
    @Test fun explicitSelectionNeverMovesOtherTask() {
        val p=snapshot.plan(AnchorWorkspace.Action.Place(2,AnchorPlacement.Spec(AnchorPlacement.Anchor.LEFT,50,50,false)))!!
        assertEquals(1,p.moves.size)
        assertEquals(b,p.moves.single().task)
        assertEquals(DexTasks.Bounds(0,256,960,768),p.moves.single().destination)
    }
    @Test fun swapUsesExactReadbackBoundsOnlyForTwoTasks() {
        val p=snapshot.plan(AnchorWorkspace.Action.Swap)!!
        assertEquals(listOf(b.bounds,a.bounds),p.moves.map { it.destination })
        assertNull(snapshot.copy(tasks=listOf(a,b,b.copy(id=3))).plan(AnchorWorkspace.Action.Swap))
        assertNull(snapshot.copy(tasks=listOf(a,b.copy(bounds=a.bounds))).plan(AnchorWorkspace.Action.Swap))
        assertNull(snapshot.copy(tasks=listOf(a,b.copy(bounds=b.bounds.copy(right=2000)))).plan(AnchorWorkspace.Action.Swap))
    }
    @Test fun rejectsStaleOrAmbiguousTaskIdentity() {
        val action=AnchorWorkspace.Action.Place(2,AnchorQuickPolicy.defaultSpec)
        assertNull(snapshot.copy(tasks=listOf(a)).plan(action))
        assertNull(snapshot.copy(tasks=listOf(a,b,b)).plan(action))
        assertNull(snapshot.copy(tasks=listOf(a,b.copy(displayId=10))).plan(action))
        assertNull(snapshot.copy(tasks=listOf(a,b.copy(visible=false))).plan(action))
    }
    @Test fun clickStepsAndModePresetKeysAreIndependent() {
        assertEquals(1,AnchorQuickPolicy.step(2,-5))
        assertEquals(100,AnchorQuickPolicy.step(98,5))
        assertEquals(37,AnchorQuickPolicy.step(36,1))
        val keys=AnchorQuickPolicy.Profile.entries.flatMap { p -> (0..1).map { AnchorQuickPolicy.key(p,it) } }
        assertEquals(6,keys.distinct().size)
        assertEquals(3,AnchorQuickPolicy.Profile.entries.map { AnchorQuickPolicy.dpiKey(it) }.distinct().size)
        assertEquals(DexDisplayOverrides.Preset.DPI_180,AnchorQuickPolicy.dpiPreset("DPI_180"))
        assertNull(AnchorQuickPolicy.dpiPreset("RESET_SIZE"))
        assertNull(AnchorQuickPolicy.dpiPreset(null))
    }
}
