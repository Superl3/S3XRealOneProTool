package com.raphael.handmouse.fx

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.raphael.handmouse.SettingsActivity

/** Historical tile kept in source only; no longer registered or offered. */
class OutdoorFxTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply { state=Tile.STATE_INACTIVE; label="디밍 설정"; updateTile() }
    }
    override fun onClick() {
        super.onClick()
        val intent=SettingsActivity.dimmingIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivityAndCollapse(PendingIntent.getActivity(this,512,intent,PendingIntent.FLAG_IMMUTABLE))
    }
    companion object { fun refresh(context: Context) = Unit }
}
