package com.raphael.handmouse.aura

/** Hardware state and Android timing are independent observations. An equal 3840x1080
 * timing is insufficient to identify UW versus SBS. Evidence is short-lived and in-memory. */
internal object AuraModeEvidence {
    const val MAX_AGE_MS=5000L
    data class Key(val generation:Long,val epoch:Long,val displayId:Int,val modeId:Int,
                   val width:Int,val height:Int,val refresh:Float)
    data class Sample(val key:Key,val mode:AuraDisplayPolicy.Mode)
    data class Proof(val key:Key,val mode:AuraDisplayPolicy.Mode,val at:Long) {
        fun valid(now:Long,current:Key?)=current==key && now>=at && now-at<=MAX_AGE_MS
    }
    fun verify(a:Sample,b:Sample,at:Long):Proof? {
        if(a!=b || a.key.displayId<=0 || !a.key.refresh.isFinite() || a.key.refresh<=0f ||
            !AuraDisplayPolicy.physicalMatches(a.mode,a.key.width,a.key.height))return null
        return Proof(b.key,b.mode,at)
    }
}
