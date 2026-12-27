package com.example.actions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.example.service.SaraAccessibilityService
import java.net.URLEncoder

data class ActionResult(val success: Boolean, val detail: String)

class DeviceActionExecutor(private val context: Context) {

    fun resolveContactOrNumber(rawTarget: String): Pair<String, String?> {
        val cleaned = rawTarget.trim()
        if (cleaned.isBlank()) return cleaned to null

        // Direct phone number input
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

        // If optional Accessibility helper is active, arm one-shot auto-send trigger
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
            ActionResult(true, "$displayName")
        }.getOrElse {
            // Fallback without explicit package (supports WhatsApp Business / browser chooser)
            val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                context.startActivity(fallback)
                ActionResult(true, "$displayName")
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
}
