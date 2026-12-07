package com.raphael.handmouse

import android.app.Application
import com.raphael.handmouse.aura.AuraDiagnostics

class EyeToolsApplication:Application() {
    override fun onCreate() {
        super.onCreate()
        if (getProcessName()==packageName) AuraDiagnostics.start(this)
    }
}
