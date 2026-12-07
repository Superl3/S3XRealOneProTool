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
    @Test fun ultrawideLockedWidthIgnoresOldHeightButLegacyPresetRetainsIt() {
        val w=DexTasks.Bounds(0,0,3840,1080)
        val spec=AnchorPlacement.Spec(AnchorPlacement.Anchor.RIGHT,60,80,true)
        val b=AnchorPlacement.bounds(w,spec)
        assertEquals(3840,b.right); assertEquals(16*b.height,9*b.width)
        assertEquals(1920,b.width); assertEquals(1080,b.height)
        val old=AnchorPlacement.bounds(w,spec.copy(legacyBox=true))
        assertEquals(1536,old.width); assertEquals(864,old.height)
        assertEquals(w.right,old.right)
        val edited=AnchorPlacement.editBasis(w,spec.copy(legacyBox=true))
        assertFalse(edited.legacyBox)
        assertEquals(40,edited.widthPercent)
        assertEquals(old,AnchorPlacement.bounds(w,edited))
    }
    @Test fun sameWidthPercentageAcrossRatiosUntilHeightLimit() {
        val a=AnchorPlacement.Anchor.BOTTOM_RIGHT
        val landscape=AnchorPlacement.bounds(work,AnchorPlacement.Spec(a,25,10,AnchorPlacement.Aspect.LANDSCAPE))
        val portrait=AnchorPlacement.bounds(work,AnchorPlacement.Spec(a,25,10,AnchorPlacement.Aspect.PORTRAIT))
        assertEquals(480,landscape.width)
        assertEquals(480,portrait.width)
        assertEquals(720,portrait.height)
        assertTrue(portrait.height>landscape.height)
        assertEquals(work.right,portrait.right); assertEquals(work.bottom,portrait.bottom)
        val max=AnchorPlacement.bounds(work,AnchorPlacement.Spec(a,100,1,AnchorPlacement.Aspect.PORTRAIT))
        assertEquals(680,max.width); assertEquals(1020,max.height)
        assertEquals(work.bottom,max.bottom)
    }
    @Test fun legacyPortraitKeepsFittedWidthButShortensHeight() {
        val a=AnchorPlacement.Anchor.BOTTOM_RIGHT
        val spec=AnchorPlacement.Spec(a,100,100,AnchorPlacement.Aspect.PORTRAIT,legacyPortrait=true)
        val old=AnchorPlacement.bounds(work,spec)
        // 9:16 previously fitted 567 x 1008; 2:3 now uses 566 x 849.
        assertEquals(566,old.width); assertEquals(849,old.height)
        assertEquals(work.right,old.right); assertEquals(work.bottom,old.bottom)
        val box=AnchorPlacement.bounds(work,spec.copy(heightPercent=50,legacyBox=true))
        // Prior fit-box was 279 x 496, not the new full width.
        assertEquals(278,box.width); assertEquals(417,box.height)
        val fresh=AnchorPlacement.bounds(work,spec.copy(legacyPortrait=false))
        assertEquals(680,fresh.width)
        assertFalse(AnchorPlacement.editBasis(work,spec).legacyPortrait)
    }
}
