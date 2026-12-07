package com.raphael.handmouse

internal enum class ShizukuSetupState { MISSING, STOPPED, UNSUPPORTED, NEEDS_PERMISSION, DENIED, READY, UNKNOWN }
internal enum class ShizukuSetupAction { OPEN_MANAGER, REQUEST_PERMISSION, REFRESH }

internal object ShizukuSetupPolicy {
    fun classify(installed:Boolean, binderAlive:Boolean, supported:Boolean, granted:Boolean, denied:Boolean):ShizukuSetupState = when {
        !binderAlive -> if(installed) ShizukuSetupState.STOPPED else ShizukuSetupState.MISSING
        !supported -> ShizukuSetupState.UNSUPPORTED
        granted -> ShizukuSetupState.READY
        denied -> ShizukuSetupState.DENIED
        else -> ShizukuSetupState.NEEDS_PERMISSION
    }
    fun action(state:ShizukuSetupState):ShizukuSetupAction = when(state) {
        ShizukuSetupState.NEEDS_PERMISSION -> ShizukuSetupAction.REQUEST_PERMISSION
        ShizukuSetupState.READY,ShizukuSetupState.UNKNOWN -> ShizukuSetupAction.REFRESH
        else -> ShizukuSetupAction.OPEN_MANAGER
    }
}
