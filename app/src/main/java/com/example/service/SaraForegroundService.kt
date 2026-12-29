package com.example.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.SaraApp
import com.example.actions.ActionCoordinator
import com.example.actions.DeviceContextProvider
import com.example.actions.PermissionHelper
import com.example.ai.MultiProviderAiClient
import com.example.data.ActionType
import com.example.data.AppLanguage
import com.example.data.ConfirmationMode
import com.example.data.SaraRepository
import com.example.data.ScreenVisionMode
import com.example.voice.VoiceEngine
import com.example.voice.WakeWordController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Keeps Sara's edge-docked floating capsule alive over any app, reuses a single MediaProjection
 * VirtualDisplay for Android 14+ Screen Vision, and executes voice commands via shared singletons.
 */
class SaraForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var repository: SaraRepository
    private lateinit var aiClient: MultiProviderAiClient
    private lateinit var actionCoordinator: ActionCoordinator
    private lateinit var voiceEngine: VoiceEngine
    private lateinit var wakeWordController: WakeWordController
    private lateinit var capsule: FloatingCapsuleController

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureWidth = 0
    private var captureHeight = 0

    private var isVisionPaused = false
    private var stoppedByUser = false
    private var currentLanguage = AppLanguage.ENGLISH

    override fun onCreate() {
        super.onCreate()
        val app = application as SaraApp
        repository = app.repository
        aiClient = app.aiClient
        actionCoordinator = app.actionCoordinator
        voiceEngine = app.voiceEngine

        wakeWordController = WakeWordController(this) { trailingCommand ->
            scope.launch {
                val prefs = repository.preferences.first()
                voiceEngine.pulseHaptic(prefs.hapticFeedback, strong = true)
                if (trailingCommand.isNotBlank()) {
                    processBackgroundQuery(trailingCommand)
                } else {
                    triggerVoiceQueryFromOverlay()
                }
            }
        }

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        capsule = FloatingCapsuleController(
            context = this,
            windowManager = wm,
            onMicClick = { triggerVoiceQueryFromOverlay() },
            onVisionClick = { toggleScreenVisionFromOverlay() },
            onPauseVisionClick = { toggleVisionPause() },
            onOpenAppClick = {
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openIntent)
            },
            onCloseClick = { stopByUser() }
        )

        createNotificationChannel()
        startForegroundSafe(includeProjection = false, includeMic = false)
        isRunning.value = true

        scope.launch {
            val prefs = repository.preferences.first()
            currentLanguage = prefs.language
            if (PermissionHelper.hasOverlayPermission(this@SaraForegroundService)) {
                capsule.show(prefs.language, startExpanded = false)
            }
            refreshNotification()
            if (prefs.wakeWordEnabled && PermissionHelper.hasMicPermission(this@SaraForegroundService)) {
                startForegroundSafe(includeProjection = isVisionActive.value, includeMic = true)
                wakeWordController.start(prefs.language)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopByUser()
                return START_NOT_STICKY
            }
            ACTION_ENABLE_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                @Suppress("DEPRECATION")
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultCode != 0 && data != null) {
                    startProjection(resultCode, data)
                }
            }
            ACTION_DISABLE_PROJECTION -> {
                stopProjection()
            }
            ACTION_SPEAK_NOW -> {
                if (PermissionHelper.hasOverlayPermission(this)) {
                    capsule.show(currentLanguage, startExpanded = true)
                }
                triggerVoiceQueryFromOverlay()
            }
            ACTION_SHOW_CAPSULE -> {
                if (PermissionHelper.hasOverlayPermission(this)) {
                    if (!capsule.isShowing()) {
                        capsule.show(currentLanguage, startExpanded = true)
                    } else {
                        capsule.recenter()
                    }
                } else {
                    Toast.makeText(
                        this,
                        if (currentLanguage == AppLanguage.BENGALI) {
                            "আগে সেটিংস থেকে 'Display over other apps' অনুমতি দিন।"
                        } else {
                            "Allow 'Display over other apps' in Settings first."
                        },
                        Toast.LENGTH_LONG
                    ).show()
                    PermissionHelper.openOverlaySettings(this)
                }
            }
            ACTION_TOGGLE_VISION -> toggleScreenVisionFromOverlay()
            ACTION_REFRESH_WAKE_WORD -> syncWakeWordAndLanguage()
            else -> {
                stoppedByUser = false
                if (PermissionHelper.hasOverlayPermission(this)) {
                    capsule.show(currentLanguage, startExpanded = false)
                }
                syncWakeWordAndLanguage()
            }
        }
        return START_STICKY
    }

    private fun stopByUser() {
        stoppedByUser = true
        scope.launch { repository.preferencesRepo.setFloatingEnabled(false) }
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!stoppedByUser) {
            scheduleRestartAlarm()
        }
    }

    private fun scheduleRestartAlarm() {
        runCatching {
            val restartIntent = Intent(this, SaraRestartReceiver::class.java).apply {
                setPackage(packageName)
                action = SaraBootReceiverActions.ACTION_RESTART_SERVICE
            }
            val pi = PendingIntent.getBroadcast(
                this,
                1009,
                restartIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val am = getSystemService(AlarmManager::class.java)
            am?.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 1800L,
                pi
            )
        }
    }

    private fun startForegroundSafe(includeProjection: Boolean, includeMic: Boolean = false) {
        val notification = buildNotification(isVisionActive.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (includeMic && PermissionHelper.hasMicPermission(this)) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (includeProjection) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            val ok = runCatching { startForeground(NOTIFICATION_ID, notification, types) }.isSuccess
            if (!ok) {
                runCatching {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                }.onFailure {
                    runCatching { startForeground(NOTIFICATION_ID, notification) }
                }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var types = 0
            if (includeMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && PermissionHelper.hasMicPermission(this)) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (includeProjection) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            if (types != 0) {
                runCatching { startForeground(NOTIFICATION_ID, notification, types) }
                    .onFailure { runCatching { startForeground(NOTIFICATION_ID, notification) } }
            } else {
                runCatching { startForeground(NOTIFICATION_ID, notification) }
            }
        } else {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(visionOn: Boolean): Notification {
        val bn = currentLanguage == AppLanguage.BENGALI
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply { addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val speakIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, SaraForegroundService::class.java).apply { action = ACTION_SPEAK_NOW },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val showBarIntent = PendingIntent.getService(
            this,
            4,
            Intent(this, SaraForegroundService::class.java).apply { action = ACTION_SHOW_CAPSULE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, SaraForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = if (bn) "Orion প্রস্তুত আছে" else getString(R.string.notification_title_active)
        val text = when {
            visionOn && bn -> "স্ক্রিন ভিশন চালু আছে।"
            visionOn -> getString(R.string.notification_text_vision)
            bn -> "পাশের আইকনে ট্যাপ করে কথা বলুন।"
            else -> getString(R.string.notification_text_idle)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, if (bn) "বলুন" else "Speak", speakIntent)
            .addAction(0, if (bn) "ক্যাপসুল" else "Capsule", showBarIntent)
            .addAction(0, if (bn) "বন্ধ" else "Stop", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun refreshNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(isVisionActive.value))
    }

    private fun toggleScreenVisionFromOverlay() {
        val bn = currentLanguage == AppLanguage.BENGALI
        if (isVisionActive.value) {
            stopProjection()
            capsule.showMiniReply(if (bn) "স্ক্রিন শেয়ার বন্ধ হয়েছে।" else "Screen Share turned off.")
        } else {
            val consentIntent = Intent(this, ScreenCaptureConsentActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(consentIntent)
        }
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        startForegroundSafe(includeProjection = true, includeMic = PermissionHelper.hasMicPermission(this))
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = manager.getMediaProjection(resultCode, data) ?: return
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                super.onStop()
                stopProjection()
            }
        }, mainHandler)

        // Create a single VirtualDisplay + ImageReader per projection session (Android 14+ requirement)
        val metrics = resources.displayMetrics
        captureWidth = metrics.widthPixels.coerceAtMost(720)
        val scale = captureWidth.toFloat() / metrics.widthPixels.coerceAtLeast(1)
        captureHeight = (metrics.heightPixels * scale).toInt().coerceAtLeast(1)

        val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        imageReader = reader
        mediaProjection = projection
        virtualDisplay = projection.createVirtualDisplay(
            "OrionVision",
            captureWidth,
            captureHeight,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )

        isVisionActive.value = true
        isVisionPaused = false
        capsule.setStatus("Orion • Vision", busy = false, visionActive = true)
        refreshNotification()

        scope.launch {
            repository.preferencesRepo.setScreenVisionEnabled(true)
        }
        capsule.showMiniReply(
            if (currentLanguage == AppLanguage.BENGALI) {
                "স্ক্রিন শেয়ার চালু হয়েছে। স্ক্রিন সম্পর্কে জানতে বলুন বাটনে ট্যাপ করুন।"
            } else {
                "Screen Share active. Tap Mic to ask about what is on your screen."
            }
        )
    }

    private fun stopProjection() {
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { mediaProjection?.stop() }
        virtualDisplay = null
        imageReader = null
        mediaProjection = null
        isVisionActive.value = false
        isVisionPaused = false
        capsule.setStatus("Orion", busy = false, visionActive = false)
        refreshNotification()
        scope.launch {
            repository.preferencesRepo.setScreenVisionEnabled(false)
        }
    }

    private suspend fun captureScreenJpegBase64(): String? = withContext(Dispatchers.IO) {
        // 1) Prefer Orion's zero-popup Android 11+ Accessibility screenshot when enabled
        if (SaraAccessibilityService.isRunning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val axShot = kotlinx.coroutines.suspendCancellableCoroutine<String?> { cont ->
                SaraAccessibilityService.takeScreenshotBase64 { result ->
                    if (cont.isActive) cont.resumeWith(Result.success(result))
                }
            }
            if (!axShot.isNullOrBlank()) return@withContext axShot
        }
        // 2) Fallback to active MediaProjection VirtualDisplay
        val reader = imageReader ?: return@withContext null
        if (mediaProjection == null || virtualDisplay == null || captureWidth <= 0 || captureHeight <= 0) {
            return@withContext null
        }

        var image = reader.acquireLatestImage()
        if (image == null) {
            delay(180L)
            image = reader.acquireLatestImage()
        }
        val acquired = image ?: return@withContext null

        try {
            val plane = acquired.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * captureWidth
            val rawBitmap = Bitmap.createBitmap(
                captureWidth + rowPadding / pixelStride,
                captureHeight,
                Bitmap.Config.ARGB_8888
            )
            rawBitmap.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, captureWidth, captureHeight)
            val stream = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, 70, stream)
            rawBitmap.recycle()
            cropped.recycle()
            Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        } finally {
            acquired.close()
        }
    }

    private fun toggleVisionPause() {
        val bn = currentLanguage == AppLanguage.BENGALI
        if (!isVisionActive.value) {
            capsule.showMiniReply(if (bn) "স্ক্রিন শেয়ার এখন বন্ধ আছে।" else "Screen Share is currently off.")
            return
        }
        isVisionPaused = !isVisionPaused
        capsule.setStatus(
            label = when {
                isVisionPaused -> if (bn) "Orion • বিরতি" else "Orion • Paused"
                else -> "Orion • Vision"
            },
            busy = false,
            visionActive = !isVisionPaused
        )
        capsule.showMiniReply(
            when {
                isVisionPaused && bn -> "প্রাইভেসির জন্য স্ক্রিন শেয়ার পজ করা হয়েছে।"
                isVisionPaused -> "Screen Share paused for privacy."
                bn -> "স্ক্রিন শেয়ার আবার চালু হয়েছে।"
                else -> "Screen Share resumed."
            }
        )
    }

    private fun syncWakeWordAndLanguage() {
        scope.launch {
            val prefs = repository.preferences.first()
            currentLanguage = prefs.language
            capsule.applyLanguage(prefs.language)
            refreshNotification()
            if (prefs.wakeWordEnabled && PermissionHelper.hasMicPermission(this@SaraForegroundService)) {
                startForegroundSafe(includeProjection = isVisionActive.value, includeMic = true)
                wakeWordController.start(prefs.language)
            } else {
                wakeWordController.stop()
            }
        }
    }

    private fun triggerVoiceQueryFromOverlay() {
        if (!PermissionHelper.hasMicPermission(this)) {
            capsule.showMiniReply(
                if (currentLanguage == AppLanguage.BENGALI) {
                    "আগে Orion অ্যাপ থেকে মাইক্রোফোন পারমিশন দিন।"
                } else {
                    "Grant Microphone permission in Orion first."
                }
            )
            return
        }
        startForegroundSafe(includeProjection = isVisionActive.value, includeMic = true)
        wakeWordController.pause()
        scope.launch {
            val prefs = repository.preferences.first()
            currentLanguage = prefs.language
            voiceEngine.pulseHaptic(prefs.hapticFeedback)
            capsule.setStatus(
                if (prefs.language == AppLanguage.BENGALI) "শুনছি..." else "Listening...",
                busy = true,
                visionActive = isVisionActive.value
            )
            voiceEngine.startListening(
                language = prefs.language,
                fastTurnTaking = true,
                onResult = { spokenText ->
                    processBackgroundQuery(spokenText)
                },
                onError = { err ->
                    capsule.setStatus(
                        if (isVisionActive.value) "Orion • Vision" else "Orion",
                        busy = false,
                        visionActive = isVisionActive.value
                    )
                    capsule.showMiniReply(err)
                    if (prefs.wakeWordEnabled) wakeWordController.resume(prefs.language)
                }
            )
        }
    }

    private fun processBackgroundQuery(query: String) {
        scope.launch {
            val prefs = repository.preferences.first()
            val bn = prefs.language == AppLanguage.BENGALI
            val allConfigs = repository.providerConfigs.value
            if (allConfigs.values.none { it.isConfigured }) {
                capsule.showMiniReply(
                    if (bn) {
                        "Orion AI ভল্টে আপনার ${prefs.activeProvider.displayName} API কি যুক্ত করুন।"
                    } else {
                        "Add your ${prefs.activeProvider.displayName} API key in Orion AI Vault."
                    }
                )
                capsule.setStatus("Orion", busy = false, visionActive = isVisionActive.value)
                if (prefs.wakeWordEnabled) wakeWordController.resume(prefs.language)
                return@launch
            }
            capsule.setStatus(
                if (bn) "ভাবছি..." else "Thinking...",
                busy = true,
                visionActive = isVisionActive.value
            )

            val useVisionNow = isVisionActive.value && !isVisionPaused
            val screenText = if (useVisionNow &&
                (prefs.screenVisionMode == ScreenVisionMode.TEXT_ONLY || prefs.screenVisionMode == ScreenVisionMode.AUTO)
            ) {
                SaraAccessibilityService.getCurrentScreenText()
            } else null

            val shouldCaptureImage = useVisionNow && when (prefs.screenVisionMode) {
                ScreenVisionMode.FULL_IMAGE -> true
                ScreenVisionMode.TEXT_ONLY -> false
                ScreenVisionMode.AUTO -> screenText.isNullOrBlank() || screenText.length < 40
            }

            val screenshotB64 = if (shouldCaptureImage) captureScreenJpegBase64() else null
            val promptWithContext = if (!screenText.isNullOrBlank()) {
                "$query\n\nVisible screen text:\n$screenText"
            } else query

            val memories = repository.getRelevantMemories(query)
            val history = repository.getRecentMessagesContext()
            val deviceContext = DeviceContextProvider.buildLiveContext(this@SaraForegroundService)
            repository.appendMessage("user", query, hasScreenAttached = screenshotB64 != null || !screenText.isNullOrBlank())

            val result = aiClient.askWithFallback(
                preferredProvider = prefs.activeProvider,
                priorityOrder = prefs.fallbackPriority,
                allConfigs = allConfigs,
                language = prefs.language,
                userPrompt = promptWithContext,
                memories = memories,
                history = history,
                imageBase64Jpeg = screenshotB64,
                liveDeviceContext = deviceContext,
                onModelsDiscovered = { provider, models, best ->
                    repository.keyVault.updateDiscoveredModels(provider, models, best)
                },
                onTryingFallback = { fallbackProvider, _ ->
                    capsule.setStatus(
                        if (bn) "চেষ্টা করছি: ${fallbackProvider.displayName}..." else "Trying ${fallbackProvider.displayName}...",
                        busy = true,
                        visionActive = isVisionActive.value
                    )
                }
            )

            capsule.setStatus(
                label = when {
                    isVisionPaused -> if (bn) "Orion • বিরতি" else "Orion • Paused"
                    isVisionActive.value -> "Orion • Vision"
                    else -> "Orion"
                },
                busy = false,
                visionActive = isVisionActive.value && !isVisionPaused
            )

            result.onSuccess { outcome ->
                val reply = outcome.reply
                val steps = reply.steps
                val badgeParts = buildList {
                    add("${outcome.usedProvider.displayName} (${outcome.usedModel})")
                    if (outcome.usedFallback) add("Fallback")
                    if (steps.size > 1) add("${steps.size} steps")
                }
                repository.appendMessage(
                    role = "assistant",
                    text = reply.spokenReply,
                    providerName = badgeParts.joinToString(" • ")
                )
                capsule.showMiniReply(reply.spokenReply)
                if (prefs.autoSpeak) {
                    voiceEngine.speak(
                        text = reply.spokenReply,
                        language = prefs.language,
                        speechRate = prefs.speechRate,
                        voiceMode = prefs.voiceProviderMode,
                        voiceName = prefs.selectedVoiceName,
                        stylePrompt = prefs.voiceStylePrompt,
                        configs = allConfigs
                    )
                }
                val allowDirect = prefs.confirmationMode == ConfirmationMode.DIRECT
                for (step in steps) {
                    val needsConfirm = step.actionType in listOf(
                        ActionType.CALL, ActionType.WHATSAPP, ActionType.SMS
                    ) && !allowDirect
                    if (needsConfirm) {
                        capsule.showMiniReply(
                            if (bn) {
                                "${step.target} কনফার্ম করতে Orion অ্যাপ খুলুন (Ask First চালু আছে)।"
                            } else {
                                "Open Orion to confirm ${step.actionType.id} to ${step.target} (Ask First is enabled)."
                            }
                        )
                    } else {
                        actionCoordinator.executeStep(step, confirmed = false)
                    }
                }
            }.onFailure { err ->
                capsule.showMiniReply(err.message ?: if (bn) "রিকোয়েস্ট সম্পন্ন হয়নি।" else "Request failed.")
            }

            if (prefs.wakeWordEnabled) {
                mainHandler.postDelayed({ wakeWordController.resume(prefs.language) }, 2200L)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning.value = false
        wakeWordController.stop()
        stopProjection()
        // Shared VoiceEngine belongs to SaraApp — stop active audio instead of shutting it down
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()
        mainHandler.removeCallbacksAndMessages(null)
        capsule.remove()
        if (!stoppedByUser) {
            scheduleRestartAlarm()
        }
        scope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.example.sara.ACTION_START"
        const val ACTION_STOP = "com.example.sara.ACTION_STOP"
        const val ACTION_SPEAK_NOW = "com.example.sara.ACTION_SPEAK_NOW"
        const val ACTION_SHOW_CAPSULE = "com.example.sara.ACTION_SHOW_CAPSULE"
        const val ACTION_TOGGLE_VISION = "com.example.sara.ACTION_TOGGLE_VISION"
        const val ACTION_REFRESH_WAKE_WORD = "com.example.sara.ACTION_REFRESH_WAKE_WORD"
        const val ACTION_ENABLE_PROJECTION = "com.example.sara.ACTION_ENABLE_PROJECTION"
        const val ACTION_DISABLE_PROJECTION = "com.example.sara.ACTION_DISABLE_PROJECTION"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "sara_assistant_channel"
        private const val NOTIFICATION_ID = 1007

        val isRunning = MutableStateFlow(false)
        val isVisionActive = MutableStateFlow(false)
    }
}
