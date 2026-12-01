package com.raphael.handmouse.fx

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.raphael.handmouse.service.HandMouseAccessibilityService

/** Short tap toggles only the direct lift; it never silently starts screen capture. */
class OutdoorFxTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val prefs = FxPrefs(this)
        qsTile?.apply {
            state = when {
                FxProjectionService.active -> Tile.STATE_ACTIVE
                !FxPrefs.auraConnected(this@OutdoorFxTile) -> Tile.STATE_UNAVAILABLE
                prefs.directLift -> Tile.STATE_ACTIVE
                else -> Tile.STATE_INACTIVE
            }
            label = if (FxProjectionService.active) "FX shader · Stop" else "DeX Black Lift"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (FxProjectionService.active) {
            stopService(Intent(this, FxProjectionService::class.java))
        } else if (FxPrefs.auraConnected(this)) {
            if (HandMouseAccessibilityService.instance == null) {
                val intent = Intent(this, OutdoorFxActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivityAndCollapse(PendingIntent.getActivity(this, 512, intent, PendingIntent.FLAG_IMMUTABLE))
                return
            }
            val p = FxPrefs(this)
            p.directLift = !p.directLift
        }
        onStartListening()
    }

    companion object {
        fun refresh(context: Context) {
            runCatching { requestListeningState(context, ComponentName(context, OutdoorFxTile::class.java)) }
        }
    }
}
