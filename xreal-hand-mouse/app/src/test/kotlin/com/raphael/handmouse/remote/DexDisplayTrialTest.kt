package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test
import java.util.PriorityQueue

class DexDisplayTrialTest {
    private class Fake {
        var clock = 0L
        var target: DexDisplayTrial.Target? = DexDisplayTrial.Target(22, 37, "Aura")
        var permission = true
        var occupied = false
        var saveSucceeds = true
        var stored: DexDisplayTrial.Trial? = null
        var dpi: Int? = null
        var size: DexDisplayOverrides.Size? = null
        var mutationCode = 0
        var forcedDpi: Int? = null
        var holdMutations = false
        var mutate = true
        var status = DexDisplayTrial.Status(DexDisplayTrial.Message.CURRENT)
        val mutations = mutableListOf<List<String>>()
        data class Call(val argv: Array<String>, val valid: () -> Boolean, val result: (Int, String) -> Unit)
        private val held = ArrayDeque<Call>()
        private data class Event(val due: Long, val order: Int, val action: () -> Unit)
        private var order = 0
        private val events = PriorityQueue(compareBy<Event> { it.due }.thenBy { it.order })
        private fun output() = buildString {
            append("Physical size: 1920x1080\n")
            size?.let { append("Override size: $it\n") }
            append("Physical density: 240\n")
            dpi?.let { append("Override density: $it\n") }
        }
        private fun perform(c: Call) {
            if (!c.valid()) { c.result(-2, "cancelled"); return }
            if (c.argv[0].endsWith("/sh")) { c.result(0, output()); return }
            mutations += c.argv.toList()
            if (mutate) {
                val value = c.argv[2]
                if (c.argv[1] == "density") dpi = forcedDpi ?: value.toIntOrNull()
                else size = if (value == "reset") null else value.split('x').let {
                    DexDisplayOverrides.Size(it[0].toInt(), it[1].toInt())
                }
            }
            c.result(mutationCode, "")
        }
        val controller = DexDisplayTrial(
            target = { target }, permission = { permission }, otherBusy = { occupied },
            command = { argv, valid, callback ->
                val call = Call(argv, valid, callback)
                if (holdMutations && argv[0].endsWith("/wm")) held.addLast(call) else perform(call)
            },
            later = { delay, action -> events += Event(clock + delay, order++, action) },
            now = { clock }, retain = { if (saveSucceeds) { stored = it; true } else false },
            forgetRecovery = { stored = null }, publish = { status = it }, changed = {},
        )
        fun advance(ms: Long) {
            val end = clock + ms
            while (events.isNotEmpty() && events.peek().due <= end) {
                val event = events.remove(); clock = event.due; event.action()
            }
            clock = end
        }
        fun dispatchHeld() { while (held.isNotEmpty()) perform(held.removeFirst()) }
        fun begin() { controller.start(DexDisplayOverrides.Preset.DPI_172); advance(600) }
    }
    @Test fun confirmationCountsDownAndRestoresExactOriginalOverride() {
        val f = Fake(); f.dpi = 200; f.begin()
        assertTrue(f.status.confirming)
        assertEquals(15, f.status.secondsRemaining)
        f.advance(4_000)
        assertEquals(11, f.status.secondsRemaining)
        f.advance(11_600)
        assertEquals(200, f.dpi)
        assertEquals(DexDisplayTrial.Message.RESTORED, f.status.message)
        assertFalse(f.controller.busy)
        assertNull(f.stored)
    }
    @Test fun absentOverrideRestoresResetAndDoesNotChangeOtherField() {
        val f = Fake(); f.size = DexDisplayOverrides.Size(1600, 900); f.begin()
        f.controller.undo(); f.advance(600)
        assertNull(f.dpi)
        assertEquals(DexDisplayOverrides.Size(1600, 900), f.size)
        assertEquals(listOf("/system/bin/wm", "density", "reset", "-d", "22"), f.mutations.last())
    }
    @Test fun keepAfterActualDeadlineCannotAcceptEvenIfTimerHasNotRun() {
        val f = Fake(); f.begin()
        f.clock += 15_001 // UI blocked: deadline elapsed, scheduled tick has not yet executed.
        f.controller.keep(); f.advance(600)
        assertNull(f.dpi)
        assertFalse(f.status.confirming)
        assertEquals(DexDisplayTrial.Message.RESTORED, f.status.message)
    }
    @Test fun keptTrialCanBeUndoneAndOldTimerCannotUndoAnotherTrial() {
        val f = Fake(); f.begin(); f.controller.keep()
        f.controller.start(DexDisplayOverrides.Preset.DPI_180); f.advance(600)
        f.controller.keep(); f.advance(30_000)
        assertEquals(180, f.dpi)
        f.controller.undo(); f.advance(600)
        assertEquals(172, f.dpi)
    }
    @Test fun queuedMutationIsInvalidAfterDetachEvenIfDisplayIdIsReused() {
        val f = Fake(); f.holdMutations = true
        f.controller.start(DexDisplayOverrides.Preset.DPI_172)
        f.controller.detached()
        f.target = DexDisplayTrial.Target(22, 38, "Aura")
        f.dispatchHeld(); f.advance(30_000)
        assertTrue(f.mutations.isEmpty())
        assertNull(f.dpi)
        assertNotNull(f.stored)
        assertFalse(f.status.canUndo)
    }
    @Test fun timeoutRetainsLeaseAndRecoveryUntilTransportReturns() {
        val f = Fake(); f.holdMutations = true
        f.controller.start(DexDisplayOverrides.Preset.DPI_172)
        val saved = f.stored
        f.advance(20_000)
        assertTrue(f.controller.busy)
        assertFalse(f.status.canUndo)
        f.controller.start(DexDisplayOverrides.Preset.DPI_180)
        assertSame(saved, f.stored)
        f.dispatchHeld()
        assertFalse(f.controller.busy)
        assertTrue(f.mutations.isEmpty()) // expired preflight never reaches wm
        f.controller.start(DexDisplayOverrides.Preset.DPI_180)
        assertEquals(DexDisplayTrial.Message.RECOVERY_FIRST, f.status.message)
        f.controller.inspect()
        assertNull(f.stored) // readback proves the original value is still active
    }
    @Test fun unexpectedOverrideCannotBeOverwrittenByNextTrialOrBlindUndo() {
        val f = Fake(); f.forcedDpi = 199; f.begin()
        assertEquals(DexDisplayTrial.Message.MISMATCH, f.status.message)
        val saved = f.stored
        f.controller.start(DexDisplayOverrides.Preset.DPI_180)
        assertEquals(DexDisplayTrial.Message.RECOVERY_FIRST, f.status.message)
        assertSame(saved, f.stored)
        f.controller.undo()
        assertEquals(DexDisplayTrial.Message.EXTERNAL_CHANGE, f.status.message)
        assertEquals(1, f.mutations.size)
    }
    @Test fun permissionLossAtConfirmationPreservesRecoveryWithoutNewCommand() {
        val f = Fake(); f.begin(); f.permission = false
        f.advance(1_000)
        assertFalse(f.status.confirming)
        assertEquals(DexDisplayTrial.Message.CONNECTION_CHANGED, f.status.message)
        assertEquals(1, f.mutations.size)
        assertNotNull(f.stored)
    }
    @Test fun expiryWaitsForInputThenRestoresWithoutAcceptingKeep() {
        val f = Fake(); f.begin(); f.occupied = true
        f.advance(16_000)
        assertFalse(f.status.confirming)
        assertTrue(f.status.busy)
        f.controller.keep()
        assertEquals(172, f.dpi)
        f.occupied = false; f.advance(1_500)
        assertNull(f.dpi)
        assertEquals(DexDisplayTrial.Message.RESTORED, f.status.message)
    }
    @Test fun savingFailureNeverMutatesDisplay() {
        val f = Fake(); f.saveSucceeds = false; f.begin()
        assertEquals(DexDisplayTrial.Message.SAVE_FAILED, f.status.message)
        assertTrue(f.mutations.isEmpty())
        assertNull(f.stored)
    }
    @Test fun errorExitWithObservedMutationStillRestores() {
        val f = Fake(); f.mutationCode = 1; f.begin(); f.advance(600)
        assertNull(f.dpi)
        assertEquals(DexDisplayTrial.Message.RESTORED, f.status.message)
    }
    @Test fun defaultDisplayIsNeverQueriedOrChanged() {
        val f = Fake(); f.target = DexDisplayTrial.Target(0, 37, "Aura")
        f.begin()
        assertEquals(DexDisplayTrial.Message.NO_TARGET, f.status.message)
        assertTrue(f.mutations.isEmpty())
    }
}
