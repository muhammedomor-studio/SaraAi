package com.example.actions

import com.example.data.ActionType
import com.example.data.AgentActionStep
import com.example.data.MemoryCategory
import com.example.data.SaraRepository
import com.example.service.OrionNotificationService
import com.example.service.SaraAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini Live real-time function declarations & executor ported from Orion and unified with
 * ActionCoordinator, OrionSafety, SaraAccessibilityService, and OrionNotificationService.
 */
class OrionLiveTools(
    private val scope: CoroutineScope,
    private val repository: SaraRepository,
    private val coordinator: ActionCoordinator,
    private val onStartScreenView: () -> Unit,
    private val onStopScreenView: () -> Unit,
    private val onLogMessage: (String) -> Unit
) {
    private val executor get() = coordinator.executor

    @Volatile
    private var pendingConfirmAction: (() -> ActionResult)? = null

    @Volatile
    private var pendingConfirmLabel: String = ""

    fun declarations(): JSONArray = JSONArray().apply {
        put(tool("set_flashlight", "Turn device flashlight on or off", obj("state" to str("on or off")), "state"))
        put(tool("set_alarm", "Set an alarm", obj("time" to str("HH:MM 24h"), "label" to str("Optional label")), "time"))
        put(tool("set_timer", "Start a countdown timer", obj("seconds" to str("Duration in seconds"), "label" to str("Optional label")), "seconds"))
        put(tool("volume", "Adjust media volume", obj("direction" to str("up, down, mute, or max")), "direction"))
        put(
            tool(
                "calendar_event",
                "Open calendar to create an event",
                obj(
                    "title" to str("Event title"),
                    "description" to str("Optional details"),
                    "start_time_iso" to str("ISO time yyyy-MM-ddTHH:mm")
                ),
                "title"
            )
        )
        put(tool("open_app", "Open an installed app (excluding banking/wallet/password apps)", obj("name" to str("App name")), "name"))
        put(tool("list_apps", "List non-sensitive installed launcher app names", obj()))
        put(tool("youtube_search", "Search or play on YouTube", obj("query" to str("Search query")), "query"))
        put(tool("web_search", "Open Google web search in browser", obj("query" to str("Search query")), "query"))
        put(tool("call_contact", "Stage a phone call — requires user yes/no confirmation via confirm_action", obj("target" to str("Contact name or phone number")), "target"))
        put(tool("send_sms", "Stage an SMS message — requires user yes/no confirmation via confirm_action", obj("target" to str("Contact name or phone number"), "message" to str("SMS text")), "target", "message"))
        put(tool("whatsapp_message", "Stage a WhatsApp message — requires user yes/no confirmation via confirm_action", obj("target" to str("Contact name or phone number"), "message" to str("Message text")), "target", "message"))
        put(tool("confirm_action", "Execute the previously staged call, SMS, or WhatsApp message after user clearly said yes", obj()))
        put(tool("cancel_action", "Cancel any staged call, SMS, or WhatsApp action", obj()))
        put(tool("read_screen", "Read visible non-sensitive text on the current screen (OTPs redacted)", obj()))
        put(tool("tap", "Tap a non-risky button or text visible on screen", obj("label" to str("Button text or description")), "label"))
        put(tool("type_text", "Type text into the focused non-password input field", obj("text" to str("Text to type")), "text"))
        put(tool("scroll", "Scroll the current screen up or down", obj("direction" to str("down or up")), "direction"))
        put(tool("go_back", "Press the Android Back button", obj()))
        put(tool("close_app", "Return to Android Home screen", obj()))
        put(tool("start_screen_view", "Start streaming live screenshots to see what is on screen", obj()))
        put(tool("stop_screen_view", "Stop live screenshot streaming", obj()))
        put(tool("read_notifications", "Read recent non-sensitive notifications aloud (banking hidden, OTPs masked)", obj()))
        put(tool("remember", "Save a safe user preference or fact (never passwords, PINs, or OTPs)", obj("title" to str("Short title"), "fact" to str("Fact to remember")), "fact"))
        put(tool("forget_all", "Delete all saved memories after user explicitly requests it", obj()))
        put(tool("open_camera", "Open the device camera app", obj()))
        put(tool("take_selfie", "Open the front-facing selfie camera", obj()))
        put(tool("stay_silent", "Stay silent when hearing background TV, noise, or unrelated speech", obj()))
        put(tool("go_to_sleep", "End the live voice session when user says goodbye or stop listening", obj()))
    }

    fun execute(name: String, args: JSONObject, reply: (JSONObject) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val resultJson = when (name) {
                "set_flashlight" -> fromResult(executor.setFlashlight(args.optString("state", "on")))
                "set_alarm" -> fromResult(executor.setAlarm(args.optString("time"), args.optString("label")))
                "set_timer" -> fromResult(executor.setTimer(args.optString("seconds", "60"), args.optString("label")))
                "volume" -> fromResult(executor.adjustVolume(args.optString("direction", "up")))
                "calendar_event" -> fromResult(
                    executor.createCalendarEvent(
                        title = args.optString("title"),
                        description = args.optString("description"),
                        startTimeIso = args.optString("start_time_iso")
                    )
                )
                "open_app" -> fromResult(executor.openAppByName(args.optString("name")))
                "list_apps" -> {
                    val apps = executor.listInstalledApps(80)
                    JSONObject().put("ok", true).put("apps", JSONArray(apps))
                }
                "youtube_search" -> fromResult(executor.playYouTube(args.optString("query")))
                "web_search" -> fromResult(executor.searchBrowser(args.optString("query")))
                "call_contact" -> {
                    val target = args.optString("target").trim()
                    val (displayName, phone) = executor.resolveContactOrNumber(target)
                    if (phone.isNullOrBlank() || !OrionSafety.isDialableNumber(phone)) {
                        JSONObject().put("ok", false).put("error", "No valid dialable number for '$target'")
                    } else {
                        pendingConfirmLabel = "Call $displayName ($phone)"
                        pendingConfirmAction = { executor.placeCall(phone) }
                        JSONObject()
                            .put("ok", false)
                            .put("needs_confirmation", true)
                            .put("summary", pendingConfirmLabel)
                            .put("instruction", "Read back the recipient and phone number to the user and ask yes/no before calling confirm_action.")
                    }
                }
                "send_sms" -> {
                    val target = args.optString("target").trim()
                    val message = args.optString("message").trim()
                    val (displayName, phone) = executor.resolveContactOrNumber(target)
                    if (!phone.isNullOrBlank() && !OrionSafety.isDialableNumber(phone)) {
                        JSONObject().put("ok", false).put("error", "Unsafe SMS target")
                    } else {
                        pendingConfirmLabel = "SMS to $displayName${if (!phone.isNullOrBlank()) " ($phone)" else ""}: \"$message\""
                        pendingConfirmAction = { executor.sendSms(phone ?: target, message) }
                        JSONObject()
                            .put("ok", false)
                            .put("needs_confirmation", true)
                            .put("summary", pendingConfirmLabel)
                            .put("instruction", "Read back recipient and message and ask yes/no before calling confirm_action.")
                    }
                }
                "whatsapp_message" -> {
                    val target = args.optString("target").trim()
                    val message = args.optString("message").trim()
                    val (displayName, phone) = executor.resolveContactOrNumber(target)
                    pendingConfirmLabel = "WhatsApp to $displayName${if (!phone.isNullOrBlank()) " ($phone)" else ""}: \"$message\""
                    pendingConfirmAction = { executor.sendWhatsApp(phone ?: target, message) }
                    JSONObject()
                        .put("ok", false)
                        .put("needs_confirmation", true)
                        .put("summary", pendingConfirmLabel)
                        .put("instruction", "Read back recipient and message and ask yes/no before calling confirm_action.")
                }
                "confirm_action" -> {
                    val action = pendingConfirmAction
                    val label = pendingConfirmLabel
                    pendingConfirmAction = null
                    pendingConfirmLabel = ""
                    if (action == null) {
                        JSONObject().put("ok", false).put("error", "No pending action to confirm")
                    } else {
                        val res = action()
                        repository.logAction(ActionType.OPEN_APP, "$label -> ${res.detail}", if (res.success) "confirmed" else "failed")
                        fromResult(res)
                    }
                }
                "cancel_action" -> {
                    val had = pendingConfirmAction != null
                    pendingConfirmAction = null
                    pendingConfirmLabel = ""
                    JSONObject().put("ok", true).put("cancelled", had)
                }
                "read_screen" -> {
                    val text = SaraAccessibilityService.getCurrentScreenText(2400)
                    if (text == null) {
                        JSONObject().put("ok", false).put("error", "Accessibility service is off or screen is empty")
                    } else {
                        JSONObject().put("ok", true).put("screen_text", text)
                    }
                }
                "tap" -> {
                    val (ok, detail) = SaraAccessibilityService.tapByLabel(args.optString("label"))
                    JSONObject().put("ok", ok).put("detail", detail)
                }
                "type_text" -> {
                    val (ok, detail) = SaraAccessibilityService.typeText(args.optString("text"))
                    JSONObject().put("ok", ok).put("detail", detail)
                }
                "scroll" -> {
                    val down = args.optString("direction", "down").lowercase() != "up"
                    val (ok, detail) = SaraAccessibilityService.performScroll(down)
                    JSONObject().put("ok", ok).put("detail", detail)
                }
                "go_back" -> {
                    val (ok, detail) = SaraAccessibilityService.goBack()
                    JSONObject().put("ok", ok).put("detail", detail)
                }
                "close_app" -> {
                    val (ok, detail) = SaraAccessibilityService.goHome()
                    JSONObject().put("ok", ok).put("detail", detail)
                }
                "start_screen_view" -> {
                    if (!SaraAccessibilityService.isRunning) {
                        JSONObject().put("ok", false).put("error", "Enable Accessibility Service in Settings for zero-popup screen viewing")
                    } else {
                        onStartScreenView()
                        JSONObject().put("ok", true).put("detail", "Live screen viewing started")
                    }
                }
                "stop_screen_view" -> {
                    onStopScreenView()
                    JSONObject().put("ok", true).put("detail", "Live screen viewing stopped")
                }
                "read_notifications" -> {
                    if (!OrionNotificationService.isConnected) {
                        JSONObject().put("ok", false).put("error", "Notification Access is not enabled in Settings")
                    } else {
                        val notes = OrionNotificationService.readActiveNotifications(10)
                        JSONObject()
                            .put("ok", true)
                            .put("count", notes.size)
                            .put("notifications", JSONArray(notes))
                    }
                }
                "remember" -> {
                    val fact = args.optString("fact").trim()
                    val title = args.optString("title").trim().ifBlank { fact.take(28) }
                    if (fact.isBlank()) {
                        JSONObject().put("ok", false).put("error", "Empty memory")
                    } else if (OrionSafety.containsSecretForMemory("$title $fact")) {
                        JSONObject().put("ok", false).put("error", "Refused to save passwords, PINs, OTPs, or long numeric codes")
                    } else {
                        val saved = repository.saveMemory(title, fact, MemoryCategory.FACT)
                        if (saved) {
                            repository.logAction(ActionType.SAVE_MEMORY, title, "executed")
                            JSONObject().put("ok", true).put("saved", title)
                        } else {
                            JSONObject().put("ok", false).put("error", "Blocked sensitive data")
                        }
                    }
                }
                "forget_all" -> {
                    repository.clearMemories()
                    JSONObject().put("ok", true).put("detail", "All memories cleared")
                }
                "open_camera" -> fromResult(executor.openCamera(frontFacing = false))
                "take_selfie" -> fromResult(executor.openCamera(frontFacing = true))
                else -> {
                    // Attempt fallback through ActionCoordinator for unknown mappings
                    val mapped = coordinator.executeStep(AgentActionStep(ActionType.NONE))
                    JSONObject().put("ok", mapped?.success ?: false).put("error", "Unknown tool: $name")
                }
            }
            onLogMessage("$name -> ${resultJson.optString("detail").ifBlank { resultJson.optString("error").ifBlank { if (resultJson.optBoolean("ok")) "OK" else "Pending" } }}")
            reply(resultJson)
        }
    }

    private fun fromResult(res: ActionResult): JSONObject =
        JSONObject()
            .put("ok", res.success)
            .put(if (res.success) "detail" else "error", res.detail)

    private fun str(desc: String): JSONObject =
        JSONObject().put("type", "STRING").put("description", desc)

    private fun obj(vararg fields: Pair<String, JSONObject>): JSONObject =
        JSONObject().apply { fields.forEach { (k, v) -> put(k, v) } }

    private fun tool(
        name: String,
        description: String,
        properties: JSONObject,
        vararg required: String
    ): JSONObject = JSONObject()
        .put("name", name)
        .put("description", description)
        .put(
            "parameters",
            JSONObject()
                .put("type", "OBJECT")
                .put("properties", properties)
                .apply {
                    if (required.isNotEmpty()) {
                        put("required", JSONArray().apply { required.forEach { put(it) } })
                    }
                }
        )
}
