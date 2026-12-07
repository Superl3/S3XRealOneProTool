package com.raphael.handmouse.aura

import com.raphael.handmouse.aura.AuraDisplayPolicy.Mode
import com.raphael.handmouse.capture.AuraControlWire
import org.junit.Assert.*
import org.junit.Test

class AuraDisplayPolicyTest {
    @Test fun wideTimingDoesNotDetermineStereo() {
        val p=AuraDisplayPolicy
        assertEquals(Mode.SBS,AuraDisplayPolicy.State(true,false,false).mode)
        assertEquals(Mode.ULTRAWIDE,AuraDisplayPolicy.State(false,true,true).mode)
        assertEquals(Mode.UNKNOWN,AuraDisplayPolicy.State(null,true,true).mode)
        assertEquals(Mode.UNKNOWN,AuraDisplayPolicy.State(true,true,false).mode)
        assertTrue(p.physicalMatches(Mode.SBS,3840,1080))
        assertTrue(p.physicalMatches(Mode.ULTRAWIDE,3840,1080))
        assertFalse(p.physicalMatches(Mode.SBS,1920,1080))
        assertNull(p.bool(AuraControlWire.Reply(0,null,null)))
        assertNull(p.bool(AuraControlWire.Reply(1,0,null)))
    }
    @Test fun explicitModeChangeAndSameGenerationRecoveryOnly() {
        val p=AuraDisplayPolicy
        assertEquals(AuraControlWire.Command.STEREO_SET,p.change(Mode.FLAT,Mode.SBS)?.command)
        assertEquals(false,p.change(Mode.ULTRAWIDE,Mode.FLAT)?.enabled)
        assertNull(p.change(Mode.SBS,Mode.ULTRAWIDE))
        assertNull(p.change(Mode.UNKNOWN,Mode.FLAT))
        assertNull(p.recovery(2,1,Mode.SBS,Mode.SBS))
        assertNull(p.recovery(1,1,Mode.ULTRAWIDE,Mode.SBS))
        assertEquals(false,p.recovery(1,1,Mode.SBS,Mode.SBS)?.enabled)
        assertNull(p.anchorChange(AuraDisplayPolicy.State(true,false,false),true))
        assertEquals(true,p.anchorChange(AuraDisplayPolicy.State(false,true,false),true)?.enabled)
    }
    @Test fun verificationUsesTwoHardwareReadbacksAndRealDeadline() {
        val p=AuraDisplayPolicy
        assertTrue(p.beforeDeadline(999,1000))
        assertFalse(p.beforeDeadline(1000,1000))
        assertTrue(p.verifiedMode(Mode.FLAT,Mode.FLAT,Mode.FLAT,true,true,true,999,1000))
        assertFalse(p.verifiedMode(Mode.SBS,Mode.SBS,Mode.ULTRAWIDE,true,true,true,999,1000))
        assertFalse(p.verifiedMode(Mode.FLAT,Mode.FLAT,Mode.FLAT,true,true,false,999,1000))
        assertFalse(p.verifiedMode(Mode.FLAT,Mode.FLAT,Mode.FLAT,true,true,true,1000,1000))
        assertFalse(p.verifiedMode(Mode.UNKNOWN,Mode.UNKNOWN,Mode.UNKNOWN,true,true,true,999,1000))
    }
    @Test fun wireBytes() {
        val cmd=AuraControlWire.Command.STEREO_SET
        val enabled=AuraControlWire.request(cmd,7,true)
        assertArrayEquals(byteArrayOf(0x28,0x22,0,0,0,8,0x80.toByte(),0,0,7,0x1a,2,8,1),enabled)
        assertArrayEquals(byteArrayOf(0x28,0x22,0,0,0,6,0x80.toByte(),0,0,7,0x1a,0),
            AuraControlWire.request(cmd,7,false))
        assertThrows(IllegalArgumentException::class.java) { AuraControlWire.request(cmd,7) }
        assertThrows(IllegalArgumentException::class.java) { AuraControlWire.request(AuraControlWire.Command.RGB_START,7,true) }
    }
}
