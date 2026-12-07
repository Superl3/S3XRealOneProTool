package com.raphael.handmouse.aura

import com.raphael.handmouse.capture.AuraControlWire
import org.junit.Assert.*
import org.junit.Test

class AuraFollowRecoveryTest {
    private val p=AuraDisplayPolicy
    private fun reply(n:Int?,status:Int?=0)=AuraControlWire.Reply(status,n,null)
    @Test fun strictReadOnlyDiagnostics() {
        assertEquals(AuraDisplayPolicy.Space.HOVER,p.space(reply(null)))
        assertEquals(AuraDisplayPolicy.Space.FOLLOW,p.space(reply(1)))
        assertNull(p.space(reply(2)))
        assertNull(p.space(reply(0,5004)))
        assertEquals(30,p.duty(reply(30)))
        assertNull(p.duty(reply(null)))
        assertNull(p.duty(reply(101)))
        assertEquals(0,p.edidIndex(reply(null)))
        assertNull(p.edidIndex(reply(256)))
    }
    @Test fun followRecoveryNeverRunsInWideOrUnknownMode() {
        val flat=AuraDisplayPolicy.State(false,false,false)
        val hover=AuraDisplayPolicy.Space.HOVER
        assertTrue(p.canRestoreFollow(flat,hover,true))
        assertFalse(p.canRestoreFollow(flat.copy(anchor=true),hover,true))
        assertFalse(p.canRestoreFollow(flat.copy(ultrawide=true),hover,true))
        assertFalse(p.canRestoreFollow(flat.copy(stereo=true),hover,true))
        assertFalse(p.canRestoreFollow(flat,hover,false))
        assertFalse(p.canRestoreFollow(flat,null,true))
        assertFalse(p.canRestoreFollow(flat,AuraDisplayPolicy.Space.FOLLOW,true))
    }
    @Test fun wideRequiresKnownSafeStartingStateAndNoUnresolvedTrial() {
        val flat=AuraDisplayPolicy.State(false,false,false)
        val wide=AuraDisplayPolicy.Mode.ULTRAWIDE
        assertTrue(p.canEnterWide(flat,wide,true,false))
        assertFalse(p.canEnterWide(flat,wide,true,true))
        assertFalse(p.canEnterWide(flat.copy(anchor=null),wide,true,false))
        assertFalse(p.canEnterWide(flat.copy(stereo=true),wide,true,false))
        assertFalse(p.canEnterWide(flat,wide,false,false))
    }
    @Test fun interruptedTrialNeverOwnsDifferentConnectionOrEpoch() {
        assertTrue(p.sameTrial(3,3,8,8))
        assertFalse(p.sameTrial(4,3,8,8))
        assertFalse(p.sameTrial(3,3,9,8))
    }
}
