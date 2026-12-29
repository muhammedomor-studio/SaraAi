package com.example.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.actions.OrionSafety

/**
 * Optional NotificationListenerService ported from Orion.
 * Lets Orion read non-sensitive notifications aloud on request while filtering out
 * banking/payment/wallet/authenticator apps and masking OTP codes.
 */
class OrionNotificationService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        isConnected = true
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) {
            instance = null
            isConnected = false
        }
    }

    private fun readActiveInternal(limit: Int): List<String> {
        val list = runCatching { activeNotifications }.getOrNull() ?: return emptyList()
        val pm = packageManager
        val out = mutableListOf<String>()
        for (sbn in list.sortedByDescending { it.postTime }) {
            if (out.size >= limit) break
            if (sbn.packageName == packageName) continue
            if (isOngoingLowValue(sbn)) continue
            val appLabel = runCatching {
                val ai = pm.getApplicationInfo(sbn.packageName, 0)
                pm.getApplicationLabel(ai).toString()
            }.getOrDefault(sbn.packageName)

            if (OrionSafety.isBlockedApp(appLabel, sbn.packageName)) continue

            val extras = sbn.notification?.extras ?: continue
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
            if (title.isBlank() && text.isBlank()) continue

            val safeTitle = OrionSafety.redactSensitiveCodes(title)
            val safeText = OrionSafety.redactSensitiveCodes(text).take(220)
            val line = listOf(appLabel, safeTitle, safeText)
                .filter { it.isNotBlank() }
                .joinToString(" — ")
            out.add(line)
        }
        return out
    }

    private fun isOngoingLowValue(sbn: StatusBarNotification): Boolean {
        val flags = sbn.notification?.flags ?: 0
        return (flags and Notification.FLAG_GROUP_SUMMARY) != 0 ||
            ((flags and Notification.FLAG_ONGOING_EVENT) != 0 && sbn.isOngoing)
    }

    companion object {
        @Volatile
        var isConnected: Boolean = false
            private set

        @Volatile
        private var instance: OrionNotificationService? = null

        fun readActiveNotifications(limit: Int = 10): List<String> {
            return instance?.readActiveInternal(limit).orEmpty()
        }
    }
}
