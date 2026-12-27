package com.example.service

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.example.actions.PermissionHelper

class SaraTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        if (SaraForegroundService.isRunning.value) {
            val stopIntent = Intent(this, SaraForegroundService::class.java).apply {
                action = SaraForegroundService.ACTION_STOP
            }
            startService(stopIntent)
        } else if (PermissionHelper.hasOverlayPermission(this)) {
            val startIntent = Intent(this, SaraForegroundService::class.java).apply {
                action = SaraForegroundService.ACTION_START
            }
            ContextCompat.startForegroundService(this, startIntent)
        } else {
            PermissionHelper.openOverlaySettings(this)
        }
        updateTileState()
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        tile.state = if (SaraForegroundService.isRunning.value) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Sara"
        tile.updateTile()
    }
}
