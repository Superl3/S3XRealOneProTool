package com.raphael.handmouse.remote

import android.content.Context

internal object FovZonePrefs {
    private fun prefs(c: Context) = c.getSharedPreferences("dex_fov_zones", Context.MODE_PRIVATE)
    fun configured(c: Context) = prefs(c).getBoolean("configured", false)
    fun read(c: Context): FovZones.Config {
        val p = prefs(c)
        return FovZones.Config(
            mode = runCatching { FovZones.Mode.valueOf(p.getString("mode", "ALL_CENTER")!!) }.getOrDefault(FovZones.Mode.ALL_CENTER),
            centerWidth = p.getInt("center_width",46).coerceIn(20,65),
            centerHeight = p.getInt("center_height",32).coerceIn(25,75),
            overlapPx = p.getInt("overlap_px",60).coerceIn(0,120),
            manualOverlap = p.getBoolean("manual_overlap",false),
        )
    }
    fun save(c: Context, v: FovZones.Config) {
        require(v.valid())
        prefs(c).edit().putString("mode",v.mode.name).putInt("center_width",v.centerWidth)
            .putInt("center_height",v.centerHeight).putInt("overlap_px",v.overlapPx)
            .putBoolean("manual_overlap",v.manualOverlap).putBoolean("configured",true).apply()
    }
}
