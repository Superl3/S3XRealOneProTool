package com.raphael.handmouse.remote

/** A verified real-display snapshot. A saved preset is an intent, never a saved task/display ID. */
internal data class AnchorWorkspace(
    val target: DexDisplayTuner.Target,
    val work: DexTasks.Bounds,
    val density: Int,
    val tasks: List<DexTasks.Task>,
    val preferredTaskId: Int?,
) {
    sealed interface Action {
        data class Place(val taskId: Int, val spec: AnchorPlacement.Spec): Action
        data class PlacePixels(val taskId:Int,val spec:AnchorPlacement.Pixels):Action
        data object Swap: Action
    }

    fun plan(action: Action): ManualZonePlan.Plan? {
        if (work.width <= 0 || work.height <= 0 || density <= 0 ||
            tasks.distinctBy { it.id }.size != tasks.size ||
            tasks.any { !it.visible || it.displayId != target.id }) return null
        return when(action) {
            is Action.Place -> {
                val source=tasks.singleOrNull { it.id==action.taskId } ?: return null
                val to=runCatching { AnchorPlacement.bounds(work,action.spec) }.getOrNull() ?: return null
                ManualZonePlan.Plan(listOf(ManualZonePlan.Move(source,to)),"ANCHOR")
            }
            is Action.PlacePixels -> {
                val source=tasks.singleOrNull { it.id==action.taskId } ?: return null
                val to=runCatching { AnchorPlacement.bounds(work,action.spec) }.getOrNull() ?: return null
                ManualZonePlan.Plan(listOf(ManualZonePlan.Move(source,to)),"ANCHOR_QUICK")
            }
            Action.Swap -> {
                // No implicit third task, parking or guessed destination. Exchange exact current bounds.
                if(tasks.size!=2) return null
                val (a,b)=tasks
                fun inside(x: DexTasks.Bounds) = x.width>0 && x.height>0 &&
                    x.left>=work.left && x.top>=work.top && x.right<=work.right && x.bottom<=work.bottom
                if(a.bounds==b.bounds || !inside(a.bounds) || !inside(b.bounds)) return null
                ManualZonePlan.Plan(listOf(ManualZonePlan.Move(a,b.bounds),ManualZonePlan.Move(b,a.bounds)),"ANCHOR_SWAP")
            }
        }
    }
}

internal object AnchorQuickPolicy {
    enum class Profile { FLAT, ULTRAWIDE, SBS }
    fun step(value:Int, delta:Int):Int = (value.toLong()+delta).coerceIn(1L,100L).toInt()
    fun key(profile:Profile, slot:Int):String {
        require(slot in 0..1)
        return "${profile.name}.$slot"
    }
    fun dpiKey(profile:Profile):String = "${profile.name}.dpi"
    fun dpiPreset(name:String?):DexDisplayOverrides.Preset? =
        DexDisplayOverrides.Preset.entries.singleOrNull { it.name==name && !it.resolution }
    val defaultSpec = AnchorPlacement.Spec(AnchorPlacement.Anchor.CENTER,60,60,true)
}
