package com.example.actions

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Provides real-time device telemetry (date, time, day, battery level, charging state)
 * so Sara's agentic planner can answer situational questions accurately without guessing.
 */
object DeviceContextProvider {

    fun buildLiveContext(context: Context): String {
        val now = Date()
        val dateFmt = SimpleDateFormat("EEEE, yyyy-MM-dd HH:mm", Locale.US)
        val battery = readBatteryInfo(context)
        return "Current local date/time: ${dateFmt.format(now)}\nBattery: $battery"
    }

    private fun readBatteryInfo(context: Context): String {
        return runCatching {
            val statusIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = statusIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = statusIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = statusIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            if (pct >= 0) "$pct% (${if (charging) "charging" else "on battery"})" else "unknown"
        }.getOrDefault("unknown")
    }
}
