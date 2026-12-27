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
 * Restores Sara's edge-docked floating capsule after device reboot or app update
 * when the user has Top Capsule enabled. System broadcasts only.
 */
class SaraBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        restartFloatingServiceIfEnabled(context, goAsync())
    }
}

/**
 * Non-exported internal receiver triggered only by Sara's own AlarmManager restart schedule.
 */
class SaraRestartReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != SaraBootReceiverActions.ACTION_RESTART_SERVICE) return
        restartFloatingServiceIfEnabled(context, goAsync())
    }
}

object SaraBootReceiverActions {
    const val ACTION_RESTART_SERVICE = "com.example.sara.ACTION_RESTART_SERVICE"
}

private fun restartFloatingServiceIfEnabled(
    context: Context,
    pendingResult: BroadcastReceiver.PendingResult
) {
    CoroutineScope(Dispatchers.IO).launch {
        try {
            val app = context.applicationContext as? SaraApp ?: return@launch
            val prefs = app.repository.preferences.first()
            if (prefs.floatingEnabled && PermissionHelper.hasOverlayPermission(context)) {
                val startIntent = Intent(context, SaraForegroundService::class.java).apply {
                    action = SaraForegroundService.ACTION_START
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
