package com.movodesk.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Optional draggable floating mini-bubble (SYSTEM_ALERT_WINDOW) for eyes-free
 * Left / Right / Pause clicking while using Air Mouse over other apps.
 */
class FloatingClickBubble(
    private val context: Context,
    private val onLeftClick: () -> Unit,
    private val onRightClick: () -> Unit,
    private val onTogglePause: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: View? = null

    val isShowing: Boolean
        get() = rootView != null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (rootView != null || !canDrawOverlays()) return

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 320
        }

        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16, 12, 16, 12)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC0D1F21"))
                cornerRadius = 64f
                setStroke(3, Color.parseColor("#669CEAEF"))
            }
        }

        fun makeBtn(label: String, colorHex: String, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                textSize = 13f
                setTextColor(Color.parseColor(colorHex))
                setPadding(20, 8, 20, 8)
                setOnClickListener { onClick() }
            }

        pill.addView(makeBtn("Click", "#07BEB8", onLeftClick))
        pill.addView(makeBtn("R", "#68D8D6", onRightClick))
        pill.addView(makeBtn("⌖", "#C4FFF9", onTogglePause))

        // Drag support
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        pill.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - touchX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    try { windowManager.updateViewLayout(pill, params) } catch (_: Exception) { }
                    true
                }
                else -> false
            }
        }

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
