package com.raphael.handmouse.aura

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display

/** Read only, bounded, and uses the exact same control lease as the hardware screen.
 * No polling of the control socket on every UI frame and no route/scene/EDID mutation. */
internal object AuraModeProbe {
    fun key(c:Context,id:Int):AuraModeEvidence.Key?=runCatching {
        val manager=AuraConnectionManager.get(c)
        val state=manager.refresh()
        if(!state.attached || id<=0)return@runCatching null
        val dm=c.getSystemService(DisplayManager::class.java)
        val d=dm.displays.singleOrNull {
            it.displayId!=Display.DEFAULT_DISPLAY && it.isValid &&
                (it.name.contains("Aura",true) || it.deviceProductInfo?.name?.contains("Aura",true)==true)
        } ?: return@runCatching null
        if(d.displayId!=id || d.state!=Display.STATE_ON)return@runCatching null
        val m=d.mode
        AuraModeEvidence.Key(state.generation,AuraHardwareGate.modeEpoch.get(),id,m.modeId,
            m.physicalWidth,m.physicalHeight,m.refreshRate)
    }.getOrNull()

    fun start(c:Context,expected:AuraModeEvidence.Key,complete:(AuraModeEvidence.Proof?)->Unit):Boolean {
        val app=c.applicationContext
        if(AuraHardwareGate.displayBusy.get() || key(app,expected.displayId)!=expected ||
            !AuraHardwareGate.controlBusy.compareAndSet(false,true))return false
        val handler=Handler(Looper.getMainLooper())
        try {
            Thread({
                val proof=try {
                    val manager=AuraConnectionManager.get(app)
                    fun live()=!AuraHardwareGate.displayBusy.get() && key(app,expected.displayId)==expected
                    AuraHardwareSession(manager,AuraLinkPolicy.Kind.NCM,::live,expected.generation).use { session ->
                        val a=AuraModeEvidence.Sample(expected,session.state().mode)
                        Thread.sleep(200)
                        val b=AuraModeEvidence.Sample(expected,session.state().mode)
                        if(session.current() && live()) AuraModeEvidence.verify(a,b,SystemClock.elapsedRealtime()) else null
                    }
                } catch(_:Exception) { null }
                finally { AuraHardwareGate.controlBusy.set(false) }
                handler.post {
                    complete(proof?.takeIf { !AuraHardwareGate.displayBusy.get() &&
                        it.valid(SystemClock.elapsedRealtime(),key(app,expected.displayId)) })
                }
            },"AuraModeProbe").start()
        } catch(_:Exception) {
            AuraHardwareGate.controlBusy.set(false);return false
        }
        return true
    }
}
