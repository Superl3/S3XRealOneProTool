package com.raphael.handmouse.remote

import android.content.Context

internal object FovZonePrefs {
    private fun prefs(c: Context) = c.getSharedPreferences("dex_fov_zones", Context.MODE_PRIVATE)
    fun configured(c: Context) = prefs(c).getBoolean("configured", false)
    fun manualCount(c: Context) = prefs(c).getInt("manual_zone_count",4).coerceIn(1,8)
    fun minimum(c: Context, densityDpi: Int): FovZones.Minimum {
        val base = FovZones.Minimum.forDensity(densityDpi)
        val p = prefs(c)
        return FovZones.Minimum(maxOf(base.width,p.getInt("min_width_$densityDpi",base.width)),
            maxOf(base.height,p.getInt("min_height_$densityDpi",base.height)))
    }
    fun learn(c: Context, densityDpi: Int, value: FovZones.Minimum): FovZones.Minimum {
        val old = minimum(c,densityDpi)
        val next = FovZones.Minimum(maxOf(old.width,value.width),maxOf(old.height,value.height))
        prefs(c).edit().putInt("min_width_$densityDpi",next.width)
            .putInt("min_height_$densityDpi",next.height).apply()
        return next
    }
    fun read(c: Context): FovZones.Config {
        val p = prefs(c)
        return FovZones.Config(
            mode = runCatching { FovZones.Mode.valueOf(p.getString("mode", "ALL_CENTER")!!) }.getOrDefault(FovZones.Mode.ALL_CENTER),
            centerWidth = p.getInt("center_width",46).coerceIn(20,65),
            centerHeight = p.getInt("center_height",32).coerceIn(25,75),
            overlapPx = p.getInt("overlap_px",60).coerceIn(0,120),
            manualOverlap = p.getBoolean("manual_overlap",false),
            clipTopCaption = p.getBoolean("clip_top_caption",false),
            centerTop = p.getInt("center_top_percent",-1),
            centerBottom = p.getInt("center_bottom_percent",-1),
        )
    }
    fun save(c: Context, v: FovZones.Config, zoneCount: Int = manualCount(c)) {
        require(v.valid())
        prefs(c).edit().putString("mode",v.mode.name).putInt("center_width",v.centerWidth)
            .putInt("center_height",v.centerHeight).putInt("overlap_px",v.overlapPx)
            .putBoolean("manual_overlap",v.manualOverlap).putBoolean("clip_top_caption",v.clipTopCaption)
            .putInt("center_top_percent",v.centerTop).putInt("center_bottom_percent",v.centerBottom)
            .putInt("manual_zone_count",zoneCount.coerceIn(1,8))
            .putBoolean("configured",true).apply()
    }
}
