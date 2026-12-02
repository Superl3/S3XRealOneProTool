package com.raphael.handmouse.remote

/** Invalidating geometry never releases an unfinished shell query. Otherwise every timeout or
 * settings refresh could enqueue another dumpsys behind the same blocked query. A replacement
 * bridge owns a different session and can start without waiting for a destroyed bridge callback. */
internal class CaptionQueryLease {
    class Ticket internal constructor(val owner: Any) {
        @Volatile var valid = true
            internal set
    }
    private var current: Ticket? = null
    fun begin(owner: Any): Ticket? {
        if (current?.owner !== owner) { invalidate(); current = null }
        if (current != null) return null
        return Ticket(owner).also { current = it }
    }
    fun invalidate() { current?.valid = false }
    fun isCurrent(ticket: Ticket) = current === ticket
    fun finish(ticket: Ticket): Boolean {
        if (current !== ticket) return false
        current = null
        return ticket.valid.also { ticket.valid = false }
    }
}
