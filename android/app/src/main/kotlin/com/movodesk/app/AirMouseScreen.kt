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
            .background(MaterialTheme.colorScheme.background)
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
                // Glowing active ring + status label (tap-and-hold to toggle ON or OFF)
                Box(
                    modifier = Modifier
                        .size(216.dp)
                        .clip(CircleShape)
                        .background(
                            if (isLive) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            else MaterialTheme.colorScheme.surface
                        )
                        .border(
                            width = if (isLive) 3.dp else 1.5.dp,
                            color = if (isLive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                            shape = CircleShape
                        )
                        .pointerInput(airMouseEnabled, sensorAvailable) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                val releasedEarly = withTimeoutOrNull(450L) {
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        if (ev.changes.none { it.pressed }) return@withTimeoutOrNull true
                                    }
                                }
                                if (releasedEarly == null && sensorAvailable) {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleAirMouse()
                                }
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
                            color = if (isLive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = when {
                                !sensorAvailable -> "No gyroscope detected"
                                isLive -> "Hold ring to turn OFF\nTap outside = Click"
                                else -> "Tap & hold here to turn ON"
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
                                    if (floatingBubbleEnabled) "Tap=L • 2×Tap=R • Hold=Drag • Pinch=Resize" else "Off — tap to show click bubble",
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
