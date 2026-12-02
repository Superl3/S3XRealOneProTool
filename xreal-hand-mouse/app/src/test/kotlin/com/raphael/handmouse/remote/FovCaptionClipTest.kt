package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class FovCaptionClipTest {
    private val work = DexTasks.Bounds(0,0,1920,1024)
    private val tasks = (1..4).map { DexTasks.Task(it,22,"app$it/.Main",DexTasks.Bounds(0,0,672,512),true) }
    @Test fun measuredTopClipPreservesBottomAndExistingOverlap() {
        val cfg=FovZones.Config(centerWidth=30,clipTopCaption=true)
        val p=FovZones.plan(work,cfg,tasks,topCaption={60}) {60}
        assertEquals(DexTasks.Bounds(0,-60,672,512),p[0].bounds)
        assertEquals(DexTasks.Bounds(1248,-60,1920,512),p[1].bounds)
        assertEquals(DexTasks.Bounds(0,452,672,1024),p[2].bounds)
        assertEquals(60,p[0].topClip)
        assertEquals(60,p[2].overlap)
        assertEquals(listOf(3,4,1,2),FovZones.focusOrder(p).map { it.task.id })
        assertTrue(p.none { FovZones.intersects(it.bounds,FovZones.clearArea(work,cfg)) })
    }
    @Test fun noGuessForOffscreenAndNoTopSystemInsetIntrusion() {
        val cfg=FovZones.Config(centerWidth=30,manualOverlap=true,clipTopCaption=true)
        assertTrue(FovZones.plan(work,cfg,tasks) {60}.all { it.topClip==0 })
        assertTrue(FovZones.plan(work.copy(top=30),cfg,tasks,topCaption={60}) {60}.all { it.topClip==0 })
    }
}
