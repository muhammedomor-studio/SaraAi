package com.example.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.example.R
import com.example.data.AppLanguage
import kotlin.math.abs

/**
 * Manages the draggable, edge-docked floating Sara capsule over other apps.
 * - Rests tucked neatly against the left or right screen edge as a compact logo tab.
 * - Tapping the edge tab smoothly expands the full action capsule (Mic, Vision, Pause, Dock, Open, Close).
 * - Automatically tucks back to the nearest edge after idle time so other apps stay unobstructed.
 */
class FloatingCapsuleController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onMicClick: () -> Unit,
    private val onVisionClick: () -> Unit,
    private val onPauseVisionClick: () -> Unit,
    private val onOpenAppClick: () -> Unit,
    private val onCloseClick: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootContainer: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var dockedTabView: LinearLayout? = null
    private var dockedDotView: View? = null
    private var expandedPanelView: LinearLayout? = null
    private var statusLabel: TextView? = null
    private var replyCard: LinearLayout? = null
    private var replyText: TextView? = null
    private var btnSpeak: TextView? = null
    private var btnVision: TextView? = null
    private var btnPause: TextView? = null
    private var btnDock: TextView? = null
    private var btnOpen: TextView? = null
    private var btnClose: TextView? = null

    private var isDockedRight = true
    private var isExpanded = false
    private var isBusy = false
    private var currentLanguage = AppLanguage.ENGLISH
    private var snapAnimator: ValueAnimator? = null

    private val autoDockRunnable = Runnable {
        if (isExpanded && !isBusy && replyCard?.visibility != View.VISIBLE) {
            collapseToEdge()
        }
    }

    private val hideReplyRunnable = Runnable {
        replyCard?.visibility = View.GONE
        scheduleAutoDock()
    }

    fun isShowing(): Boolean = rootContainer != null

    fun show(language: AppLanguage, startExpanded: Boolean = false) {
        currentLanguage = language
        if (rootContainer != null) {
            applyLanguage(language)
            rootContainer?.visibility = View.VISIBLE
            if (startExpanded) expandFromEdge()
            return
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (isDockedRight) Gravity.END else Gravity.START
        }

        // 1) Compact edge-docked mini tab (stays on the side while using other apps)
        val miniDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#3B82F6"))
            }
        }
        dockedDotView = miniDot

        val miniLogo = ImageView(context).apply {
            setImageResource(R.drawable.sara_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
            }
            clipToOutline = true
        }

        val edgeTab = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), dp(6), dp(7), dp(6))
            elevation = dp(10).toFloat()
            addView(miniLogo, LinearLayout.LayoutParams(dp(30), dp(30)))
            addView(
                miniDot,
                LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                    marginStart = dp(4)
                }
            )
            background = createEdgeTabBackground(dockRight = isDockedRight)
        }
        dockedTabView = edgeTab

        // 2) Expanded sleek action capsule
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            elevation = dp(12).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(Color.parseColor("#EE111827"))
                setStroke(dp(1), Color.parseColor("#503B5BDB"))
            }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val headerLogo = ImageView(context).apply {
            setImageResource(R.drawable.sara_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
            }
            clipToOutline = true
        }
        headerRow.addView(headerLogo, LinearLayout.LayoutParams(dp(26), dp(26)))

        val label = TextView(context).apply {
            text = "Orion"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(8), 0, dp(8), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusLabel = label
        headerRow.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val dockButton = buildChipButton("", "#26FFFFFF") {
            collapseToEdge()
        }
        btnDock = dockButton
        headerRow.addView(dockButton)

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }

        val speakBtn = buildChipButton("", "#3B5BDB") {
            scheduleAutoDock(14_000L)
            onMicClick()
        }
        btnSpeak = speakBtn
        val visionBtn = buildChipButton("", "#1E293B") {
            scheduleAutoDock(12_000L)
            onVisionClick()
        }
        btnVision = visionBtn
        val pauseBtn = buildChipButton("", "#1E293B") {
            scheduleAutoDock(12_000L)
            onPauseVisionClick()
        }
        btnPause = pauseBtn
        val openBtn = buildChipButton("", "#26FFFFFF") {
            collapseToEdge()
            onOpenAppClick()
        }
        btnOpen = openBtn
        val closeBtn = buildChipButton("", "#99DC2626") {
            onCloseClick()
        }
        btnClose = closeBtn

        actionsRow.addView(speakBtn)
        actionsRow.addView(visionBtn)
        actionsRow.addView(pauseBtn)
        actionsRow.addView(openBtn)
        actionsRow.addView(closeBtn)

        panel.addView(headerRow)
        panel.addView(actionsRow)
        expandedPanelView = panel

        // 3) Mini floating reply bubble
        val rCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#F5FFFFFF"))
                setStroke(dp(1), Color.parseColor("#CBD5E1"))
            }
            elevation = dp(8).toFloat()
            setOnClickListener {
                visibility = View.GONE
                scheduleAutoDock()
            }
        }
        val rText = TextView(context).apply {
            setTextColor(Color.parseColor("#111827"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
        }
        replyText = rText
        rCard.addView(rText)
        replyCard = rCard

        container.addView(edgeTab)
        container.addView(panel)
        container.addView(
            rCard,
            LinearLayout.LayoutParams(dp(265), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        )

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val screenWidth = context.resources.displayMetrics.widthPixels
        val screenHeight = context.resources.displayMetrics.heightPixels

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth
            y = (screenHeight * 0.24f).toInt().coerceAtLeast(dp(80))
        }

        attachDragAndTap(edgeTab, container, params) {
            expandFromEdge()
        }
        attachDragAndTap(headerRow, container, params) {
            collapseToEdge()
        }

        rootContainer = container
        layoutParams = params
        applyLanguage(language)

        runCatching {
            windowManager.addView(container, params)
            if (startExpanded) {
                expandFromEdge()
            } else {
                snapToEdge(dockRight = true, animate = false)
            }
        }.onFailure { err ->
            rootContainer = null
            Toast.makeText(
                context,
                "Floating capsule error: ${err.message ?: "Enable Display Over Apps"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun applyLanguage(language: AppLanguage) {
        currentLanguage = language
        val bn = language == AppLanguage.BENGALI
        btnSpeak?.text = if (bn) "বলুন" else "Mic"
        btnVision?.text = if (bn) "স্ক্রিন" else "Vision"
        btnPause?.text = if (bn) "পজ" else "Pause"
        btnDock?.text = if (bn) "পাশে রাখুন" else "Dock"
        btnOpen?.text = if (bn) "খুলুন" else "Open"
        btnClose?.text = if (bn) "বন্ধ" else "Close"
    }

    fun setStatus(label: String, busy: Boolean = false, visionActive: Boolean = false) {
        mainHandler.post {
            isBusy = busy
            statusLabel?.text = label
            val dotColor = when {
                busy -> "#F59E0B"
                visionActive -> "#10B981"
                else -> "#3B82F6"
            }
            (dockedDotView?.background as? GradientDrawable)?.setColor(Color.parseColor(dotColor))
            if (!busy && isExpanded) {
                scheduleAutoDock()
            }
        }
    }

    fun showMiniReply(message: String, autoHideMs: Long = 8500L) {
        mainHandler.post {
            replyText?.text = message
            replyCard?.visibility = View.VISIBLE
            mainHandler.removeCallbacks(hideReplyRunnable)
            mainHandler.postDelayed(hideReplyRunnable, autoHideMs)
        }
    }

    fun expandFromEdge() {
        mainHandler.post {
            val container = rootContainer ?: return@post
            val params = layoutParams ?: return@post
            isExpanded = true
            dockedTabView?.visibility = View.GONE
            expandedPanelView?.visibility = View.VISIBLE
            container.gravity = Gravity.CENTER_HORIZONTAL

            val screenWidth = context.resources.displayMetrics.widthPixels
            val targetX = ((screenWidth - dp(320)) / 2).coerceAtLeast(dp(12))
            animateX(params.x, targetX)
            scheduleAutoDock(11_000L)
        }
    }

    fun collapseToEdge() {
        mainHandler.post {
            mainHandler.removeCallbacks(autoDockRunnable)
            val container = rootContainer ?: return@post
            isExpanded = false
            expandedPanelView?.visibility = View.GONE
            dockedTabView?.visibility = View.VISIBLE
            dockedTabView?.background = createEdgeTabBackground(dockRight = isDockedRight)
            container.gravity = if (isDockedRight) Gravity.END else Gravity.START
            snapToEdge(dockRight = isDockedRight, animate = true)
        }
    }

    fun recenter() {
        mainHandler.post {
            expandFromEdge()
        }
    }

    fun remove() {
        mainHandler.removeCallbacksAndMessages(null)
        snapAnimator?.cancel()
        snapAnimator = null
        rootContainer?.let { runCatching { windowManager.removeView(it) } }
        rootContainer = null
        layoutParams = null
    }

    private fun scheduleAutoDock(delayMs: Long = 10_000L) {
        mainHandler.removeCallbacks(autoDockRunnable)
        if (!isBusy) {
            mainHandler.postDelayed(autoDockRunnable, delayMs)
        }
    }

    private fun attachDragAndTap(
        handle: View,
        container: LinearLayout,
        params: WindowManager.LayoutParams,
        onTap: () -> Unit
    ) {
        var initialX = 0
        var initialY = 0
        var startRawX = 0f
        var startRawY = 0f
        handle.setOnTouchListener { _, event ->
            val screenWidth = context.resources.displayMetrics.widthPixels
            val screenHeight = context.resources.displayMetrics.heightPixels
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    mainHandler.removeCallbacks(autoDockRunnable)
                    initialX = params.x
                    initialY = params.y
                    startRawX = event.rawX
                    startRawY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - startRawX).toInt()
                    val dy = (event.rawY - startRawY).toInt()
                    params.x = (initialX + dx).coerceIn(0, (screenWidth - dp(40)).coerceAtLeast(0))
                    params.y = (initialY + dy).coerceIn(dp(24), (screenHeight - dp(80)).coerceAtLeast(dp(80)))
                    runCatching { windowManager.updateViewLayout(container, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.rawX - startRawX) > dp(8) ||
                        abs(event.rawY - startRawY) > dp(8)
                    if (!moved) {
                        onTap()
                    } else {
                        val centerX = event.rawX
                        isDockedRight = centerX >= screenWidth / 2f
                        if (!isExpanded) {
                            dockedTabView?.background = createEdgeTabBackground(dockRight = isDockedRight)
                            container.gravity = if (isDockedRight) Gravity.END else Gravity.START
                            snapToEdge(dockRight = isDockedRight, animate = true)
                        } else {
                            scheduleAutoDock()
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun snapToEdge(dockRight: Boolean, animate: Boolean) {
        val container = rootContainer ?: return
        val params = layoutParams ?: return
        val screenWidth = context.resources.displayMetrics.widthPixels
        val targetX = if (dockRight) screenWidth else 0
        if (!animate) {
            params.x = targetX
            runCatching { windowManager.updateViewLayout(container, params) }
            return
        }
        animateX(params.x, targetX)
    }

    private fun animateX(fromX: Int, toX: Int) {
        val container = rootContainer ?: return
        val params = layoutParams ?: return
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(fromX, toX).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                runCatching { windowManager.updateViewLayout(container, params) }
            }
            start()
        }
    }

    private fun createEdgeTabBackground(dockRight: Boolean): GradientDrawable {
        val r = dp(24).toFloat()
        val radii = if (dockRight) {
            floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        } else {
            floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = radii
            setColor(Color.parseColor("#E6111827"))
            setStroke(dp(1), Color.parseColor("#553B5BDB"))
        }
    }

    private fun buildChipButton(label: String, bgHex: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor(bgHex))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(5)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics
    ).toInt()
}
