package com.raphael.handmouse.audio

import com.raphael.handmouse.remote.AnchorPlacement.Anchor
import com.raphael.handmouse.remote.DexTasks
import org.junit.Assert.*
import org.junit.Test

class ZoneAudioPolicyTest {
    @Test fun softHardAndNeutral() {
        val p=ZoneAudioPolicy
        assertEquals(ZoneAudioPolicy.Gains(.7f,.3f),p.gains(Anchor.TOP_LEFT,ZoneAudioPolicy.Strength.SOFT))
        assertEquals(ZoneAudioPolicy.Gains(0f,1f),p.gains(Anchor.BOTTOM_RIGHT,ZoneAudioPolicy.Strength.HARD))
        assertEquals(ZoneAudioPolicy.Gains(1f,1f),p.gains(Anchor.FULL,ZoneAudioPolicy.Strength.SOFT))
        assertEquals(ZoneAudioPolicy.Gains(1f,1f),p.gains(Anchor.LEFT,ZoneAudioPolicy.Strength.OFF))
        assertEquals(ZoneAudioPolicy.Gains(1f,1f),p.forApp(listOf(Anchor.LEFT,Anchor.RIGHT),ZoneAudioPolicy.Strength.HARD))
        assertEquals(ZoneAudioPolicy.Gains(1f,1f),p.forApp(emptyList(),ZoneAudioPolicy.Strength.HARD))
        assertEquals(ZoneAudioPolicy.Gains(1f,1f),p.forApp(listOf(Anchor.LEFT,null),ZoneAudioPolicy.Strength.SOFT))
    }
    @Test fun verifiedGeometryOnly() {
        val p=ZoneAudioPolicy
        val work=DexTasks.Bounds(0,0,1920,1024)
        assertEquals(Anchor.LEFT,p.side(work,DexTasks.Bounds(0,0,900,900)))
        assertEquals(Anchor.RIGHT,p.side(work,DexTasks.Bounds(1000,0,1920,900)))
        assertEquals(Anchor.CENTER,p.side(work,work))
        assertEquals(Anchor.LEFT,p.side(work,DexTasks.Bounds(0,0,1152,900)))
        assertEquals(Anchor.RIGHT,p.side(work,DexTasks.Bounds(768,0,1920,900)))
        assertEquals(Anchor.CENTER,p.side(work,DexTasks.Bounds(384,0,1536,900)))
        assertEquals(Anchor.CENTER,p.side(work,DexTasks.Bounds(388,0,1540,900)))
        assertNull(p.side(work,DexTasks.Bounds(-1,0,900,900)))
    }
}
