package com.movodesk.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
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
 * Modern OLED dark glass draggable floating dock (SYSTEM_ALERT_WINDOW)
 * with direct live resize (- / +), Left/Right click, Drag Hold, Pause Air Mouse,
 * quick Clip sync, and Close — preserving screen position across resizes.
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
    private var scaleFactor: Float = prefs.getFloat("bubble_scale_factor", 1.0f).coerceIn(0.72f, 1.45f)
    private var lastX: Int = -1
    private var lastY: Int = -1

    val isShowing: Boolean
        get() = rootView != null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value * scaleFactor, context.resources.displayMetrics).toInt()

    private fun makePillButtonBg(fillHex: String, strokeHex: String, radiusDp: Int = 18, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(Color.parseColor(fillHex))
            setStroke(dp(strokeDp).coerceAtLeast(1), Color.parseColor(strokeHex))
        }

    private fun resizeBy(delta: Float) {
        val next = (scaleFactor + delta).coerceIn(0.72f, 1.45f)
        if (next == scaleFactor) return
        scaleFactor = next
        prefs.edit().putFloat("bubble_scale_factor", scaleFactor).apply()
        val savedX = lastX
        val savedY = lastY
        hide()
        show(savedX, savedY)
    }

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
        val startX = if (initialPosX >= 0) initialPosX else if (lastX >= 0) lastX else dp(12)
        val startY = if (initialPosY >= 0) initialPosY else if (lastY >= 0) lastY else (dm.heightPixels * 0.35f).toInt()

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

        // Resolve active theme palette from movodesk_ui_prefs so the bubble matches the app live
        data class BubblePalette(
            val pillBg: String,
            val pillStroke: String,
            val btnBg: String,
            val btnStroke: String,
            val btnText: String,
            val mutedText: String,
            val accentBg: String,
            val accentStroke: String,
            val accentText: String,
            val clipBg: String,
            val clipStroke: String,
            val clipText: String,
            val closeBg: String,
            val closeStroke: String,
            val closeText: String
        )
        val palette = when (prefs.getString("theme_name", "Volt Dark") ?: "Volt Dark") {
            "Paper Volt" -> BubblePalette(
                pillBg = "#F2FFFFFF", pillStroke = "#280A0A0B",
                btnBg = "#E9EBE5", btnStroke = "#220A0A0B", btnText = "#0A0A0B", mutedText = "#52525B",
                accentBg = "#4D7C0F", accentStroke = "#65A30D", accentText = "#FFFFFF",
                clipBg = "#E5F2C9", clipStroke = "#664D7C0F", clipText = "#1A2E05",
                closeBg = "#FEE2E2", closeStroke = "#66EF4444", closeText = "#991B1B"
            )
            "Glass Light" -> BubblePalette(
                pillBg = "#F2FFFFFF", pillStroke = "#260F172A",
                btnBg = "#E8EEF5", btnStroke = "#220F172A", btnText = "#0F172A", mutedText = "#475569",
                accentBg = "#059690", accentStroke = "#07BEB8", accentText = "#FFFFFF",
                clipBg = "#E0F2FE", clipStroke = "#660284C7", clipText = "#0369A1",
                closeBg = "#FEE2E2", closeStroke = "#66EF4444", closeText = "#991B1B"
            )
            "Coral Slate" -> BubblePalette(
                pillBg = "#EE23262E", pillStroke = "#44AED9E0",
                btnBg = "#343946", btnStroke = "#38AED9E0", btnText = "#FAF3DD", mutedText = "#AED9E0",
                accentBg = "#FFA69E", accentStroke = "#FFC4BF", accentText = "#23262E",
                clipBg = "#264044", clipStroke = "#66B8F2E6", clipText = "#B8F2E6",
                closeBg = "#4A252A", closeStroke = "#66F87171", closeText = "#FCA5A5"
            )
            "Glass Teal" -> BubblePalette(
                pillBg = "#EE071314", pillStroke = "#443DCCC7",
                btnBg = "#11282B", btnStroke = "#333DCCC7", btnText = "#E6FFFC", mutedText = "#7DBBB8",
                accentBg = "#07BEB8", accentStroke = "#68D8D6", accentText = "#041213",
                clipBg = "#0F2F36", clipStroke = "#5568D8D6", clipText = "#9CEAEF",
                closeBg = "#2E1519", closeStroke = "#55EF4444", closeText = "#FCA5A5"
            )
            "Obsidian" -> BubblePalette(
                pillBg = "#EE090B0E", pillStroke = "#389CEAEF",
                btnBg = "#1C242D", btnStroke = "#33FFFFFF", btnText = "#F1F5F9", mutedText = "#94A3B8",
                accentBg = "#38BDF8", accentStroke = "#7DD3FC", accentText = "#061522",
                clipBg = "#142736", clipStroke = "#5538BDF8", clipText = "#7DD3FC",
                closeBg = "#2E1519", closeStroke = "#55EF4444", closeText = "#FCA5A5"
            )
            else -> BubblePalette( // Volt Dark (default)
                pillBg = "#EE050505", pillStroke = "#38FFFFFF",
                btnBg = "#18181B", btnStroke = "#30FFFFFF", btnText = "#FFFFFF", mutedText = "#A1A1AA",
                accentBg = "#BFFF00", accentStroke = "#D9FF66", accentText = "#050505",
                clipBg = "#1D2605", clipStroke = "#55BFFF00", clipText = "#D9FF66",
                closeBg = "#2E1519", closeStroke = "#55EF4444", closeText = "#FCA5A5"
            )
        }

        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(palette.pillBg))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1).coerceAtLeast(1), Color.parseColor(palette.pillStroke))
            }
            elevation = dp(12).toFloat()
        }

        val mainRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val utilRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }

        fun makeActionButton(
            label: String,
            fill: String,
            stroke: String,
            textColor: String,
            widthDp: Int,
            heightDp: Int,
            endMarginDp: Int = 6,
            onClick: (TextView) -> Unit
        ): TextView {
            val tv = TextView(context).apply {
                text = label
                textSize = (if (label.length > 2) 11f else 13f) * scaleFactor.coerceIn(0.85f, 1.25f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(textColor))
                background = makePillButtonBg(fill, stroke, 14, 1)
                layoutParams = LinearLayout.LayoutParams(dp(widthDp), dp(heightDp)).apply {
                    marginEnd = dp(endMarginDp)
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
            textSize = 15f * scaleFactor.coerceIn(0.85f, 1.25f)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(palette.mutedText))
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(46)).apply {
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
                    params.y = (initialY + (event.rawY - touchY).toInt()).coerceIn(dp(20), maxY)
                    lastX = params.x
                    lastY = params.y
                    try { windowManager.updateViewLayout(pill, params) } catch (_: Exception) { }
                    true
                }
                else -> false
            }
        }

        // Top row: Primary click controls
        val leftBtn = makeActionButton("L", palette.accentBg, palette.accentStroke, palette.accentText, 54, 46) { onLeftClick() }
        val rightBtn = makeActionButton("R", palette.btnBg, palette.btnStroke, palette.btnText, 48, 46) { onRightClick() }
        val dragBtn = makeActionButton("Hold", palette.btnBg, palette.btnStroke, palette.mutedText, 50, 46, endMarginDp = 0) { tv ->
            dragLocked = !dragLocked
            tv.background = makePillButtonBg(
                if (dragLocked) palette.accentBg else palette.btnBg,
                if (dragLocked) palette.accentStroke else palette.btnStroke,
                14, 1
            )
            tv.setTextColor(Color.parseColor(if (dragLocked) palette.accentText else palette.mutedText))
            tv.text = if (dragLocked) "ON" else "Hold"
            onDragToggle(dragLocked)
        }

        mainRow.addView(handle)
        mainRow.addView(leftBtn)
        mainRow.addView(rightBtn)
        mainRow.addView(dragBtn)

        // Bottom row: Utility + Direct Live Resize (− / +) + Close
        val pauseBtn = makeActionButton("Pause", palette.btnBg, palette.btnStroke, palette.mutedText, 50, 34) {
            onPauseAirMouse()
        }
        val syncClipBtn = makeActionButton("Clip", palette.clipBg, palette.clipStroke, palette.clipText, 42, 34) {
            val intent = Intent(context, ClipboardTrampolineActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            try {
                context.startActivity(intent)
            } catch (_: Exception) { }
        }
        val shrinkBtn = makeActionButton("−", palette.btnBg, palette.btnStroke, palette.btnText, 34, 34) {
            resizeBy(-0.14f)
        }
        val growBtn = makeActionButton("+", palette.btnBg, palette.btnStroke, palette.btnText, 34, 34) {
            resizeBy(+0.14f)
        }
        val closeBtn = makeActionButton("×", palette.closeBg, palette.closeStroke, palette.closeText, 34, 34, endMarginDp = 0) {
            if (dragLocked) {
                dragLocked = false
                onDragToggle(false)
            }
            hide()
            onClose()
        }

        utilRow.addView(pauseBtn)
        utilRow.addView(syncClipBtn)
        utilRow.addView(shrinkBtn)
        utilRow.addView(growBtn)
        utilRow.addView(closeBtn)

        pill.addView(mainRow)
        pill.addView(utilRow)

        try {
            windowManager.addView(pill, params)
            rootView = pill
            lastX = params.x
            lastY = params.y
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
