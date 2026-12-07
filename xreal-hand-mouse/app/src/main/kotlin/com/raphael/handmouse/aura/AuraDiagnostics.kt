package com.raphael.handmouse.aura

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/** Local bounded metadata only; no trace text, package lists, identifiers or camera bytes. */
internal object AuraDiagnostics {
    private fun prefs(c:Context)=c.getSharedPreferences("aura_direct_diagnostics",Context.MODE_PRIVATE)
    private fun boot(c:Context)=runCatching {
        Settings.Global.getInt(c.contentResolver,Settings.Global.BOOT_COUNT,-1)
    }.getOrDefault(-1)
    enum class Event { USB_ATTACHED, USB_DETACHED, WIRED_ROUTE_LOST, SHIZUKU_BINDER_LOST }
    enum class Outcome { REQUEST, READBACK, VERIFIED, CONFIRMED, EXPIRED, UNVERIFIED }
    fun event(c:Context,event:Event)=append(c,event.name)
    fun hardware(c:Context,action:String,generation:Long,requested:AuraDisplayPolicy.Mode?,
                 actual:AuraDisplayPolicy.Mode?,outcome:Outcome) {
        // Allowlisted operation names only; no serial, raw reply, app identity or user-entered text.
        if(action !in setOf("READ","FLAT","WIDE","SBS","ANCHOR_ON","ANCHOR_OFF","KEEP","UNDO",
                "READ_OPTICS","FILM_CLEARER","FILM_DARKER","SCREEN_SMALLER","SCREEN_LARGER","RECENTER",
                "READ_DISPLAY_DETAIL","RESTORE_FOLLOW")) return
        append(c,"HARDWARE action=$action generation=$generation requested=${requested ?: "NONE"} actual=${actual ?: "UNKNOWN"} outcome=$outcome")
    }
    @Synchronized private fun append(c:Context,event:String) {
        val p=prefs(c)
        val events=(p.getString("events","").orEmpty().lineSequence().filter { it.isNotBlank() }.toList()+
            (event+" elapsedMs="+SystemClock.elapsedRealtime())).takeLast(24)
        p.edit().putString("events",events.joinToString("\n")).apply()
    }
    fun start(c:Context) {
        val p=prefs(c)
        val previousBoot=p.getInt("boot",-1)
        val currentBoot=boot(c)
        val lastElapsed=p.getLong("startElapsed",-1)
        val now=SystemClock.elapsedRealtime()
        val restart=when {
            previousBoot>=0 && currentBoot>=0 && previousBoot!=currentBoot -> "DEVICE_REBOOT"
            lastElapsed>=0 && now<lastElapsed -> "DEVICE_REBOOT_SUSPECTED"
            previousBoot>=0 && previousBoot==currentBoot -> "SAME_BOOT; system_server restart unknown"
            else -> "UNKNOWN"
        }
        p.edit().putInt("boot",currentBoot).putLong("startElapsed",now).putString("restart",restart).apply()
    }
    fun summary(c:Context):String {
        val p=prefs(c)
        val exits=runCatching {
            c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null,0,8)
                .filter { it.processName==c.packageName }.take(5).joinToString("\n") {
                    "reason="+it.reason+" status="+it.status+" atEpochMs="+it.timestamp
                }.ifBlank { "No own-process exit record" }
        }.getOrDefault("Exit information unavailable")
        val shizuku=runCatching {
            if(!rikka.shizuku.Shizuku.pingBinder()) "BINDER_UNAVAILABLE"
            else if(rikka.shizuku.Shizuku.checkSelfPermission()==android.content.pm.PackageManager.PERMISSION_GRANTED)
                "GRANTED" else "PERMISSION_MISSING"
        }.getOrDefault("UNKNOWN")
        return "Start: "+p.getString("restart","UNKNOWN")+"\nShizuku now: "+shizuku+
            "\nApplicationExitInfo (reason/status):\n"+exits+
            "\nRecent local observations (not proof of exit cause):\n"+p.getString("events","")
    }
}
