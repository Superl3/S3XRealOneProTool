package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class FovZonesTest {
    private val work = DexTasks.Bounds(0,0,1920,1024)
    private val minimum = FovZones.Minimum(518,456)
    private fun tasks(n: Int) = (1..n).map { DexTasks.Task(it,9,"test.app$it/.Main",DexTasks.Bounds(600,20,1200,800),true) }

    @Test fun measuredDeviceMatrix180Cases() {
        var total = 0
        var feasible = 0
        for (mode in FovZones.Mode.values()) for (w in listOf(20,30,46,65))
            for (h in listOf(25,32,75)) for (n in 2..6) {
                total++
                val cfg = FovZones.Config(mode,w,h,60,true)
                val layout = FovZones.layout(work,cfg,n,minimum)
                val expected = w != 65 && n <= 4
                assertEquals(if (w == 65) 0 else 4,layout.capacity)
                assertEquals("mode=$mode w=$w h=$h n=$n",expected,layout.feasible)
                if (!expected) {
                    assertTrue(layout.failure().startsWith("INFEASIBLE_LAYOUT"))
                    assertTrue(layout.slots.isEmpty())
                    continue
                }
                feasible++
                val plan = FovZones.plan(work,cfg,tasks(n),minimum) { 60 }
                assertEquals(n,plan.size)
                val clear = FovZones.clearArea(work,cfg)
                assertTrue(plan.all { minimum.accepts(it.slot.content) && minimum.accepts(it.bounds) })
                assertTrue(plan.all { !FovZones.intersects(it.bounds,clear) })
                assertTrue(plan.all { it.bounds.left >= work.left && it.bounds.right <= work.right &&
                    it.bounds.top >= work.top && it.bounds.bottom <= work.bottom })
                assertTrue(plan.all { it.slot.landscape && it.slot.content.height == 512 })
                assertTrue(plan.groupBy { it.slot.column }.values.all { it.size <= 2 })
                assertEquals(n-2,plan.count { it.overlap == 60 })
                for (i in plan.indices) for (j in i+1 until plan.size)
                    assertFalse(FovZones.intersects(plan[i].slot.content,plan[j].slot.content))
            }
        assertEquals(180,total)
        assertEquals(81,feasible)
    }

    @Test fun fourWindowsEqualRowsAndMeasuredOverlap() {
        val cfg = FovZones.Config(centerWidth=30)
        val a = FovZones.plan(work,cfg,tasks(4),minimum) { 60 }
        assertEquals(listOf("L1","R1","L2","R2"),a.map { it.slot.cell })
        assertEquals(DexTasks.Bounds(0,0,672,512),a[0].bounds)
        assertEquals(DexTasks.Bounds(1248,0,1920,512),a[1].bounds)
        assertEquals(DexTasks.Bounds(0,452,672,1024),a[2].bounds)
        assertEquals(DexTasks.Bounds(1248,452,1920,1024),a[3].bounds)
        assertEquals(a,FovZones.plan(work,cfg,tasks(4).reversed(),minimum) { 60 })
        assertEquals(listOf(3,4,1,2),FovZones.focusOrder(a).map { it.task.id })
        assertTrue(FovZones.orderVerified(a,mapOf(1 to 4,2 to 3,3 to 2,4 to 1)))
        assertFalse(FovZones.orderVerified(a,mapOf(1 to 1,2 to 2,3 to 3,4 to 4)))
        assertFalse(FovZones.orderVerified(a,emptyMap()))
    }

    @Test fun twoLandscapeSlotsPreferredOverTallColumns() {
        val a = FovZones.plan(work,FovZones.Config(centerWidth=30),tasks(2),minimum) { 60 }
        assertEquals(listOf("L1","R1"),a.map { it.slot.cell })
        assertTrue(a.all { it.slot.content.width == 672 && it.slot.content.height == 512 && it.overlap == 0 })
        assertTrue(FovZones.focusOrder(a).isEmpty())
        val withoutCaption = FovZones.plan(work,FovZones.Config(),tasks(4),minimum) { 0 }
        assertTrue(withoutCaption.all { it.overlap == 0 })
    }

    @Test fun capacityChangesWithWorkAndCenterBands() {
        val large = DexTasks.Bounds(5,20,1925,2020)
        val cfg = FovZones.Config(FovZones.Mode.CENTER,46,25)
        val a = FovZones.layout(large,cfg,8,minimum)
        assertTrue(a.feasible)
        assertEquals(8,a.capacity)
        assertEquals(2,a.slots.count { it.column == 1 })
        assertEquals(6,FovZones.layout(large,cfg.copy(mode=FovZones.Mode.ALL_CENTER),6,minimum).capacity)
        assertEquals(2,FovZones.layout(work,FovZones.Config(),2,FovZones.Minimum(518,600)).capacity)
    }

    @Test fun independentCenterBandsFitSixWindowsAtTheMeasuredMinimum() {
        val config = FovZones.Config(centerTop=45, centerBottom=47)
        val layout = ManualZonePlan.layout(work, config, 6, minimum)
        assertEquals(listOf("L1","R1","L2","R2","C1","C3"),layout.slots.map { it.cell })
        assertEquals(listOf(512,512,512,512,460,481),layout.slots.map { it.content.height })
        val shorter = ManualZonePlan.layout(work, config.copy(centerBottom=40), 6, minimum)
        assertEquals(5,shorter.slots.size)
        assertEquals(layout.slots.take(5),shorter.slots)
    }

    @Test fun learnsOnlyAnchoredClampAndScalesDensity() {
        assertEquals(minimum,FovZones.Minimum.forDensity(240))
        assertEquals(FovZones.Minimum(259,228),FovZones.Minimum.forDensity(120))
        val before = DexTasks.Bounds(600,0,1200,900)
        val request = DexTasks.Bounds(0,0,518,512)
        val actual = DexTasks.Bounds(0,0,540,550)
        assertEquals(FovZones.Minimum(540,550),minimum.learnedFrom(request,actual,before,work))
        assertEquals(minimum,minimum.learnedFrom(request,actual.copy(left=1),before,work))
        assertEquals(minimum,minimum.learnedFrom(request,work,before,work))
        assertEquals(minimum,minimum.learnedFrom(request,before,before,work))
    }

    @Test fun restoreAndCaptionCacheStaySessionLocal() {
        val session = FovZoneSession()
        val task = tasks(1).single()
        session.remember(task)
        val moved = task.copy(bounds=DexTasks.Bounds(0,0,518,512))
        session.remember(moved)
        assertEquals(task.bounds,session.entries().single().bounds)
        session.rememberCaption(task,60)
        assertEquals(60,session.caption(moved))
        assertNull(session.caption(task.copy(displayId=3)))
        assertNull(session.caption(task.copy(component="other/.Main")))
        session.retainTasks(emptyList())
        assertNull(session.caption(task))
        session.clear()
        assertTrue(session.entries().isEmpty())
    }

    @Test fun maximizeUsesWorkAndRestoresOriginalZone() {
        val full = DexTasks.Bounds(0,0,1920,1080)
        val zone = DexTasks.Bounds(0,452,672,1024)
        assertEquals(work,DexTasks.toggleWorkBounds(zone,full,work,null))
        assertEquals(zone,DexTasks.toggleWorkBounds(work,full,work,zone))
        assertEquals(zone,DexTasks.toggleWorkBounds(full,full,work,zone))
        val fallback = DexTasks.toggleWorkBounds(work,full,work,null)
        assertTrue(fallback.bottom <= work.bottom)
        assertFalse(DexTasks.isMaximized(fallback,full,work))
    }
}
