package com.raphael.handmouse.aura

import com.raphael.handmouse.remote.AnchorAutoPolicy
import com.raphael.handmouse.remote.AnchorQuickPolicy
import org.junit.Assert.*
import org.junit.Test

class AuraModeEvidenceTest {
    private val k=AuraModeEvidence.Key(3,4,9,1,3840,1080,60f)
    private val m=AuraDisplayPolicy.Mode.ULTRAWIDE
    private val sample=AuraModeEvidence.Sample(k,m)
    @Test fun identicalWideTimingNeverIdentifiesSbsWithoutHardwareGetter() {
        val p=AuraModeEvidence.verify(sample,sample,100)!!
        assertEquals(AnchorQuickPolicy.Profile.ULTRAWIDE,AnchorQuickPolicy.profile(p.mode))
        val sbs=sample.copy(mode=AuraDisplayPolicy.Mode.SBS)
        assertEquals(AnchorQuickPolicy.Profile.SBS,AnchorQuickPolicy.profile(AuraModeEvidence.verify(sbs,sbs,100)!!.mode))
        assertNull(AuraModeEvidence.verify(sample,sbs,100))
        val unknown=sample.copy(mode=AuraDisplayPolicy.Mode.UNKNOWN)
        assertNull(AuraModeEvidence.verify(unknown,unknown,100))
        val wrong=sample.copy(mode=AuraDisplayPolicy.Mode.FLAT)
        assertNull(AuraModeEvidence.verify(wrong,wrong,100))
    }
    @Test fun proofExpiresAndCannotCrossDisplayOrHardwareEpoch() {
        val p=AuraModeEvidence.verify(sample,sample,100)!!
        assertTrue(p.valid(5100,k))
        assertFalse(p.valid(5101,k))
        assertFalse(p.valid(99,k))
        assertFalse(p.valid(101,k.copy(generation=4)))
        assertFalse(p.valid(101,k.copy(epoch=5)))
        assertFalse(p.valid(101,k.copy(displayId=8)))
        assertFalse(p.valid(101,k.copy(refresh=90f)))
        assertNull(AuraModeEvidence.verify(sample,sample.copy(key=k.copy(epoch=5)),100))
    }
    @Test fun hardwareFollowNeverFallsBackToWrongProfile() {
        val manual=AnchorAutoPolicy.Config(AnchorAutoPolicy.Mode.SLOTS,AnchorQuickPolicy.Profile.FLAT)
        assertEquals(AnchorQuickPolicy.Profile.FLAT,manual.effective(null))
        val follow=manual.copy(followHardware=true)
        assertNull(follow.effective(null))
        assertEquals(AnchorQuickPolicy.Profile.SBS,follow.effective(AnchorQuickPolicy.Profile.SBS))
    }
}
