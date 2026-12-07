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
    private fun call(command:AuraControlWire.Command,enabled:Boolean?=null,level:Int?=null,size:Float?=null):ByteArray {
        check(current()) { "Connection changed" }
        val body=try {
            AuraControlWire.exchange(lease.socket.getInputStream(),lease.socket.getOutputStream(),command,++tx,
                timeoutMs=1800,enabled=enabled,level=level,size=size)
        } catch(e:Exception) {
            // A partial frame/timeout leaves the stream framing unknowable. No subsequent RPC
            // (including a recovery write) may reuse this transport.
            lease.close()
            throw e
        }
        check(current()) { "Connection changed during exchange" }
        return body
    }
    fun version():String=AuraControlWire.version(call(AuraControlWire.Command.VERSION))
    private fun bool(command:AuraControlWire.Command):Boolean? =
        AuraDisplayPolicy.settingBool(command,AuraControlWire.parse(call(command)))
    fun state()=AuraDisplayPolicy.State(bool(AuraControlWire.Command.STEREO_STATE),
        bool(AuraControlWire.Command.ULTRAWIDE_STATE),bool(AuraControlWire.Command.ANCHOR_GET))
    private fun writable() {
        check(current() && lease.route.address.kind==AuraLinkPolicy.Kind.NCM) { "Writes require the current NCM route" }
    }
    fun readSpace():AuraDisplayPolicy.Space? = AuraDisplayPolicy.space(
        AuraControlWire.parse(call(AuraControlWire.Command.SPACE_GET)))
    fun readDuty():Int? = AuraDisplayPolicy.duty(AuraControlWire.parse(call(AuraControlWire.Command.DUTY_GET)))
    fun readEdidIndex():Int? = AuraDisplayPolicy.edidIndex(AuraControlWire.parse(call(AuraControlWire.Command.EDID_GET)))
    fun restoreFollow() {
        writable()
        check(AuraControlWire.parse(call(AuraControlWire.Command.SPACE_FOLLOW,enabled=true)).accepted)
    }
    fun readFilm():AuraOpticalPolicy.Film? = AuraOpticalPolicy.film(
        AuraControlWire.parse(call(AuraControlWire.Command.FILM_COUNT)),
        AuraControlWire.parse(call(AuraControlWire.Command.FILM_GET)))
    fun readSize():AuraOpticalPolicy.Size? = AuraOpticalPolicy.size(
        AuraControlWire.parse(call(AuraControlWire.Command.SCREEN_RANGE),allowFloat=true),
        AuraControlWire.parse(call(AuraControlWire.Command.SCREEN_GET),allowFloat=true))
    fun setFilm(level:Int) {
        writable()
        check(AuraControlWire.parse(call(AuraControlWire.Command.FILM_SET,level=level)).accepted)
    }
    fun setSize(size:Float) {
        writable()
        check(AuraControlWire.parse(call(AuraControlWire.Command.SCREEN_SET,size=size)).accepted)
    }
    fun recenter() {
        writable()
        check(AuraControlWire.parse(call(AuraControlWire.Command.RECENTER)).accepted)
    }
    fun mutate(change:AuraDisplayPolicy.Change) {
        writable()
        check(change.command.booleanSetter)
        val reply=AuraControlWire.parse(call(change.command,change.enabled))
        check(reply.accepted) { "Mutation reply rejected or unknown" }
    }
    override fun close()=lease.close()
}
