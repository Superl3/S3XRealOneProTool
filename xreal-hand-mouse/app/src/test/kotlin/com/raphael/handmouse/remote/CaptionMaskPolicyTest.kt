package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class CaptionMaskPolicyTest {
    private val full=DexTasks.Bounds(0,0,1920,1080)
    private fun task(id:Int,b:DexTasks.Bounds)=DexTasks.Task(id,22,"app$id/.Main",b,true)
    private fun frame(t:DexTasks.Task)=SystemCursorQuery.Frame(22,t.bounds.left,t.bounds.top,t.bounds.right,t.bounds.top+60)
    @Test fun onlyExposedCaptionIsMasked() {
        val top=task(1,DexTasks.Bounds(0,0,672,512))
        val bottom=task(2,DexTasks.Bounds(0,452,672,1024))
        val tasks=listOf(top,bottom)
        val frames=tasks.map(::frame)
        assertEquals(listOf(DexTasks.Bounds(0,0,672,60)),CaptionMaskPolicy.regions(full,tasks,frames,mapOf(1 to 2,2 to 1),emptyList()))
        assertEquals(listOf(DexTasks.Bounds(0,0,672,60),DexTasks.Bounds(0,452,672,512)),
            CaptionMaskPolicy.regions(full,tasks,frames,mapOf(1 to 1,2 to 2),emptyList()))
        assertTrue(CaptionMaskPolicy.regions(full,tasks,frames,mapOf(1 to 2),emptyList()).isEmpty())
    }
    @Test fun offscreenAndSystemOcclusionAndAmbiguity() {
        val top=task(1,DexTasks.Bounds(0,-60,672,512))
        val bottom=task(2,DexTasks.Bounds(0,452,672,1024))
        val tasks=listOf(top,bottom)
        val layers=mapOf(1 to 2,2 to 1)
        assertTrue(CaptionMaskPolicy.regions(full,tasks,tasks.map(::frame),layers,emptyList()).isEmpty())
        val one=task(3,DexTasks.Bounds(0,0,672,512))
        assertEquals(listOf(DexTasks.Bounds(100,0,672,60)),
            CaptionMaskPolicy.regions(full,listOf(one),listOf(frame(one)),mapOf(3 to 1),listOf(DexTasks.Bounds(0,0,100,100))))
        assertTrue(CaptionMaskPolicy.regions(full,listOf(one),listOf(frame(one),frame(one)),mapOf(3 to 1),emptyList()).isEmpty())
    }
    @Test fun strictHostAndDisplayFilter() {
        val text="name=Embedded{View root of ReusableWindowDecorViewHost#32}, displayId=22, frame=[0,0][672,60]\n"+
            "name=CaptionWindow, displayId=22, frame=[0,0][672,60]\n"+
            "name=View root of ReusableWindowDecorViewHost, displayId=0, frame=[0,0][672,60]\n"+
            "name=View root of ReusableWindowDecorViewHost, displayId=22, inputConfig=NOT_VISIBLE, frame=[0,0][672,60]"
        assertEquals(1,CaptionMaskPolicy.frames(text,22).size)
    }
}
