package com.movodesk.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.domain.ScrollDeltaCoalescer
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode
import kotlinx.coroutines.withTimeoutOrNull

internal fun openOverlaySettings(context: android.content.Context) {
    val pkg = context.packageName
    val args = android.os.Bundle().apply {
        putString(":settings:fragment_args_key", pkg)
    }
    try {
        val intent = android.content.Intent(
            android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:$pkg")
        ).apply {
            putExtra(":settings:fragment_args_key", pkg)
            putExtra(":settings:show_fragment_args", args)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        android.widget.Toast.makeText(
            context,
            "Select MovoDesk and turn ON Allow display over other apps",
            android.widget.Toast.LENGTH_LONG
        ).show()
    } catch (_: Exception) {
        try {
            val fallback = android.content.Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:$pkg")
            ).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
            android.widget.Toast.makeText(
                context,
                "Open Display over other apps and turn it ON",
                android.widget.Toast.LENGTH_LONG
            ).show()
        } catch (_: Exception) {
            android.widget.Toast.makeText(context, "Could not open Overlay Settings", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Full-screen Air Mouse surface with:
 * - Prominent top ON / OFF toggle pill + glowing active status ring
 * - Tapping the center ring when OFF turns Air Mouse ON immediately with haptic feedback
 * - Entire canvas acts as click/drag surface when ON (tap = Left, 2-finger = Right, hold = Drag)
 * - Dedicated right-edge vertical scroll strip
 */
@Composable
fun AirMouseScreen(
    sessionClient: MovoDeskSessionClient,
    airMouseEnabled: Boolean,
    isConnected: Boolean,
    sensorAvailable: Boolean,
    sensorName: String,
    scrollSpeed: Float,
    onToggleAirMouse: () -> Unit,
    onRecenter: () -> Unit,
    onCalibrateBias: () -> Unit,
    floatingBubbleEnabled: Boolean = false,
    onToggleFloatingBubble: (Boolean) -> Unit = {}
) {
    val haptics = LocalHapticFeedback.current
    val scrollCoalescer = remember { ScrollDeltaCoalescer() }
    val isLive = airMouseEnabled && sensorAvailable
    val isLandscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MovoBg)
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            // Full-screen tap / 2-finger right-click / hold-drag canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(airMouseEnabled, sensorAvailable) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var maxPointers = 1

                            val upBeforeHold = withTimeoutOrNull(280L) {
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val pressed = ev.changes.filter { it.pressed }
                                    if (pressed.size > maxPointers) maxPointers = pressed.size
                                    if (pressed.isEmpty()) return@withTimeoutOrNull true
                                }
                            }

                            if (!airMouseEnabled && sensorAvailable) {
                                if (upBeforeHold == true) {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleAirMouse()
                                }
                                return@awaitEachGesture
                            }

                            if (upBeforeHold == true) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val btn = if (maxPointers >= 2) MouseButtonCode.RIGHT else MouseButtonCode.LEFT
                                sessionClient.sendMouseButton(btn, MouseButtonAction.CLICK)
                            } else {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.DOWN)
                                try {
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        if (ev.changes.none { it.pressed }) break
                                        ev.changes.forEach { it.consume() }
                                    }
                                } finally {
                                    sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.UP)
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                // Glowing active ring + status label (tap directly to toggle ON when off)
                Box(
                    modifier = Modifier
                        .size(216.dp)
                        .clip(CircleShape)
                        .background(
                            if (isLive) MovoGlassPrimary.copy(alpha = 0.14f)
                            else MovoSurface
                        )
                        .border(
                            width = if (isLive) 3.dp else 1.5.dp,
                            color = if (isLive) MovoGlassActive else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                            shape = CircleShape
                        )
                        .clickable {
                            if (sensorAvailable) {
                                haptics.performHapticFeedback(
                                    if (!airMouseEnabled) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove
                                )
                                onToggleAirMouse()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Text(
                            text = when {
                                !sensorAvailable -> "NO GYRO"
                                isLive && isConnected -> "AIR MOUSE ACTIVE"
                                isLive -> "AIR MOUSE ARMED"
                                else -> "AIR MOUSE OFF"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isLive) MovoGlassCrisp else MovoMuted
                        )
                        Text(
                            text = when {
                                !sensorAvailable -> "No gyroscope detected"
                                isLive -> "Tap = Click • 2-finger = R-Click\nHold = Drag"
                                else -> "Tap here to turn ON"
                            },
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            color = MovoMuted.copy(alpha = 0.85f)
                        )
                    }
                }
            }

            // Dedicated right-edge vertical scroll strip
            Box(
                modifier = Modifier
                    .width(42.dp)
                    .fillMaxHeight()
                    .background(MovoSurface)
                    .pointerInput(scrollSpeed) {
                        awaitEachGesture {
                            val first = awaitFirstDown(requireUnconsumed = false)
                            var prevY = first.position.y
                            while (true) {
                                val ev = awaitPointerEvent()
                                val pressed = ev.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                val cy = pressed.first().position.y
                                val dy = cy - prevY
                                prevY = cy
                                scrollCoalescer.add(0f, dy, scale = scrollSpeed)
                                scrollCoalescer.drain()?.let { (sx, sy) ->
                                    sessionClient.sendScrollDelta(sx, sy)
                                }
                                ev.changes.forEach { it.consume() }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxHeight().padding(vertical = 84.dp)
                ) {
                    Text("▲", fontSize = 12.sp, color = MovoSecondary)
                    Text("S\nC\nR\nO\nL\nL", fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold, color = MovoMuted)
                    Text("▼", fontSize = 12.sp, color = MovoSecondary)
                }
            }
        }

        // Prominent top ON / OFF toggle pill (includes Recenter & Calibrate inline in landscape)
        Surface(
            color = MovoSurface,
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 3.dp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(start = 12.dp, end = 54.dp, top = if (isLandscape) 6.dp else 12.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = if (isLandscape) 6.dp else 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            !sensorAvailable -> "No gyroscope available"
                            isLive && isConnected -> if (isLandscape) "Air Mouse Active" else "Active • $sensorName"
                            isLive -> "Armed • connect PC or TV"
                            else -> "Air Mouse Off"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isLive) MovoGlassCrisp else MovoText
                    )
                    if (!isLandscape) {
                        Text(
                            text = "Moves cursor across tabs (pauses on Trackpad)",
                            fontSize = 10.sp,
                            color = MovoMuted
                        )
                    }
                }
                if (isLandscape) {
                    OutlinedButton(
                        shape = RoundedCornerShape(16.dp),
                        onClick = {
                            onRecenter()
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    ) { Text("Recenter", fontSize = 11.sp) }
                    OutlinedButton(
                        shape = RoundedCornerShape(16.dp),
                        onClick = {
                            onCalibrateBias()
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    ) { Text("Calibrate", fontSize = 11.sp) }
                }
                if (sensorAvailable) {
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleAirMouse()
                        },
                        shape = RoundedCornerShape(20.dp),
                        colors = if (airMouseEnabled)
                            ButtonDefaults.buttonColors(containerColor = MovoGlassPrimary, contentColor = MovoGlassBase)
                        else
                            ButtonDefaults.buttonColors(containerColor = MovoSurfaceVariant, contentColor = MovoText)
                    ) {
                        Text(
                            if (airMouseEnabled) "ON" else "OFF",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Minimal bottom dock: Recenter, Calibrate & Turn On Overlay (portrait only)
        if (!isLandscape) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val overlayOn = android.provider.Settings.canDrawOverlays(ctx)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 54.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!overlayOn) {
                    androidx.compose.material3.Button(
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(16.dp),
                        onClick = { openOverlaySettings(ctx) }
                    ) {
                        Text("Turn On Overlay (for Floating Bubble)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("Floating Bubble", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                                Text(
                                    if (floatingBubbleEnabled) "Showing L / R / Drag / Clip overlay" else "Off — tap to show click bubble",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = floatingBubbleEnabled,
                                onCheckedChange = { enable ->
                                    onToggleFloatingBubble(enable)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(16.dp),
                        onClick = {
                            onRecenter()
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    ) { Text("Recenter", fontSize = 13.sp) }
                    OutlinedButton(
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(16.dp),
                        onClick = {
                            onCalibrateBias()
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    ) { Text("Calibrate", fontSize = 13.sp) }
                }
            }
        }
    }
}
