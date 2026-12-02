package com.raphael.handmouse.fx

import com.raphael.handmouse.remote.DexTasks.Bounds
import org.junit.Assert.*
import org.junit.Test

class WindowReadabilityPolicyTest {
    private val work=Bounds(0,0,1920,1024)
    private val left=Bounds(0,0,672,512)
    private val right=Bounds(1248,0,1920,512)
    private fun layer(id: Int,rank: Int,b: Bounds,app: Boolean=true,focused: Boolean=false) =
        WindowReadabilityPolicy.Layer(id,rank,b,listOf(b),app,focused)

    @Test fun smallWindowsOnlyAndNoCenterOrTaskbar() {
        val items=listOf(layer(1,2,left),layer(2,3,right),layer(3,0,work,false),
            layer(4,4,Bounds(0,1024,1920,1080),false))
        assertEquals(listOf(left,right),WindowReadabilityPolicy.regions(work,items,false))
        assertFalse(WindowReadabilityPolicy.eligible(work,work))
        assertFalse(WindowReadabilityPolicy.eligible(Bounds(0,0,1920,1080),work))
        assertFalse(WindowReadabilityPolicy.eligible(Bounds(0,900,500,1080),work))
    }
    @Test fun higherWindowOccludesRatherThanGetsBrightened() {
        val blocker=Bounds(0,0,672,60)
        val items=listOf(layer(1,1,left),layer(2,2,blocker,false))
        assertEquals(listOf(Bounds(0,60,672,512)),WindowReadabilityPolicy.regions(work,items,false))
        assertTrue(WindowReadabilityPolicy.regions(work,items+layer(3,4,work,false),false).isEmpty())
    }
    @Test fun focusedOnlyRequiresUniqueTarget() {
        val items=listOf(layer(1,2,left,focused=true),layer(2,3,right))
        assertEquals(listOf(left),WindowReadabilityPolicy.regions(work,items,true))
        assertTrue(WindowReadabilityPolicy.regions(work,items.map { it.copy(focused=true) },true).isEmpty())
    }
    @Test fun presetsDoNotClaimGammaOrClipWhite() {
        val p=WindowReadabilityPolicy.Preset.PRESERVE
        assertTrue(p.bypassDim)
        assertEquals(0f,p.output(0f),0.0001f)
        assertEquals(0.5f,p.output(0.5f),0.0001f)
        for(v in WindowReadabilityPolicy.Preset.values()) {
            assertEquals(1f,v.output(1f),0.0001f)
            assertEquals(v.lift,v.output(0f),0.0001f)
            assertTrue(v.lift<=0.10f)
        }
        assertEquals(WindowReadabilityPolicy.Preset.OFF,WindowReadabilityPolicy.Preset.read("legacy"))
    }
}
