package com.raphael.handmouse.aura

import com.raphael.handmouse.capture.AuraControlWire
import org.junit.Assert.*
import org.junit.Test

class AuraOpticalPolicyTest {
    private fun integer(n:Int?,status:Int?=0)=AuraControlWire.Reply(status,n,null)
    @Test fun filmUsesOnlyReportedCountAndLevel() {
        val p=AuraOpticalPolicy
        val f=p.film(integer(5),integer(null))!!
        assertEquals(0,f.current); assertEquals(1,p.next(f,1)); assertNull(p.next(f,-1))
        assertNull(p.film(integer(null),integer(1)))
        assertNull(p.film(integer(5),integer(5)))
        assertNull(p.film(integer(5),integer(1,5004)))
        assertNull(p.next(p.film(integer(5),integer(4))!!,1))
    }
    @Test fun opticalSizeUsesReportedRangeAndFiniteValues() {
        val p=AuraOpticalPolicy
        fun reply(v:Float,max:Float?=null)=AuraControlWire.Reply(0,null,null,v,max)
        val size=p.size(reply(.85f,1.2f),reply(1.18f))!!
        assertEquals(1.2f,p.next(size,1)!!,.0001f)
        assertNull(p.size(reply(.85f,1.2f),reply(Float.NaN)))
        assertNull(p.size(reply(1.2f,.85f),reply(1f)))
        assertNull(p.size(reply(.85f,1.2f),reply(1.3f)))
        assertTrue(p.matches(size,size.copy(current=1.2f),1.2f))
        assertFalse(p.matches(size,size.copy(max=1.3f,current=1.2f),1.2f))
    }
    @Test fun omittedZeroAllowedOnlyForDocumentedMatchedGetter() {
        val p=AuraDisplayPolicy
        val empty=integer(null)
        assertEquals(false,p.settingBool(AuraControlWire.Command.STEREO_STATE,empty))
        assertEquals(false,p.settingBool(AuraControlWire.Command.ANCHOR_GET,empty))
        assertNull(p.settingBool(AuraControlWire.Command.RGB_STATE,empty))
        assertNull(p.settingBool(AuraControlWire.Command.STEREO_STATE,integer(null,5004)))
        assertNull(p.bool(empty))
    }
}
