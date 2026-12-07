package com.raphael.handmouse.aura

import com.raphael.handmouse.capture.AuraControlWire

/** Only documented direct-Aura settings. No assumed level count, brightness/duty equivalence,
 * sideview command or fallback to another model's values. */
internal object AuraOpticalPolicy {
    data class Film(val count:Int,val current:Int)
    data class Size(val min:Float,val max:Float,val current:Float)
    fun film(count:AuraControlWire.Reply,level:AuraControlWire.Reply):Film? {
        fun integer(r:AuraControlWire.Reply)=if(r.success && r.text==null &&
            r.valueFloat==null && r.rangeMax==null) r.number ?: 0 else null
        val n=integer(count) ?: return null
        val at=integer(level) ?: return null
        return Film(n,at).takeIf { n in 2..16 && at in 0 until n }
    }
    fun size(range:AuraControlWire.Reply,value:AuraControlWire.Reply):Size? {
        if(!range.success || !value.success || range.number!=null || range.text!=null ||
            value.number!=null || value.text!=null || value.rangeMax!=null) return null
        val min=range.valueFloat ?: return null
        val max=range.rangeMax ?: return null
        val at=value.valueFloat ?: return null
        return Size(min,max,at).takeIf { min.isFinite() && max.isFinite() && at.isFinite() &&
            min in .5f..1.5f && max in .5f..1.5f && max>=min && at in min..max }
    }
    fun next(f:Film,delta:Int):Int? {
        require(delta==1 || delta==-1)
        return (f.current+delta).coerceIn(0,f.count-1).takeIf { it!=f.current }
    }
    fun next(s:Size,delta:Int):Float? {
        require(delta==1 || delta==-1)
        return (s.current+.05f*delta).coerceIn(s.min,s.max)
            .takeIf { kotlin.math.abs(it-s.current)>.001f }
    }
    fun matches(before:Size,after:Size,requested:Float):Boolean =
        before.min==after.min && before.max==after.max && kotlin.math.abs(after.current-requested)<=.005f
}
