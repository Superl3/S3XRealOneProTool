package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class FovZonesTest {
    private val work = DexTasks.Bounds(0,0,1920,1024)
    private fun tasks(n: Int) = (1..n).map { DexTasks.Task(it,9,"test.app$it/.Main",DexTasks.Bounds(10,20,500,600),true) }

    @Test fun allPresetsNeverInvadeReservedArea() {
        for (mode in FovZones.Mode.values()) for (w in 20..65 step 5) for (h in 25..75 step 5) {
            val config = FovZones.Config(mode,w,h,60,true)
            for (n in 1..config.capacity) {
                val p = FovZones.plan(work,config,tasks(n)) { 60 }
                val clear = FovZones.clearArea(work,config)
                assertEquals(n,p.size)
                assertTrue(p.none { FovZones.intersects(it.bounds,clear) })
                assertTrue(p.all { it.bounds.top >= work.top && it.bounds.bottom <= work.bottom })
            }
        }
    }
    @Test fun stableAcrossFocusAndInputOrder() {
        val config = FovZones.Config()
        val a = FovZones.plan(work,config,tasks(6)) { 60 }
        val b = FovZones.plan(work,config,tasks(6).reversed()) { 60 }
        assertEquals(a,b)
        assertEquals(listOf("L1","R1","L2","R2","L3","R3"),a.map { it.slot.cell })
        assertEquals(listOf(5,6,3,4,1,2),FovZones.focusOrder(a).map { it.task.id })
        assertTrue(FovZones.orderVerified(a,mapOf(1 to 6,2 to 5,3 to 4,4 to 3,5 to 2,6 to 1)))
        assertFalse(FovZones.orderVerified(a,mapOf(1 to 1,2 to 2,3 to 3,4 to 4,5 to 5,6 to 6)))
        assertFalse(FovZones.orderVerified(a,emptyMap()))
    }
    @Test fun fewWindowsMergeAndOverlapRequiresCaption() {
        val config = FovZones.Config()
        val two = FovZones.plan(work,config,tasks(2)) { 60 }
        assertTrue(two.all { it.bounds.top == work.top && it.bounds.bottom == work.bottom && it.overlap == 0 })
        val six = FovZones.plan(work,config,tasks(6)) { 0 }
        assertTrue(six.all { it.overlap == 0 })
        assertTrue(FovZones.focusOrder(six).isEmpty())
    }
    @Test fun sessionKeepsOriginalBoundsAcrossReapply() {
        val session = FovZoneSession()
        val task = tasks(1).single()
        session.remember(task)
        session.remember(task.copy(bounds=DexTasks.Bounds(0,0,200,300)))
        assertEquals(task.bounds,session.entries().single().bounds)
        session.clear()
        assertTrue(session.entries().isEmpty())
    }
    @Test fun captionCacheIsBoundToCurrentTaskAndDisplay() {
        val session = FovZoneSession()
        val task = tasks(1).single()
        session.rememberCaption(task,60)
        assertEquals(60,session.caption(task.copy(bounds=DexTasks.Bounds(0,0,250,400))))
        assertNull(session.caption(task.copy(displayId=3)))
        assertNull(session.caption(task.copy(component="other/.Main")))
        session.retainTasks(emptyList())
        assertNull(session.caption(task))
    }
    @Test fun defaultAndOffsetWorkArea() {
        val cfg = FovZones.Config()
        assertEquals(FovZones.Mode.ALL_CENTER,cfg.mode)
        val area = DexTasks.Bounds(5,20,1925,1044)
        val clear = FovZones.clearArea(area,cfg)
        assertEquals(883,clear.width)
        assertEquals(area.top,clear.top)
        assertEquals(area.bottom,clear.bottom)
    }
}
