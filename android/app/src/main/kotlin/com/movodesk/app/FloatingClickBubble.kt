package com.movodesk.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Single sleek, theme-matched floating gesture button (SYSTEM_ALERT_WINDOW) designed
 * for eyes-free Air Mouse clicking without clutter:
 *  - Single Tap   -> Left Click
 *  - Double Tap   -> Right Click
 *  - Long Press   -> Toggle Drag Hold (glows in accent color while locked)
 *  - Drag         -> Move bubble anywhere on screen
 *  - Two-Finger Pinch -> Zoom in / out to resize (saved automatically)
 */
class FloatingClickBubble(
    private val context: Context,
    private val onLeftClick: () -> Unit,
    private val onRightClick: () -> Unit,
    private val onDragToggle: (locked: Boolean) -> Unit,
    private val onPauseAirMouse: () -> Unit,
    private val onClose: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = context.getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private var rootView: View? = null
    private var dragLocked = false
    private var bubbleSizeDp: Float = prefs.getFloat("bubble_size_dp", 62f).coerceIn(44f, 116f)
    private var lastX: Int = -1
    private var lastY: Int = -1

    val isShowing: Boolean
        get() = rootView != null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    @SuppressLint("ClickableViewAccessibility")
    fun show(initialPosX: Int = -1, initialPosY: Int = -1) {
        if (rootView != null || !canDrawOverlays()) return
        dragLocked = false

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val dm = context.resources.displayMetrics
        val startX = if (initialPosX >= 0) initialPosX else if (lastX >= 0) lastX else dp(18)
        val startY = if (initialPosY >= 0) initialPosY else if (lastY >= 0) lastY else (dm.heightPixels * 0.40f).toInt()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }

        data class BubbleTheme(
            val idleBg: String,
            val idleStroke: String,
            val idleText: String,
            val accentBg: String,
            val accentStroke: String,
            val accentText: String
        )
        // Theme-matched colors (matches Volt Dark, Paper Volt, Coral Slate, Glass Teal, Glass Light, Obsidian)
        val theme = when (prefs.getString("theme_name", "Volt Dark") ?: "Volt Dark") {
            "Paper Volt" -> BubbleTheme("#E8FFFFFF", "#554D7C0F", "#0A0A0B", "#4D7C0F", "#65A30D", "#FFFFFF")
            "Glass Light" -> BubbleTheme("#E8FFFFFF", "#5507BEB8", "#0F172A", "#059690", "#07BEB8", "#FFFFFF")
            "Coral Slate" -> BubbleTheme("#E623262E", "#77FFA69E", "#FAF3DD", "#FFA69E", "#FFC4BF", "#23262E")
            "Glass Teal" -> BubbleTheme("#E6071314", "#7707BEB8", "#E6FFFC", "#07BEB8", "#68D8D6", "#041213")
            "Obsidian" -> BubbleTheme("#E6090B0E", "#7738BDF8", "#F1F5F9", "#38BDF8", "#7DD3FC", "#061522")
            else -> BubbleTheme("#E80A0A0B", "#99BFFF00", "#FFFFFF", "#BFFF00", "#D9FF66", "#050505") // Volt Dark
        }
        val idleBg = theme.idleBg
        val idleStroke = theme.idleStroke
        val idleText = theme.idleText
        val accentBg = theme.accentBg
        val accentStroke = theme.accentStroke
        val accentText = theme.accentText

        var sizePx = dp(bubbleSizeDp.toInt())
        val container = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
            elevation = dp(14).toFloat()
        }

        val label = TextView(context).apply {
            text = "●"
            textSize = (bubbleSizeDp * 0.29f).coerceIn(14f, 30f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(idleText))
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
        }
        container.addView(label)

        fun applyVisual(locked: Boolean, flashLabel: String? = null) {
            container.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (locked) accentBg else idleBg))
                setStroke(dp(2).coerceAtLeast(2), Color.parseColor(if (locked) accentStroke else idleStroke))
            }
            label.setTextColor(Color.parseColor(if (locked) accentText else idleText))
            label.text = flashLabel ?: if (locked) "HOLD" else "●"
            label.textSize = if (locked || (flashLabel != null && flashLabel.length > 1)) {
                (bubbleSizeDp * 0.18f).coerceIn(9f, 16f)
            } else {
                (bubbleSizeDp * 0.29f).coerceIn(14f, 30f)
            }
        }

        fun applySize(newSizeDp: Float) {
            bubbleSizeDp = newSizeDp.coerceIn(44f, 116f)
            sizePx = dp(bubbleSizeDp.toInt())
            label.layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
            params.width = sizePx
            params.height = sizePx
            params.x = params.x.coerceIn(0, (dm.widthPixels - sizePx).coerceAtLeast(0))
            params.y = params.y.coerceIn(0, (dm.heightPixels - sizePx).coerceAtLeast(0))
            lastX = params.x
            lastY = params.y
            applyVisual(dragLocked)
            try { windowManager.updateViewLayout(container, params) } catch (_: Exception) {}
        }

        fun pulseLabel(tempText: String) {
            applyVisual(dragLocked, tempText)
            handler.postDelayed({
                if (rootView != null) applyVisual(dragLocked)
            }, 260L)
        }

        applyVisual(false)

        var isScaling = false
        val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isScaling = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                applySize(bubbleSizeDp * detector.scaleFactor)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                prefs.edit().putFloat("bubble_size_dp", bubbleSizeDp).apply()
            }
        })

        var downRawX = 0f
        var downRawY = 0f
        var downWinX = 0
        var downWinY = 0
        var isDragging = false
        var longPressFired = false
        var lastTapTime = 0L
        var pendingSingleTap: Runnable? = null

        val longPressRunnable = Runnable {
            if (!isDragging && !isScaling) {
                longPressFired = true
                dragLocked = !dragLocked
                container.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onDragToggle(dragLocked)
                applyVisual(dragLocked)
            }
        }

        val slop = dp(10)

        container.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            if (event.pointerCount >= 2 || isScaling) {
                handler.removeCallbacks(longPressRunnable)
                pendingSingleTap?.let { handler.removeCallbacks(it) }
                pendingSingleTap = null
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    isScaling = false
                    v.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                }
                return@setOnTouchListener true
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downWinX = params.x
                    downWinY = params.y
                    isDragging = false
                    longPressFired = false
                    handler.postDelayed(longPressRunnable, 420L)
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!isDragging && (abs(dx) > slop || abs(dy) > slop)) {
                        isDragging = true
                        handler.removeCallbacks(longPressRunnable)
                        pendingSingleTap?.let { handler.removeCallbacks(it) }
                        pendingSingleTap = null
                    }
                    if (isDragging) {
                        params.x = (downWinX + dx).coerceIn(0, dm.widthPixels - sizePx)
                        params.y = (downWinY + dy).coerceIn(0, dm.heightPixels - sizePx)
                        lastX = params.x
                        lastY = params.y
                        try { windowManager.updateViewLayout(container, params) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                    if (!isDragging && !longPressFired && event.actionMasked == MotionEvent.ACTION_UP) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapTime < 280L) {
                            // Double tap -> Right Click
                            pendingSingleTap?.let { handler.removeCallbacks(it) }
                            pendingSingleTap = null
                            lastTapTime = 0L
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            onRightClick()
                            pulseLabel("R")
                        } else {
                            // Wait briefly to distinguish single tap vs double tap
                            lastTapTime = now
                            val single = Runnable {
                                pendingSingleTap = null
                                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                onLeftClick()
                                pulseLabel("L")
                            }
                            pendingSingleTap = single
                            handler.postDelayed(single, 260L)
                        }
                    }
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(container, params)
            rootView = container
        } catch (_: Exception) {
            rootView = null
        }
    }

    fun hide() {
        handler.removeCallbacksAndMessages(null)
        val view = rootView ?: return
        rootView = null
        if (dragLocked) {
            dragLocked = false
            try { onDragToggle(false) } catch (_: Exception) {}
        }
        try {
            windowManager.removeView(view)
        } catch (_: Exception) { }
    }
}
