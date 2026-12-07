package com.raphael.handmouse.aura

import com.raphael.handmouse.capture.AuraControlWire

/** Bounded one-owner transport using the existing route/generation lease. No default route,
 * heartbeat, raw command entry or USB configuration writes. */
internal class AuraHardwareSession(
    private val manager:AuraConnectionManager,
    kind:AuraLinkPolicy.Kind,
    private val active:()->Boolean,
    expectedGeneration:Long,
):AutoCloseable {
    private val lease=manager.acquire(AuraLinkPolicy.Service.CONTROL,kind)
    val generation get()=lease.generation
    private var tx=0
    init {
        try {
            check(generation==expectedGeneration && active()) { "Connection changed" }
            manager.connect(lease)
            lease.socket.soTimeout=250
        } catch(e:Exception) { lease.close(); throw e }
    }
    fun current():Boolean=active() && manager.refresh().generation==generation && lease.current()
    private fun call(command:AuraControlWire.Command,enabled:Boolean?=null):ByteArray {
        check(current()) { "Connection changed" }
        val body=AuraControlWire.exchange(lease.socket.getInputStream(),lease.socket.getOutputStream(),command,++tx,
            timeoutMs=1800,enabled=enabled)
        check(current()) { "Connection changed during exchange" }
        return body
    }
    fun version():String=AuraControlWire.version(call(AuraControlWire.Command.VERSION))
    private fun bool(command:AuraControlWire.Command):Boolean? =
        AuraDisplayPolicy.bool(AuraControlWire.parse(call(command)))
    fun state()=AuraDisplayPolicy.State(bool(AuraControlWire.Command.STEREO_STATE),
        bool(AuraControlWire.Command.ULTRAWIDE_STATE),bool(AuraControlWire.Command.SPATIAL_ANCHOR_STATE))
    fun mutate(change:AuraDisplayPolicy.Change) {
        check(lease.route.address.kind==AuraLinkPolicy.Kind.NCM) { "Writes require the established NCM route" }
        check(change.command.booleanSetter)
        val reply=AuraControlWire.parse(call(change.command,change.enabled))
        check(reply.accepted) { "Mutation reply rejected or unknown" }
    }
    override fun close()=lease.close()
}
