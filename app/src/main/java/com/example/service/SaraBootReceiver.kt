package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.example.SaraApp
import com.example.actions.PermissionHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Restores Sara's floating capsule service after device reboot, app update,
 * or OEM task-removal restart when the user has Top Capsule enabled.
 */
class SaraBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != ACTION_RESTART_SERVICE
        ) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? SaraApp ?: return@launch
                val prefs = app.repository.preferences.first()
                if (prefs.floatingEnabled && PermissionHelper.hasOverlayPermission(context)) {
                    val startIntent = Intent(context, SaraForegroundService::class.java).apply {
                        this.action = SaraForegroundService.ACTION_START
                    }
                    runCatching {
                        ContextCompat.startForegroundService(context, startIntent)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_RESTART_SERVICE = "com.example.sara.ACTION_RESTART_SERVICE"
    }
}
