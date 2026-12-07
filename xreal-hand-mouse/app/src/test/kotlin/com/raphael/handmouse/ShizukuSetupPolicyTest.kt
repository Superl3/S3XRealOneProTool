package com.raphael.handmouse
import org.junit.Assert.assertEquals
import org.junit.Test

class ShizukuSetupPolicyTest {
    @Test fun missingOrStoppedNeverReadyEvenWithStalePermission(){
        assertEquals(ShizukuSetupState.MISSING,ShizukuSetupPolicy.classify(false,false,true,true,false))
        assertEquals(ShizukuSetupState.STOPPED,ShizukuSetupPolicy.classify(true,false,true,true,false))
    }
    @Test fun unsupportedServiceRoutesToManager(){
        assertEquals(ShizukuSetupState.UNSUPPORTED,ShizukuSetupPolicy.classify(true,true,false,true,false))
        assertEquals(ShizukuSetupAction.OPEN_MANAGER,ShizukuSetupPolicy.action(ShizukuSetupState.UNSUPPORTED))
    }
    @Test fun onlyUnrequestedPermissionCanRequest(){
        val state=ShizukuSetupPolicy.classify(true,true,true,false,false)
        assertEquals(ShizukuSetupState.NEEDS_PERMISSION,state)
        assertEquals(ShizukuSetupAction.REQUEST_PERMISSION,ShizukuSetupPolicy.action(state))
    }
    @Test fun denialNeverAutomaticallyPromptsAgain(){
        val state=ShizukuSetupPolicy.classify(true,true,true,false,true)
        assertEquals(ShizukuSetupState.DENIED,state)
        assertEquals(ShizukuSetupAction.OPEN_MANAGER,ShizukuSetupPolicy.action(state))
    }
    @Test fun readyAndUnknownOnlyRefresh(){
        assertEquals(ShizukuSetupState.READY,ShizukuSetupPolicy.classify(true,true,true,true,false))
        assertEquals(ShizukuSetupAction.REFRESH,ShizukuSetupPolicy.action(ShizukuSetupState.READY))
        assertEquals(ShizukuSetupAction.REFRESH,ShizukuSetupPolicy.action(ShizukuSetupState.UNKNOWN))
    }
}
