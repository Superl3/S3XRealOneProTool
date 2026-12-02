package com.raphael.handmouse.remote

internal object DexTuneUiState {
    data class State(val message:String="상태 조회 또는 프리셋 선택",val busy:Boolean=false,
                     val confirming:Boolean=false,val canUndo:Boolean=false)
    var value=State()
        private set
    private val listeners=linkedSetOf<(State)->Unit>()
    fun publish(v:State) { value=v; listeners.toList().forEach { notify(it) } }
    private fun notify(l:(State)->Unit) { try { l(value) } catch(e:Exception) {
        android.util.Log.e("DexDisplayTune","Settings observer failed",e)
    } }
    fun observe(l:(State)->Unit) { listeners.add(l); notify(l) }
    fun remove(l:(State)->Unit) { listeners.remove(l) }
}
