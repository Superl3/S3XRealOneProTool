package com.raphael.handmouse.capture

import android.os.SystemClock

/** A request ID identifies the dialog, not just the USB device name (which can be reused). */
internal class UsbPermissionLedger(private val now: () -> Long, private val staleAfterMs: Long = 20_000L) {
    private data class Pending(val id: Int, val started: Long)
    private val pending = mutableMapOf<String, Pending>()
    private var sequence = 0

    @Synchronized fun begin(name: String): Int? {
        val at = now()
        val old = pending[name]
        if (old != null && at - old.started < staleAfterMs) return null
        sequence = if (sequence == Int.MAX_VALUE) 1 else sequence + 1
        pending[name] = Pending(sequence, at)
        return sequence
    }

    @Synchronized fun active(name: String?, id: Int): Boolean {
        val entry = pending[name ?: return false] ?: return false
        return id > 0 && entry.id == id && now() - entry.started < staleAfterMs
    }

    @Synchronized fun cancel(name: String?, id: Int): Boolean {
        if (name == null || id <= 0 || pending[name]?.id != id) return false
        pending.remove(name)
        return true
    }

    @Synchronized fun complete(expectedName: String?, expectedId: Int, callbackName: String?, callbackId: Int): Boolean {
        if (expectedName == null || expectedName != callbackName || expectedId != callbackId) return false
        if (!active(expectedName, expectedId)) return false
        return cancel(expectedName, expectedId)
    }

    /** Physical detach or independently observed grant invalidates the enumeration's pending dialog. */
    @Synchronized fun forget(name: String?) { if (name != null) pending.remove(name) }
}

object UsbPermissionRequests {
    const val EXTRA_REQUEST_ID = "com.raphael.handmouse.USB_PERMISSION_REQUEST_ID"
    private val ledger = UsbPermissionLedger(SystemClock::elapsedRealtime)
    fun beginRequest(deviceName: String): Int? = ledger.begin(deviceName)
    fun active(deviceName: String?, requestId: Int): Boolean = ledger.active(deviceName, requestId)
    fun cancel(deviceName: String?, requestId: Int) { ledger.cancel(deviceName, requestId) }
    fun complete(expectedName: String?, expectedId: Int, callbackName: String?, callbackId: Int): Boolean =
        ledger.complete(expectedName, expectedId, callbackName, callbackId)
    fun begin(deviceName: String): Boolean = beginRequest(deviceName) != null
    fun finish(deviceName: String?) = ledger.forget(deviceName)
}
