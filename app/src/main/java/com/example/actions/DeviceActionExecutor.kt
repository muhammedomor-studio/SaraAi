package com.example.actions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.service.SaraAccessibilityService
import java.net.URLEncoder

data class ActionResult(val success: Boolean, val detail: String)

class DeviceActionExecutor(private val context: Context) {

    fun resolveContactOrNumber(rawTarget: String): Pair<String, String?> {
        val cleaned = rawTarget.trim()
        if (cleaned.isBlank()) return cleaned to null

        val digitsOnly = cleaned.filter { it.isDigit() || it == '+' }
        if (digitsOnly.length >= 6 && digitsOnly.count { it.isDigit() } >= cleaned.count { it.isLetter() }) {
            return cleaned to digitsOnly
        }

        val hasContactsPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasContactsPerm) return cleaned to null

        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("%$cleaned%")

        runCatching {
            context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0) ?: cleaned
                    val number = cursor.getString(1)?.filter { it.isDigit() || it == '+' }
                    return name to number
                }
            }
        }
        return cleaned to null
    }

    fun placeCall(rawTarget: String): ActionResult {
        val (displayName, phone) = resolveContactOrNumber(rawTarget)
        if (phone.isNullOrBlank()) {
            return ActionResult(false, "No phone number found for \"$displayName\"")
        }

        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val intent = Intent(if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL).apply {
            data = Uri.parse("tel:$phone")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ActionResult(true, "$displayName ($phone)")
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to start call")
        }
    }

    fun sendWhatsApp(rawTarget: String, message: String): ActionResult {
        val (displayName, phone) = resolveContactOrNumber(rawTarget)
        val encodedText = URLEncoder.encode(message.trim(), "UTF-8")

        if (SaraAccessibilityService.isRunning && message.isNotBlank()) {
            SaraAccessibilityService.armAutoSendForNextWhatsApp(message.trim())
        }

        val url = if (!phone.isNullOrBlank()) {
            val waNumber = phone.removePrefix("+").filter { it.isDigit() }
            "https://api.whatsapp.com/send?phone=$waNumber&text=$encodedText"
        } else {
            "https://api.whatsapp.com/send?text=$encodedText"
        }

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage("com.whatsapp")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ActionResult(true, displayName)
        }.getOrElse {
            val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                context.startActivity(fallback)
                ActionResult(true, displayName)
            }.getOrElse { err ->
                ActionResult(false, err.message ?: "WhatsApp not available")
            }
        }
    }

    fun playYouTube(query: String): ActionResult {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val appIntent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra("query", query.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(appIntent)
            ActionResult(true, "YouTube: ${query.trim()}")
        }.getOrElse {
            val webIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=$encoded")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                context.startActivity(webIntent)
                ActionResult(true, "YouTube: ${query.trim()}")
            }.getOrElse { err ->
                ActionResult(false, err.message ?: "Unable to open YouTube")
            }
        }
    }

    fun searchBrowser(query: String): ActionResult {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=$encoded")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ActionResult(true, query.trim())
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to open browser")
        }
    }

    fun openUrl(rawUrl: String): ActionResult {
        val trimmed = rawUrl.trim()
        val normalized = when {
            trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ActionResult(true, normalized)
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to open link")
        }
    }

    fun setAlarm(rawTime: String, label: String): ActionResult {
        val parts = rawTime.trim().split(":")
        val hour = parts.getOrNull(0)?.filter { it.isDigit() }?.toIntOrNull()?.coerceIn(0, 23) ?: 7
        val minute = parts.getOrNull(1)?.filter { it.isDigit() }?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            val display = "%02d:%02d".format(hour, minute)
            ActionResult(true, "Alarm $display${if (label.isNotBlank()) " ($label)" else ""}")
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to set alarm")
        }
    }

    fun setTimer(rawSeconds: String, label: String): ActionResult {
        val seconds = rawSeconds.filter { it.isDigit() }.toIntOrNull()?.coerceAtLeast(1) ?: 60
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ActionResult(true, "Timer ${seconds}s")
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to set timer")
        }
    }

    fun setFlashlight(rawState: String): ActionResult {
        val turnOn = rawState.trim().lowercase() !in listOf("off", "false", "0", "disable", "বন্ধ")
        return runCatching {
            val manager = context.getSystemService(CameraManager::class.java)
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return ActionResult(false, "No flashlight available on this device")
            manager.setTorchMode(cameraId, turnOn)
            ActionResult(true, if (turnOn) "Flashlight ON" else "Flashlight OFF")
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to control flashlight")
        }
    }

    fun adjustVolume(rawDirection: String): ActionResult {
        val mode = rawDirection.trim().lowercase()
        val audio = context.getSystemService(AudioManager::class.java)
        return runCatching {
            when (mode) {
                "mute", "silent", "off" -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    ActionResult(true, "Volume muted")
                }
                "max", "full" -> {
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
                    ActionResult(true, "Volume set to max")
                }
                "down", "lower", "decrease" -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    ActionResult(true, "Volume decreased")
                }
                else -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    ActionResult(true, "Volume increased")
                }
            }
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to adjust volume")
        }
    }

    fun createCalendarEvent(title: String, description: String): ActionResult {
        val startMillis = System.currentTimeMillis() + 60 * 60 * 1000L
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title.trim().ifBlank { "Sara Event" })
            if (description.isNotBlank()) putExtra(CalendarContract.Events.DESCRIPTION, description.trim())
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMillis + 60 * 60 * 1000L)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ActionResult(true, "Calendar: ${title.trim()}")
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to open calendar")
        }
    }

    fun openAppByName(rawName: String): ActionResult {
        val name = rawName.trim().lowercase()
        val intent = when {
            name.contains("setting") -> Intent(Settings.ACTION_SETTINGS)
            name.contains("wifi") || name.contains("wi-fi") -> Intent(Settings.ACTION_WIFI_SETTINGS)
            name.contains("bluetooth") -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            name.contains("clock") || name.contains("alarm") -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            name.contains("calculator") || name.contains("calc") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)
            name.contains("calendar") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
            name.contains("email") || name.contains("gmail") ->
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL)
            name.contains("map") -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))
            name.contains("camera") -> Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            name.contains("youtube") -> context.packageManager.getLaunchIntentForPackage("com.google.android.youtube")
            name.contains("whatsapp") -> context.packageManager.getLaunchIntentForPackage("com.whatsapp")
            name.contains("chrome") || name.contains("browser") ->
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
            else -> null
        } ?: return ActionResult(false, "Could not find app \"$rawName\"")

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            ActionResult(true, "Opened $rawName")
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to open $rawName")
        }
    }

    fun sendSms(rawTarget: String, message: String): ActionResult {
        val (displayName, phone) = resolveContactOrNumber(rawTarget)
        val uri = if (!phone.isNullOrBlank()) Uri.parse("smsto:$phone") else Uri.parse("smsto:")
        val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
            putExtra("sms_body", message.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ActionResult(true, "SMS -> $displayName")
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to open SMS app")
        }
    }

    fun shareNote(title: String, body: String): ActionResult {
        val content = listOf(title.trim(), body.trim()).filter { it.isNotBlank() }.joinToString("\n\n")
        if (content.isBlank()) return ActionResult(false, "Nothing to share")
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title.trim().ifBlank { "Sara Note" })
            putExtra(Intent.EXTRA_TEXT, content)
        }
        val chooser = Intent.createChooser(sendIntent, title.ifBlank { "Share" }).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(chooser)
            ActionResult(true, "Shared: ${title.ifBlank { content.take(28) }}")
        }.getOrElse {
            ActionResult(false, it.message ?: "Unable to share note")
        }
    }
}
