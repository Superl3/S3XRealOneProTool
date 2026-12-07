package com.raphael.handmouse.aura

import com.raphael.handmouse.capture.AuraControlWire

/** Independent state model. A wide Android timing is not a stereo readback, and neither
 * is optical proof. No implicit mode chains or repeated mutations. */
internal object AuraDisplayPolicy {
    enum class Mode { FLAT, ULTRAWIDE, SBS, UNKNOWN }
    data class State(val stereo:Boolean?, val ultrawide:Boolean?, val anchor:Boolean?) {
        val mode:Mode get()=when {
            stereo==false && ultrawide==false -> Mode.FLAT
            stereo==false && ultrawide==true -> Mode.ULTRAWIDE
            stereo==true && ultrawide==false -> Mode.SBS
            else -> Mode.UNKNOWN
        }
    }
    data class Change(val command:AuraControlWire.Command,val enabled:Boolean)
    fun bool(reply:AuraControlWire.Reply):Boolean? =
        if (reply.success && reply.text==null && reply.valueFloat==null && reply.rangeMax==null) when(reply.number) {
            0 -> false; 1 -> true; else -> null
        } else null
    /** Matched documented hardware getters encode false as an omitted proto3 scalar.
     * Keep the legacy generic/observation decoder conservative; this applies only to these IDs. */
    fun settingBool(command:AuraControlWire.Command,reply:AuraControlWire.Reply):Boolean? {
        if(command !in setOf(AuraControlWire.Command.STEREO_STATE,AuraControlWire.Command.ULTRAWIDE_STATE,
                AuraControlWire.Command.ANCHOR_GET)) return null
        return if(reply.accepted) false else bool(reply)
    }
    fun change(before:Mode, after:Mode):Change? {
        if(before==Mode.UNKNOWN || after==Mode.UNKNOWN || before==after) return null
        return when {
            before==Mode.FLAT && after==Mode.SBS -> Change(AuraControlWire.Command.STEREO_SET,true)
            before==Mode.FLAT && after==Mode.ULTRAWIDE -> Change(AuraControlWire.Command.ULTRAWIDE_SET,true)
            before==Mode.SBS && after==Mode.FLAT -> Change(AuraControlWire.Command.STEREO_SET,false)
            before==Mode.ULTRAWIDE && after==Mode.FLAT -> Change(AuraControlWire.Command.ULTRAWIDE_SET,false)
            else -> null // Explicitly return to 2D before crossing wide modes.
        }
    }
    fun anchorChange(before:State, enabled:Boolean):Change? {
        if(before.anchor==null || before.anchor==enabled || before.mode==Mode.UNKNOWN) return null
        if(enabled && before.mode==Mode.SBS) return null
        return Change(AuraControlWire.Command.SPATIAL_ANCHOR_SET,enabled)
    }
    fun physicalMatches(mode:Mode,width:Int,height:Int):Boolean = when(mode) {
        Mode.FLAT -> width==1920 && height==1080
        Mode.ULTRAWIDE,Mode.SBS -> width==3840 && height==1080
        Mode.UNKNOWN -> false
    }
    /** A Keep click is provisional until fresh readback finishes before the monotonic deadline. */
    fun beforeDeadline(now:Long, deadline:Long):Boolean = now < deadline

    /** Two independent getter samples are required. A stable output timing can be identical to
     * the pre-write timing (e.g. recovery from wide hardware while Android already reports 2D).
     * Never infer the hardware mode from resolution or accept a contradictory second readback. */
    fun verifiedMode(expected:Mode, first:Mode, second:Mode, firstMatches:Boolean,
                     secondMatches:Boolean, sameTiming:Boolean, now:Long, deadline:Long):Boolean =
        expected!=Mode.UNKNOWN && first==expected && second==expected &&
            firstMatches && secondMatches && sameTiming && beforeDeadline(now,deadline)

    /** One recovery is allowed only on the original connection with a matched wide readback. */
    fun recovery(currentGeneration:Long, originalGeneration:Long, current:Mode, requested:Mode):Change? =
        if(currentGeneration==originalGeneration && requested in setOf(Mode.ULTRAWIDE,Mode.SBS) &&
            current==requested) change(current,Mode.FLAT) else null
}
