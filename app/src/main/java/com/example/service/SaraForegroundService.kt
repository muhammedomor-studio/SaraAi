package com.example.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.widget.Toast
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.TextUtils
import android.util.Base64
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.SaraApp
import com.example.actions.DeviceActionExecutor
import com.example.actions.DeviceContextProvider
import com.example.actions.PermissionHelper
import com.example.ai.MultiProviderAiClient
import com.example.data.ActionType
import com.example.data.AppLanguage
import com.example.data.ConfirmationMode
import com.example.data.MemoryCategory
import com.example.data.SaraRepository
import com.example.data.ScreenVisionMode
import com.example.voice.VoiceEngine
import com.example.voice.WakeWordController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Keeps Sara's floating top capsule alive over any app, handles on-demand MediaProjection
 * screen capture for Vision queries, and executes background voice commands directly.
 */
class SaraForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var windowManager: WindowManager
    private lateinit var repository: SaraRepository
    private lateinit var actionExecutor: DeviceActionExecutor
    private lateinit var voiceEngine: VoiceEngine
    private lateinit var wakeWordController: WakeWordController
    private val aiClient = MultiProviderAiClient()

    private var capsuleRoot: LinearLayout? = null
    private var capsuleParams: WindowManager.LayoutParams? = null
    private var statusLabel: TextView? = null
    private var replyCard: LinearLayout? = null
    private var replyText: TextView? = null
    private var expandedRow: LinearLayout? = null
    private var isExpanded = false
    private var isVisionPaused = false

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var stoppedByUser = false

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val app = application as SaraApp
        repository = app.repository
        actionExecutor = DeviceActionExecutor(this)
        voiceEngine = VoiceEngine(this)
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

        createNotificationChannel()
        startForegroundSafe(includeProjection = false)
        isRunning.value = true

        if (PermissionHelper.hasOverlayPermission(this)) {
            showFloatingCapsule()
        }
        syncWakeWordState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stoppedByUser = true
                scope.launch { repository.preferencesRepo.setFloatingEnabled(false) }
                stopSelf()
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
                if (capsuleRoot == null && PermissionHelper.hasOverlayPermission(this)) {
                    showFloatingCapsule()
                }
                triggerVoiceQueryFromOverlay()
            }
            ACTION_SHOW_CAPSULE -> {
                if (PermissionHelper.hasOverlayPermission(this)) {
                    if (capsuleRoot == null) {
                        showFloatingCapsule()
                    } else {
                        capsuleParams?.let { p ->
                            p.x = 0
                            p.y = dp(10)
                            runCatching { windowManager.updateViewLayout(capsuleRoot, p) }
                        }
                        capsuleRoot?.visibility = View.VISIBLE
                    }
                } else {
                    Toast.makeText(this, "Allow 'Display over other apps' in Settings first.", Toast.LENGTH_LONG).show()
                    PermissionHelper.openOverlaySettings(this)
                }
            }
            ACTION_TOGGLE_VISION -> {
                toggleScreenVisionFromOverlay()
            }
            ACTION_REFRESH_WAKE_WORD -> {
                syncWakeWordState()
            }
            else -> {
                stoppedByUser = false
                if (PermissionHelper.hasOverlayPermission(this)) {
                    if (capsuleRoot == null) {
                        showFloatingCapsule()
                    } else {
                        capsuleRoot?.visibility = View.VISIBLE
                    }
                }
                syncWakeWordState()
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!stoppedByUser) {
            scheduleRestartAlarm()
        }
    }

    private fun scheduleRestartAlarm() {
        runCatching {
            val restartIntent = Intent(this, SaraBootReceiver::class.java).apply {
                action = SaraBootReceiver.ACTION_RESTART_SERVICE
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
                // Always fall back cleanly to SPECIAL_USE so background/tile launches never crash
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
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(getString(R.string.notification_title_active))
            .setContentText(
                getString(if (visionOn) R.string.notification_text_vision else R.string.notification_text_idle)
            )
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "Speak", speakIntent)
            .addAction(0, "Capsule", showBarIntent)
            .addAction(0, "Stop", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun refreshNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(isVisionActive.value))
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()

    private fun showFloatingCapsule() {
        if (capsuleRoot != null) return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        // Top sleek dynamic capsule
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#E6111827"))
                setStroke(dp(1), Color.parseColor("#403B5BDB"))
            }
            elevation = dp(10).toFloat()
        }

        val logoView = ImageView(this).apply {
            setImageResource(R.drawable.sara_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
            }
            clipToOutline = true
        }
        pill.addView(logoView, LinearLayout.LayoutParams(dp(30), dp(30)))

        val label = TextView(this).apply {
            text = "Sara"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(8), 0, dp(8), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusLabel = label
        pill.addView(label)

        // Quick Mic button on collapsed pill
        val micBtn = buildCircleIconButton(
            text = "Mic",
            bgHex = "#3B5BDB"
        ) {
            triggerVoiceQueryFromOverlay()
        }
        pill.addView(micBtn, LinearLayout.LayoutParams(dp(44), dp(30)).apply { marginEnd = dp(4) })

        // Quick Vision toggle on collapsed pill
        val eyeBtn = buildCircleIconButton(
            text = "Eye",
            bgHex = "#1E293B"
        ) {
            toggleScreenVisionFromOverlay()
        }
        pill.addView(eyeBtn, LinearLayout.LayoutParams(dp(44), dp(30)))

        // Expanded actions bar
        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#EB161D2B"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
        }
        actionsRow.addView(buildActionChip("Speak") { triggerVoiceQueryFromOverlay() })
        actionsRow.addView(buildActionChip("Vision") { toggleScreenVisionFromOverlay() })
        actionsRow.addView(buildActionChip("Pause") { toggleVisionPause() })
        actionsRow.addView(buildActionChip("Open") {
            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(openIntent)
        })
        actionsRow.addView(buildActionChip("Close") { stopSelf() })
        expandedRow = actionsRow

        // Mini floating response card
        val rCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#F5FFFFFF"))
                setStroke(dp(1), Color.parseColor("#E5E9F2"))
            }
            elevation = dp(8).toFloat()
        }
        val rText = TextView(this).apply {
            setTextColor(Color.parseColor("#111827"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
        }
        replyText = rText
        rCard.addView(rText)
        rCard.setOnClickListener { rCard.visibility = View.GONE }
        replyCard = rCard

        container.addView(pill)
        container.addView(
            actionsRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        )
        container.addView(
            rCard,
            LinearLayout.LayoutParams(dp(270), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        )

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(10)
        }

        // Draggable pill + tap-to-expand gesture
        var initialX = 0
        var initialY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        pill.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    params.x = initialX + dx
                    params.y = (initialY + dy).coerceAtLeast(dp(4))
                    runCatching { windowManager.updateViewLayout(container, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.rawX - touchStartX) > dp(8) ||
                        abs(event.rawY - touchStartY) > dp(8)
                    if (!moved) {
                        isExpanded = !isExpanded
                        expandedRow?.visibility = if (isExpanded) View.VISIBLE else View.GONE
                    }
                    true
                }
                else -> false
            }
        }

        capsuleRoot = container
        capsuleParams = params
        runCatching {
            windowManager.addView(container, params)
        }.onFailure { err ->
            capsuleRoot = null
            Toast.makeText(
                this,
                "Floating capsule error: ${err.message ?: "Enable Display Over Apps"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun buildCircleIconButton(
        text: String,
        bgHex: String,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor(bgHex))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildActionChip(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#26FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun showMiniReply(message: String, autoHideMs: Long = 9000L) {
        mainHandler.post {
            replyText?.text = message
            replyCard?.visibility = View.VISIBLE
            mainHandler.removeCallbacks(hideReplyRunnable)
            mainHandler.postDelayed(hideReplyRunnable, autoHideMs)
        }
    }

    private val hideReplyRunnable = Runnable {
        replyCard?.visibility = View.GONE
    }

    private fun toggleScreenVisionFromOverlay() {
        if (isVisionActive.value) {
            stopProjection()
            showMiniReply("Screen Share turned off.")
        } else {
            val consentIntent = Intent(this, ScreenCaptureConsentActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(consentIntent)
        }
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        startForegroundSafe(includeProjection = true)
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = manager.getMediaProjection(resultCode, data) ?: return
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                super.onStop()
                stopProjection()
            }
        }, mainHandler)
        mediaProjection = projection
        isVisionActive.value = true
        statusLabel?.text = "Sara • Vision"
        refreshNotification()

        scope.launch {
            repository.preferencesRepo.setScreenVisionEnabled(true)
        }
        showMiniReply("Screen Share active. Tap Mic to ask about what is on your screen.")
    }

    private fun stopProjection() {
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { mediaProjection?.stop() }
        virtualDisplay = null
        imageReader = null
        mediaProjection = null
        isVisionActive.value = false
        statusLabel?.text = "Sara"
        refreshNotification()
        scope.launch {
            repository.preferencesRepo.setScreenVisionEnabled(false)
        }
    }

    private suspend fun captureScreenJpegBase64(): String? = withContext(Dispatchers.IO) {
        val projection = mediaProjection ?: return@withContext null
        val displayManager = getSystemService(DisplayManager::class.java)
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: return@withContext null
        val metrics = resources.displayMetrics
        val targetWidth = metrics.widthPixels.coerceAtMost(720)
        val scale = targetWidth.toFloat() / metrics.widthPixels.coerceAtLeast(1)
        val targetHeight = (metrics.heightPixels * scale).toInt().coerceAtLeast(1)
        val dpi = metrics.densityDpi

        val reader = ImageReader.newInstance(targetWidth, targetHeight, PixelFormat.RGBA_8888, 2)
        imageReader?.close()
        imageReader = reader
        virtualDisplay?.release()
        virtualDisplay = projection.createVirtualDisplay(
            "SaraVision",
            targetWidth,
            targetHeight,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )

        // Wait briefly for the compositor to deliver a frame
        Thread.sleep(220)
        val image = reader.acquireLatestImage() ?: return@withContext null
        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * targetWidth
            val rawBitmap = Bitmap.createBitmap(
                targetWidth + rowPadding / pixelStride,
                targetHeight,
                Bitmap.Config.ARGB_8888
            )
            rawBitmap.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, targetWidth, targetHeight)
            val stream = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, 70, stream)
            rawBitmap.recycle()
            cropped.recycle()
            Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        } finally {
            image.close()
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
        }
    }

    private fun toggleVisionPause() {
        if (!isVisionActive.value) {
            showMiniReply("Screen Share is currently off.")
            return
        }
        isVisionPaused = !isVisionPaused
        statusLabel?.text = when {
            isVisionPaused -> "Sara • Paused"
            isVisionActive.value -> "Sara • Vision"
            else -> "Sara"
        }
        showMiniReply(if (isVisionPaused) "Screen Share paused for privacy." else "Screen Share resumed.")
    }

    private fun syncWakeWordState() {
        scope.launch {
            val prefs = repository.preferences.first()
            if (prefs.wakeWordEnabled && PermissionHelper.hasMicPermission(this@SaraForegroundService)) {
                wakeWordController.start(prefs.language)
            } else {
                wakeWordController.stop()
            }
        }
    }

    private fun triggerVoiceQueryFromOverlay() {
        if (!PermissionHelper.hasMicPermission(this)) {
            showMiniReply("Grant Microphone permission in Sara first.")
            return
        }
        wakeWordController.pause()
        scope.launch {
            val prefs = repository.preferences.first()
            voiceEngine.pulseHaptic(prefs.hapticFeedback)
            statusLabel?.text = if (prefs.language == AppLanguage.BENGALI) "শুনছি..." else "Listening..."
            voiceEngine.startListening(
                language = prefs.language,
                onResult = { spokenText ->
                    processBackgroundQuery(spokenText)
                },
                onError = { err ->
                    statusLabel?.text = if (isVisionActive.value) "Sara • Vision" else "Sara"
                    showMiniReply(err)
                    if (prefs.wakeWordEnabled) wakeWordController.resume(prefs.language)
                }
            )
        }
    }

    private fun processBackgroundQuery(query: String) {
        scope.launch {
            val prefs = repository.preferences.first()
            val allConfigs = repository.providerConfigs.value
            if (allConfigs.values.none { it.isConfigured }) {
                showMiniReply("Add your ${prefs.activeProvider.displayName} API key in Sara AI Vault.")
                statusLabel?.text = "Sara"
                if (prefs.wakeWordEnabled) wakeWordController.resume(prefs.language)
                return@launch
            }
            statusLabel?.text = if (prefs.language == AppLanguage.BENGALI) "ভাবছি..." else "Thinking..."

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

            val memories = repository.getMemoriesSnapshot()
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
                    statusLabel?.text = "Trying ${fallbackProvider.displayName}..."
                }
            )

            statusLabel?.text = when {
                isVisionPaused -> "Sara • Paused"
                isVisionActive.value -> "Sara • Vision"
                else -> "Sara"
            }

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
                showMiniReply(reply.spokenReply)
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
                    executeOverlayAction(
                        step.actionType,
                        step.target,
                        step.messageBody,
                        step.memoryTitle,
                        step.memoryCategory,
                        allowDirect
                    )
                }
            }.onFailure { err ->
                showMiniReply(err.message ?: "Request failed.")
            }

            if (prefs.wakeWordEnabled) {
                mainHandler.postDelayed({ wakeWordController.resume(prefs.language) }, 2200L)
            }
        }
    }

    private suspend fun executeOverlayAction(
        action: ActionType,
        target: String,
        messageBody: String,
        memoryTitle: String,
        category: MemoryCategory,
        allowDirect: Boolean
    ) {
        when (action) {
            ActionType.NONE -> Unit
            ActionType.SAVE_MEMORY -> {
                if (target.isNotBlank()) {
                    repository.saveMemory(
                        title = memoryTitle.ifBlank { target.take(28) },
                        content = target,
                        category = category
                    )
                    repository.logAction(action, target.take(60), "executed")
                }
            }
            ActionType.YOUTUBE -> {
                val res = actionExecutor.playYouTube(target)
                repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
            }
            ActionType.SEARCH -> {
                val res = actionExecutor.searchBrowser(target)
                repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
            }
            ActionType.OPEN_URL -> {
                val res = actionExecutor.openUrl(target)
                repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
            }
            ActionType.CALL -> {
                if (allowDirect) {
                    val res = actionExecutor.placeCall(target)
                    repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
                } else {
                    showMiniReply("Open Sara to confirm calling $target (Ask First is enabled).")
                }
            }
            ActionType.WHATSAPP -> {
                if (allowDirect) {
                    val res = actionExecutor.sendWhatsApp(target, messageBody)
                    repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
                } else {
                    showMiniReply("Open Sara to confirm WhatsApp to $target (Ask First is enabled).")
                }
            }
            ActionType.SET_ALARM -> {
                val res = actionExecutor.setAlarm(target, messageBody)
                repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
            }
            ActionType.SET_TIMER -> {
                val res = actionExecutor.setTimer(target, messageBody)
                repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
            }
            ActionType.FLASHLIGHT -> {
                val res = actionExecutor.setFlashlight(target)
                repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
            }
            ActionType.VOLUME -> {
                val res = actionExecutor.adjustVolume(target)
                repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
            }
            ActionType.CALENDAR_EVENT -> {
                val res = actionExecutor.createCalendarEvent(target, messageBody)
                repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
            }
            ActionType.OPEN_APP -> {
                val res = actionExecutor.openAppByName(target)
                repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
            }
            ActionType.SMS -> {
                if (allowDirect) {
                    val res = actionExecutor.sendSms(target, messageBody)
                    repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
                } else {
                    showMiniReply("Open Sara to confirm SMS to $target (Ask First is enabled).")
                }
            }
            ActionType.NOTE_SHARE -> {
                val res = actionExecutor.shareNote(target, messageBody)
                repository.logAction(action, res.detail, if (res.success) "executed" else "failed")
            }
            ActionType.DELETE_MEMORY -> {
                val removed = repository.deleteMemoryByQuery(target)
                repository.logAction(action, removed ?: target, if (removed != null) "executed" else "failed")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning.value = false
        wakeWordController.stop()
        stopProjection()
        voiceEngine.release()
        mainHandler.removeCallbacksAndMessages(null)
        capsuleRoot?.let { runCatching { windowManager.removeView(it) } }
        capsuleRoot = null
        if (stoppedByUser) {
            val repoRef = repository
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                runCatching { repoRef.preferencesRepo.setFloatingEnabled(false) }
            }
        } else {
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
