package com.raphael.handmouse

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.service.quicksettings.TileService
import com.raphael.handmouse.service.DimTileService

/** Android's Quick Settings long-click entry point. Protected by BIND_QUICK_SETTINGS_TILE. */
class TilePreferencesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.action == TileService.ACTION_QS_TILE_PREFERENCES) {
            val tile = intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName::class.java)
            val dimTile = ComponentName(this, DimTileService::class.java)
            // Some OEMs omit the component extra. Default to dimming only in that case.
            val destination = when (tile) {
                ComponentName(this, com.raphael.handmouse.fx.OutdoorFxTile::class.java) ->
                    Intent(this, com.raphael.handmouse.fx.OutdoorFxActivity::class.java)
                null, dimTile -> SettingsActivity.dimmingIntent(this)
                else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            }
            startActivity(destination)
        }
        finish()
    }
}
