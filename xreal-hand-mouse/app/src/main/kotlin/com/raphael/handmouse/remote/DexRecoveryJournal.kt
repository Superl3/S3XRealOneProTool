package com.raphael.handmouse.remote

/** Recovery notes are never executable state. Unknown ownership means a previous connection or
 * process; preserve its exact instruction when starting another explicitly requested trial. */
internal object DexRecoveryJournal {
    data class Notes(val current: String? = null, val owner: String? = null,
                     val previous: Set<String> = emptySet())
    fun retain(notes: Notes, ownedToken: String?, newToken: String, note: String): Notes {
        val orphaned = notes.current?.takeIf { ownedToken == null || notes.owner != ownedToken }
        return Notes(note, newToken, notes.previous + listOfNotNull(orphaned))
    }
    fun clearOwned(notes: Notes, ownedToken: String?): Notes =
        if (ownedToken != null && notes.owner == ownedToken) notes.copy(current = null, owner = null)
        else notes
}
