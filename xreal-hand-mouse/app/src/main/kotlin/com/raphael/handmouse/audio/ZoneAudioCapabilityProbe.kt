package com.raphael.handmouse.audio

import android.os.IBinder

/** Shell user-service process only. Reflects the installed platform's actual read interfaces
 * without hidden-API exemption, raw transaction guesses, permission grants or audio mutation.
 * In particular, never invoke PlayerProxy.setPan, setVolume, or any restore command. */
internal object ZoneAudioCapabilityProbe {
    fun inspect(uids:IntArray):ZoneAudioProbeReport {
        if(!ZoneAudioProbeReport.validUids(uids))
            return ZoneAudioProbeReport(ZoneAudioProbeReport.Access.INVALID_REQUEST)
        val requested=uids.size
        var setter=false
        var getter=false
        fun unavailable(access:ZoneAudioProbeReport.Access)=ZoneAudioProbeReport(access,requested=requested,
            setterDeclared=setter,getterDeclared=getter)
        val configClass=runCatching { Class.forName("android.media.AudioPlaybackConfiguration") }.getOrNull()
            ?: return unavailable(ZoneAudioProbeReport.Access.API_UNAVAILABLE)
        val proxyClass=runCatching { Class.forName("android.media.PlayerProxy") }.getOrNull()
        setter=proxyClass?.let { runCatching { it.getMethod("setPan",Float::class.javaPrimitiveType) }.isSuccess }==true
        getter=proxyClass?.let { runCatching {
            val type=it.getMethod("getPan").returnType
            type==Float::class.javaPrimitiveType || type==Float::class.javaObjectType
        }.getOrDefault(false) }==true
        val binding=runCatching {
            val binder=Class.forName("android.os.ServiceManager").getMethod("getService",String::class.java)
                .invoke(null,"audio") as IBinder
            val api=Class.forName("android.media.IAudioService")
            val service=Class.forName("android.media.IAudioService\$Stub")
                .getMethod("asInterface",IBinder::class.java).invoke(null,binder) ?: error("no service")
            api.getMethod("getActivePlaybackConfigurations") to service
        }.getOrNull() ?: return unavailable(ZoneAudioProbeReport.Access.API_UNAVAILABLE)
        val configs=runCatching { binding.first.invoke(binding.second) as List<*> }.getOrNull()
            ?: return unavailable(ZoneAudioProbeReport.Access.QUERY_DENIED)
        if(configs.size>256)return unavailable(ZoneAudioProbeReport.Access.TOO_MANY)
        val activeMethod=runCatching { configClass.getMethod("isActive") }.getOrNull()
            ?: return unavailable(ZoneAudioProbeReport.Access.API_UNAVAILABLE)
        val uidMethod=runCatching { configClass.getMethod("getClientUid") }.getOrNull()
        val proxyMethod=runCatching { configClass.getMethod("getPlayerProxy") }.getOrNull()
        var active=0
        var identified=0
        var proxies=0
        val matched=mutableSetOf<Int>()
        for(config in configs) {
            if(config==null || !configClass.isInstance(config))return unavailable(ZoneAudioProbeReport.Access.QUERY_DENIED)
            val isActive=runCatching { activeMethod.invoke(config) as Boolean }.getOrNull()
                ?: return unavailable(ZoneAudioProbeReport.Access.QUERY_DENIED)
            if(!isActive)continue
            active++
            val uid=runCatching { uidMethod?.invoke(config) as? Int }.getOrNull()
            // The unprivileged copy has UID=-1 and no player binder; never infer identity
            // from list order, audio usage or a process name.
            if(uid==null || uid<0)continue
            identified++
            if(uid in uids)matched+=uid
            val proxy=runCatching { proxyMethod?.invoke(config) }.getOrNull()
            if(proxy!=null && proxyClass?.isInstance(proxy)==true)proxies++
        }
        return ZoneAudioProbeReport(ZoneAudioProbeReport.Access.READ,active,identified,proxies,
            requested,matched.size,setter,getter)
    }
}
