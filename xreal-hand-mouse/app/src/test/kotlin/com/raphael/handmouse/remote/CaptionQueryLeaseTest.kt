package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class CaptionQueryLeaseTest {
    @Test fun timeoutDoesNotQueueAnotherQueryBeforeOldOneReturns() {
        val gate = CaptionQueryLease(); val bridge = Any()
        val first = gate.begin(bridge)!!
        gate.invalidate()
        assertFalse(first.valid)
        repeat(10) { assertNull(gate.begin(bridge)) }
        assertFalse(gate.finish(first))
        assertNotNull(gate.begin(bridge))
    }
    @Test fun replacedBridgeCanRecoverWithoutCallbackFromDestroyedBridge() {
        val gate = CaptionQueryLease()
        val old = gate.begin(Any())!!
        val current = gate.begin(Any())!!
        assertFalse(old.valid)
        assertFalse(gate.finish(old))
        assertTrue(gate.isCurrent(current))
        assertTrue(gate.finish(current))
    }
    @Test fun settingsChangeInvalidatesOldGeometryButKeepsSingleFlight() {
        val gate = CaptionQueryLease(); val bridge = Any()
        val old = gate.begin(bridge)!!
        gate.invalidate()
        assertNull(gate.begin(bridge))
        assertFalse(gate.finish(old))
        val refreshed = gate.begin(bridge)!!
        assertTrue(gate.finish(refreshed))
        assertFalse(gate.finish(refreshed))
    }
}
