package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class AnchorHoldResizeTest {
    private val w=DexTasks.Bounds(10,20,1930,1040)
    @Test fun boundedNonlinearAcceleration() {
        val p=AnchorHoldResize
        assertEquals(0.0,p.percent(399),0.0)
        val a=p.percent(700)-p.percent(400)
        val b=p.percent(1300)-p.percent(1000)
        val c=p.percent(2300)-p.percent(2000)
        assertTrue(a>0 && b>a && c>b)
        assertEquals(100.0,p.percent(30000),0.0)
    }
    @Test fun holdRetainsAnchorAndRatioAndFitsWorkArea() {
        val p=AnchorHoldResize
        for(a in AnchorPlacement.Anchor.entries.take(9))for(r in listOf(AnchorPlacement.Aspect.LANDSCAPE,AnchorPlacement.Aspect.PORTRAIT)) {
            val start=AnchorPlacement.Pixels(a,320,180,r)
            val result=p.target(w,start,AnchorQuickEditor.Axis.BOTH,1,1500)
            val b=AnchorPlacement.bounds(w,result)
            assertEquals(a,result.anchor)
            assertEquals(r.w*b.height,r.h*b.width)
            assertTrue(AnchorAutoPolicy.inside(b,w))
            if(a.x==2)assertEquals(w.right,b.right)
            if(a.y==2)assertEquals(w.bottom,b.bottom)
        }
    }
    @Test fun freeAxisAndLimits() {
        val start=AnchorPlacement.Pixels(AnchorPlacement.Anchor.RIGHT,480,400)
        val next=AnchorHoldResize.target(w,start,AnchorQuickEditor.Axis.HEIGHT,1,1300)
        assertEquals(480,next.width);assertTrue(next.height>400)
        val small=AnchorHoldResize.target(w,start,AnchorQuickEditor.Axis.BOTH,-1,30000)
        assertEquals(1,small.width);assertEquals(1,small.height)
    }
}
