package com.raphael.handmouse.audio

/** Bounded aggregate evidence only. No UID, package, session ID or binder object leaves the
 * probe in its reply. A reflected method is never equivalent to a proven reversible backend. */
internal data class ZoneAudioProbeReport(
    val access:Access,val active:Int=0,val identified:Int=0,val proxies:Int=0,
    val requested:Int=0,val matched:Int=0,val setterDeclared:Boolean=false,
    val getterDeclared:Boolean=false
) {
    enum class Access { READ, API_UNAVAILABLE, QUERY_DENIED, TOO_MANY, INVALID_REQUEST }
    init {
        require(active in 0..256 && identified in 0..active && proxies in 0..identified &&
            requested in 0..2 && matched in 0..requested && matched<=identified)
        if(access!=Access.READ)require(active==0 && identified==0 && proxies==0 && matched==0)
    }
    // Deliberately no enabled/ready status. No setter, gain readback or exact restore was tested.
    val backendVerified get()=false
    fun encode()=listOf("ZA1",access.name,active,identified,proxies,requested,matched,
        if(setterDeclared)1 else 0,if(getterDeclared)1 else 0).joinToString("|")
    companion object {
        fun validUids(uids:IntArray)=uids.size<=2 && uids.all { it>=10000 } && uids.distinct().size==uids.size
        fun decode(raw:String):ZoneAudioProbeReport?=runCatching {
            require(raw.length<=160)
            val v=raw.split('|')
            require(v.size==9 && v[0]=="ZA1" && v[7] in listOf("0","1") && v[8] in listOf("0","1"))
            ZoneAudioProbeReport(Access.valueOf(v[1]),v[2].toInt(),v[3].toInt(),v[4].toInt(),
                v[5].toInt(),v[6].toInt(),v[7]=="1",v[8]=="1")
        }.getOrNull()
    }
}
