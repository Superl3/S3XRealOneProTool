package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class AnchorPlacementTest {
    private val work=DexTasks.Bounds(100,50,2020,1070)
    @Test fun allNineAnchorsFitWithoutTiling() {
        for(a in AnchorPlacement.Anchor.entries.take(9)) {
            val b=AnchorPlacement.bounds(work,AnchorPlacement.Spec(a,50,50,false))
            assertEquals(960,b.width); assertEquals(510,b.height)
            assertEquals(work.left+960*a.x/2,b.left)
            assertEquals(work.top+510*a.y/2,b.top)
        }
    }
    @Test fun aspectFitsBothDimensionsAndFullIsIndependent() {
        val a=AnchorPlacement.Anchor.FULL
        assertEquals(work,AnchorPlacement.bounds(work,AnchorPlacement.Spec(a,1,1,false)))
        assertEquals(work,AnchorPlacement.bounds(work,AnchorPlacement.Spec(a,1,1,true)))
        val b=AnchorPlacement.bounds(work,AnchorPlacement.Spec(AnchorPlacement.Anchor.CENTER,100,100,true))
        assertEquals(16*b.height,9*b.width)
        assertTrue(b.width<=work.width && b.height<=work.height)
        val tiny=AnchorPlacement.bounds(work,AnchorPlacement.Spec(AnchorPlacement.Anchor.TOP_LEFT,1,1,false))
        assertTrue(tiny.width>0 && tiny.height>0)
    }
    @Test fun ultrawideAndIndependentHeight() {
        val w=DexTasks.Bounds(0,0,3840,1080)
        val b=AnchorPlacement.bounds(w,AnchorPlacement.Spec(AnchorPlacement.Anchor.RIGHT,60,80,true))
        assertEquals(3840,b.right); assertEquals(16*b.height,9*b.width)
        assertTrue(b.width<=2304 && b.height<=864)
    }
}
