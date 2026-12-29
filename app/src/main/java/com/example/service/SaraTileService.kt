package com.example.service

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.actions.PermissionHelper

class SaraTileService : TileService() {

    private val handler = Handler(Looper.getMainLooper())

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
            runCatching { startService(stopIntent) }
            updateTileState(activeOverride = false)
        } else if (PermissionHelper.hasOverlayPermission(this)) {
            val startIntent = Intent(this, SaraForegroundService::class.java).apply {
                action = SaraForegroundService.ACTION_START
            }
            val started = runCatching {
                ContextCompat.startForegroundService(this, startIntent)
            }.isSuccess
            if (!started) {
                Toast.makeText(this, "Could not start Orion capsule. Open app once.", Toast.LENGTH_SHORT).show()
            }
            updateTileState(activeOverride = started)
            handler.postDelayed({ updateTileState() }, 600L)
        } else {
            Toast.makeText(this, "Allow 'Display over other apps' for Orion first.", Toast.LENGTH_SHORT).show()
            PermissionHelper.openOverlaySettings(this)
        }
    }

    private fun updateTileState(activeOverride: Boolean? = null) {
        val tile = qsTile ?: return
        val active = activeOverride ?: SaraForegroundService.isRunning.value
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Orion"
        tile.updateTile()
    }
}
