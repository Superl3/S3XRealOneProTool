package com.raphael.handmouse.remote

/** Main-thread, in-process status. Settings observes only while started; no Activity is retained
 * while stopped. Result describes the actual requested operation, not just its dispatch. */
internal object FovZoneUiState {
    data class State(
        val work: DexTasks.Bounds? = null,
        val minimum: FovZones.Minimum = FovZones.Minimum(),
        val taskCount: Int? = null,
        val busy: Boolean = false,
        val message: String = "아직 실행하지 않음",
    )
    var value = State()
        private set
    private val listeners = linkedSetOf<(State)->Unit>()
    fun update(change: (State)->State) {
        value = change(value)
        listeners.toList().forEach { listener -> notify(listener) }
    }
    private fun notify(listener: (State)->Unit) {
        try { listener(value) }
        catch (e: Exception) { android.util.Log.e("DexFovZones","FOV settings observer failed",e) }
    }
    fun observe(listener: (State)->Unit) { listeners.add(listener); notify(listener) }
    fun remove(listener: (State)->Unit) { listeners.remove(listener) }
}
