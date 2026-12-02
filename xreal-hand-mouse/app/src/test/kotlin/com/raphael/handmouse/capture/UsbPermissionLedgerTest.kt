package com.raphael.handmouse.capture

import org.junit.Assert.*
import org.junit.Test

class UsbPermissionLedgerTest {
    private var now = 0L
    private val ledger = UsbPermissionLedger({ now })

    @Test fun concurrentRequestsForSameEnumerationAreDeduplicated() {
        val first = ledger.begin("a")!!
        assertNull(ledger.begin("a"))
        assertTrue(ledger.active("a", first))
        assertTrue(ledger.complete("a", first, "a", first))
        assertNotNull(ledger.begin("a"))
    }
    @Test fun expiredCallbackIsIgnoredBeforeReplacementRequest() {
        val expired = ledger.begin("a")!!
        now = 20_000
        assertFalse(ledger.active("a", expired))
        assertFalse(ledger.complete("a", expired, "a", expired))
        val replacement = ledger.begin("a")!!
        assertTrue(ledger.complete("a", replacement, "a", replacement))
    }

    @Test fun staleCallbackCannotConsumeNewDialogWithSameName() {
        val first = ledger.begin("a")!!
        now = 20_001
        val second = ledger.begin("a")!!
        assertNotEquals(first, second)
        assertFalse(ledger.complete("a", second, "a", first))
        assertFalse(ledger.cancel("a", first))
        assertFalse(ledger.complete("a", first, "a", first))
        assertTrue(ledger.active("a", second))
        assertTrue(ledger.complete("a", second, "a", second))
    }
    @Test fun missingOrDifferentDeviceAndMissingTokenDoNotConsumeDialog() {
        val id = ledger.begin("a")!!
        assertFalse(ledger.complete("a", id, null, id))
        assertFalse(ledger.complete("a", id, "b", id))
        assertFalse(ledger.complete("a", id, "a", 0))
        assertTrue(ledger.active("a", id))
    }
    @Test fun detachInvalidatesOldDialogEvenIfUsbNameIsReused() {
        val first = ledger.begin("a")!!
        ledger.forget("a")
        val second = ledger.begin("a")!!
        assertFalse(ledger.complete("a", first, "a", first))
        assertTrue(ledger.active("a", second))
    }
    @Test fun cancellingAnOwnerDoesNotClearAnotherDevice() {
        val a = ledger.begin("a")!!
        val b = ledger.begin("b")!!
        assertTrue(ledger.cancel("a", a))
        assertTrue(ledger.active("b", b))
        assertFalse(ledger.complete("a", a, "a", a))
    }
}
