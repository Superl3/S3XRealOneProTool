package com.raphael.handmouse.remote

import com.raphael.handmouse.remote.AnchorPlacement.Anchor
import com.raphael.handmouse.remote.AnchorPlacement.Aspect
import com.raphael.handmouse.remote.AnchorPlacement.Pixels
import org.junit.Assert.*
import org.junit.Test

class AnchorQuickEditorTest {
    private val work=DexTasks.Bounds(100,50,2020,1070)
    @Test fun growthPreservesEachAnchorInBothAxes() {
        for(a in Anchor.entries.take(9)) {
            for(r in Aspect.entries) {
                val p=Pixels(a,480,480,r)
                val before=AnchorPlacement.bounds(work,p)
                val next=AnchorQuickEditor.resize(work,p,AnchorQuickEditor.Axis.BOTH,1)
                val after=AnchorPlacement.bounds(work,next)
                assertTrue(after.width>=before.width && after.height>=before.height)
                assertEquals(a,next.anchor)
                fun check(lo:Int,hi:Int,oldLo:Int,oldHi:Int,k:Int) {
                    when(k) {
                        0 -> assertEquals(oldLo,lo)
                        2 -> assertEquals(oldHi,hi)
                        else -> assertTrue(kotlin.math.abs(oldLo+oldHi-lo-hi)<=1)
                    }
                }
                check(after.left,after.right,before.left,before.right,a.x)
                check(after.top,after.bottom,before.top,before.bottom,a.y)
                if(r!=Aspect.FREE) assertEquals(r.w*after.height,r.h*after.width)
            }
        }
    }
    @Test fun portraitFitAndLegacyMigration() {
        val b=AnchorPlacement.bounds(work,AnchorPlacement.Spec(Anchor.BOTTOM_RIGHT,100,100,Aspect.PORTRAIT))
        assertEquals(9*b.height,16*b.width)
        assertEquals(work.right,b.right); assertEquals(work.bottom,b.bottom)
        assertEquals(Aspect.LANDSCAPE,Aspect.stored(null,true))
        assertEquals(Aspect.FREE,Aspect.stored(null,false))
        assertEquals(Aspect.PORTRAIT,Aspect.stored("PORTRAIT",true))
    }
    @Test fun movePreservesExactPixelSizeAndFreeResizeIsIndependent() {
        val actual=DexTasks.Bounds(111,80,776,613)
        val from=AnchorPlacement.fromBounds(work,actual)!!
        val moved=AnchorQuickEditor.move(work,from,Anchor.BOTTOM_RIGHT)
        val b=AnchorPlacement.bounds(work,moved)
        assertEquals(actual.width,b.width); assertEquals(actual.height,b.height)
        val resized=AnchorQuickEditor.resize(work,moved,AnchorQuickEditor.Axis.WIDTH,-1)
        assertEquals(moved.height,resized.height)
        assertEquals(work.right,AnchorPlacement.bounds(work,resized).right)
        assertNull(AnchorPlacement.fromBounds(work,actual.copy(left=0)))
    }
    @Test fun rememberedAnchorRequiresSameVerifiedTaskAndScope() {
        val target=DexDisplayTuner.Target(9,42,"Aura",3,1,4)
        val intent=Pixels(Anchor.RIGHT,600,600,Aspect.PORTRAIT)
        val task=DexTasks.Task(1,9,"a/.A",AnchorPlacement.bounds(work,intent),true)
        val w=AnchorWorkspace(target,work,240,listOf(task),1)
        val memory=AnchorQuickMemory()
        memory.remember(w,1,intent)
        assertEquals(Aspect.PORTRAIT,memory.resolve(w,1)?.aspect)
        val changed=w.copy(tasks=listOf(task.copy(bounds=task.bounds.copy(left=task.bounds.left+10))))
        assertEquals(Aspect.FREE,memory.resolve(changed,1)?.aspect)
        memory.remember(w,1,intent)
        assertEquals(Aspect.FREE,memory.resolve(w.copy(target=target.copy(usbGeneration=4)),1)?.aspect)
    }
    @Test fun ratioSwitchPreservesHorizontalCoverageNotPreviousHeight() {
        for(a in Anchor.entries.take(9)) {
            val landscape=Pixels(a,480,270,Aspect.LANDSCAPE)
            val before=AnchorPlacement.bounds(work,landscape)
            val portrait=AnchorQuickEditor.aspect(landscape,Aspect.PORTRAIT)
            val after=AnchorPlacement.bounds(work,portrait)
            assertEquals(477,after.width)
            assertEquals(848,after.height)
            assertTrue(kotlin.math.abs(before.width-after.width)<16)
            assertEquals(work.left+(work.width-after.width)*a.x/2,after.left)
            assertEquals(work.top+(work.height-after.height)*a.y/2,after.top)
            val wide=AnchorQuickEditor.aspect(Pixels(a,after.width,after.height,Aspect.PORTRAIT),Aspect.LANDSCAPE)
            assertTrue(kotlin.math.abs(AnchorPlacement.bounds(work,wide).width-after.width)<16)
        }
    }
    @Test fun portraitOnlyClampsAtRealWorkAreaAndSharesWidthStep() {
        val a=Anchor.BOTTOM_RIGHT
        val huge=Pixels(a,1800,100,Aspect.LANDSCAPE)
        val fit=AnchorPlacement.bounds(work,AnchorQuickEditor.aspect(huge,Aspect.PORTRAIT))
        assertEquals(567,fit.width); assertEquals(1008,fit.height)
        assertEquals(work.right,fit.right); assertEquals(work.bottom,fit.bottom)
        val landscape=Pixels(a,320,180,Aspect.LANDSCAPE)
        val portrait=Pixels(a,324,576,Aspect.PORTRAIT)
        for(step in listOf(1,5)) {
            val l=AnchorQuickEditor.resize(work,landscape,AnchorQuickEditor.Axis.BOTH,1,step)
            val r=AnchorQuickEditor.resize(work,portrait,AnchorQuickEditor.Axis.BOTH,1,step)
            val desired=work.width*step/100
            assertTrue(kotlin.math.abs(l.width-landscape.width-desired)<=8)
            assertTrue(kotlin.math.abs(r.width-portrait.width-desired)<=5)
            assertEquals(a,l.anchor); assertEquals(a,r.anchor)
        }
        val max=Pixels(a,fit.width,fit.height,Aspect.PORTRAIT)
        assertEquals(max,AnchorQuickEditor.resize(work,max,AnchorQuickEditor.Axis.BOTH,1))
        val shrunk=AnchorQuickEditor.resize(work,max,AnchorQuickEditor.Axis.BOTH,-1)
        assertTrue(shrunk.width<max.width)
    }
    @Test fun preciseStepAndPortablePortraitPreset() {
        val p=Pixels(Anchor.RIGHT,500,600,Aspect.FREE)
        val fine=AnchorQuickEditor.resize(work,p,AnchorQuickEditor.Axis.WIDTH,1,1)
        val coarse=AnchorQuickEditor.resize(work,p,AnchorQuickEditor.Axis.WIDTH,1,5)
        assertEquals(19,fine.width-p.width)
        assertEquals(96,coarse.width-p.width)
        assertEquals(work.right,AnchorPlacement.bounds(work,fine).right)
        assertEquals(p.height,fine.height)
        val portrait=AnchorQuickEditor.toPreset(work,p.copy(aspect=Aspect.PORTRAIT))
        assertEquals(Anchor.RIGHT,portrait.anchor)
        assertEquals(Aspect.PORTRAIT,portrait.aspect)
        assertEquals(26,portrait.widthPercent)
        assertEquals(59,portrait.heightPercent)
    }
    @Test fun fullAndExplicitReturnToAnchor() {
        val full=Pixels(Anchor.FULL,work.width,work.height)
        val moved=AnchorQuickEditor.move(work,full,Anchor.TOP_LEFT)
        assertEquals(Anchor.TOP_LEFT,moved.anchor)
        assertTrue(moved.width<work.width && moved.height<work.height)
        assertEquals(work,AnchorPlacement.bounds(work,AnchorQuickEditor.move(work,moved,Anchor.FULL)))
    }
}
