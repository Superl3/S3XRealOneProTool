package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class DexRecoveryJournalTest {
    @Test fun processRestartArchivesUnresolvedOriginalBeforeNewTrial() {
        val old = DexRecoveryJournal.Notes("wm density reset -d <Aura ID>", "old-process")
        val next = DexRecoveryJournal.retain(old, null, "new-process", "wm density 200 -d <Aura ID>")
        assertEquals(setOf(old.current), next.previous)
        val undone = DexRecoveryJournal.clearOwned(next, "new-process")
        assertNull(undone.current)
        assertEquals(setOf(old.current), undone.previous)
    }
    @Test fun sameConnectionAcceptedTrialsKeepLatestUndoSemantics() {
        val old = DexRecoveryJournal.Notes("first", "current", setOf("orphan"))
        val next = DexRecoveryJournal.retain(old, "current", "next", "second")
        assertEquals(setOf("orphan"), next.previous)
        assertEquals("second", next.current)
    }
    @Test fun staleControllerCannotEraseNewControllersRecoveryRecord() {
        val current = DexRecoveryJournal.Notes("new command", "new-owner", setOf("previous"))
        assertEquals(current, DexRecoveryJournal.clearOwned(current, "old-owner"))
        assertEquals(current, DexRecoveryJournal.clearOwned(current, null))
    }
    @Test fun legacyNoteWithoutOwnerAndRepeatedOrphansAreRetainedWithoutDuplication() {
        val old = DexRecoveryJournal.Notes("legacy", null, setOf("legacy", "older"))
        val next = DexRecoveryJournal.retain(old, null, "new", "new command")
        assertEquals(setOf("legacy", "older"), next.previous)
    }
}
