package com.movodesk.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Thumb-friendly draggable floating glass pill (SYSTEM_ALERT_WINDOW) for background
 * Left Click, Right Click, Drag Lock, and Recenter over other apps.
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
    private var rootView: View? = null
    private var dragLocked = false
    private var sizeMode: Int = prefs.getInt("bubble_size_mode", 1) // 0=S, 1=M, 2=L

    private val sizeScale: Float
        get() = when (sizeMode) {
            0 -> 0.78f
            2 -> 1.22f
            else -> 1.0f
        }

    private val sizeLabel: String
        get() = when (sizeMode) {
            0 -> "S"
            2 -> "L"
            else -> "M"
        }

    val isShowing: Boolean
        get() = rootView != null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value * sizeScale, context.resources.displayMetrics).toInt()

    private fun makeCircleBg(fillHex: String, strokeHex: String, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(fillHex))
            setStroke(dp(strokeDp), Color.parseColor(strokeHex))
        }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (rootView != null || !canDrawOverlays()) return
        dragLocked = false

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val dm = context.resources.displayMetrics
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = (dm.heightPixels * 0.35f).toInt()
        }

        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60A1B1D"))
                cornerRadius = dp(40).toFloat()
                setStroke(dp(1), Color.parseColor("#779CEAEF"))
            }
            elevation = dp(10).toFloat()
        }

        fun makeActionCircle(label: String, fill: String, stroke: String, textColor: String, sizeDp: Int = 56, onClick: (TextView) -> Unit): TextView {
            val tv = TextView(context).apply {
                text = label
                textSize = if (label.length > 2) 11f else 13f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(textColor))
                background = makeCircleBg(fill, stroke, 1)
                layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
                    marginEnd = dp(8)
                }
            }
            tv.setOnTouchListener { v, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.alpha = 0.72f
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        v.alpha = 1f
                        onClick(tv)
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        v.alpha = 1f
                        true
                    }
                    else -> false
                }
            }
            return tv
        }

        // Dedicated free-drag handle (clamped strictly to screen bounds)
        val handle = TextView(context).apply {
            text = "⋮⋮"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#9CEAEF"))
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(56)).apply {
                marginEnd = dp(4)
            }
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        handle.setOnTouchListener { _, event ->
            val curDm = context.resources.displayMetrics
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxX = (curDm.widthPixels - pill.width).coerceAtLeast(0)
                    val maxY = (curDm.heightPixels - pill.height).coerceAtLeast(0)
                    params.x = (initialX + (event.rawX - touchX).toInt()).coerceIn(0, maxX)
                    params.y = (initialY + (event.rawY - touchY).toInt()).coerceIn(dp(24), maxY)
                    try { windowManager.updateViewLayout(pill, params) } catch (_: Exception) { }
                    true
                }
                else -> false
            }
        }

        val leftBtn = makeActionCircle("L", "#07BEB8", "#C4FFF9", "#071314", 58) { onLeftClick() }
        val rightBtn = makeActionCircle("R", "#153639", "#68D8D6", "#C4FFF9", 56) { onRightClick() }
        val dragBtn = makeActionCircle("Drag", "#11282B", "#68D8D6", "#9CEAEF", 56) { tv ->
            dragLocked = !dragLocked
            tv.background = makeCircleBg(
                if (dragLocked) "#3DCCC7" else "#11282B",
                if (dragLocked) "#C4FFF9" else "#68D8D6",
                2
            )
            tv.setTextColor(Color.parseColor(if (dragLocked) "#071314" else "#9CEAEF"))
            tv.text = if (dragLocked) "HOLD" else "Drag"
            onDragToggle(dragLocked)
        }
        val pauseBtn = makeActionCircle("Pause", "#1C2A2D", "#9CEAEF", "#C4FFF9", 52) {
            onPauseAirMouse()
        }
        val syncClipBtn = makeActionCircle("Clip", "#11282B", "#68D8D6", "#C4FFF9", 48) {
            val intent = android.content.Intent(context, ClipboardTrampolineActivity::class.java).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            try {
                context.startActivity(intent)
            } catch (_: Exception) { }
        }
        val resizeBtn = makeActionCircle(sizeLabel, "#132B2E", "#07BEB8", "#C4FFF9", 42) {
            sizeMode = (sizeMode + 1) % 3
            prefs.edit().putInt("bubble_size_mode", sizeMode).apply()
            hide()
            show()
        }
        val closeBtn = TextView(context).apply {
            text = "×"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#A2AEBB"))
            background = makeCircleBg("#1A1F23", "#40A2AEBB", 1)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener {
                if (dragLocked) {
                    dragLocked = false
                    onDragToggle(false)
                }
                hide()
                onClose()
            }
        }

        pill.addView(handle)
        pill.addView(leftBtn)
        pill.addView(rightBtn)
        pill.addView(dragBtn)
        pill.addView(pauseBtn)
        pill.addView(syncClipBtn)
        pill.addView(resizeBtn)
        pill.addView(closeBtn)

        try {
            windowManager.addView(pill, params)
            rootView = pill
        } catch (_: Exception) {
            rootView = null
        }
    }

    fun hide() {
        rootView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) { }
            rootView = null
        }
    }
}
