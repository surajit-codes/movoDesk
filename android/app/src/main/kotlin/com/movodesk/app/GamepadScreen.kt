package com.movodesk.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Xbox/PS-style virtual gamepad mapping cleanly to PC keyboard/mouse inputs
 * with per-profile bindings (FPS / Action, Platformer, Racing) and haptics.
 */
@Composable
fun GamepadScreen(sessionClient: MovoDeskSessionClient) {
    val haptics = LocalHapticFeedback.current
    var profile by remember { mutableStateOf("FPS") } // FPS | Platformer | Racing

    fun mapKey(slot: String): String = when (profile) {
        "Platformer" -> when (slot) {
            "A" -> "Space"; "B" -> "LeftShift"; "X" -> "Z"; "Y" -> "X"
            "LB" -> "Q"; "RB" -> "E"; "LT" -> "A"; "RT" -> "D"
            else -> "Space"
        }
        "Racing" -> when (slot) {
            "A" -> "W"; "B" -> "S"; "X" -> "Space"; "Y" -> "R"
            "LB" -> "Q"; "RB" -> "E"; "LT" -> "S"; "RT" -> "W"
            else -> "Space"
        }
        else -> when (slot) {
            "A" -> "Space"; "B" -> "C"; "X" -> "R"; "Y" -> "F"
            "LB" -> "Q"; "RB" -> "E"; "LT" -> "LeftShift"; "RT" -> "LeftCtrl"
            else -> "Space"
        }
    }

    fun tapKey(key: String) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        sessionClient.sendKey(key, action = "press", modifiers = 0)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MovoBg)
            .padding(14.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Profile selector + shoulders
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("FPS", "Platformer", "Racing").forEach { p ->
                    FilterChip(
                        selected = profile == p,
                        onClick = { profile = p },
                        label = { Text(p, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PadChip("LT", Modifier.weight(1f)) {
                    if (profile == "FPS") sessionClient.sendMouseButton(MouseButtonCode.RIGHT, MouseButtonAction.CLICK)
                    else tapKey(mapKey("LT"))
                }
                PadChip("LB", Modifier.weight(1f)) { tapKey(mapKey("LB")) }
                Spacer(modifier = Modifier.weight(0.4f))
                PadChip("RB", Modifier.weight(1f)) { tapKey(mapKey("RB")) }
                PadChip("RT", Modifier.weight(1f)) {
                    if (profile == "FPS") sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.CLICK)
                    else tapKey(mapKey("RT"))
                }
            }
        }

        // Main sticks + D-pad + ABXY
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left thumbstick (WASD / Arrow movement)
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ThumbStick(label = "MOVE") { nx, ny ->
                    if (ny < -0.45f) sessionClient.sendKey("W", "press", 0)
                    else if (ny > 0.45f) sessionClient.sendKey("S", "press", 0)
                    if (nx < -0.45f) sessionClient.sendKey("A", "press", 0)
                    else if (nx > 0.45f) sessionClient.sendKey("D", "press", 0)
                }
                // Compact D-pad
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PadMini("▲") { tapKey("Up") }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        PadMini("◀") { tapKey("Left") }
                        PadMini("▼") { tapKey("Down") }
                        PadMini("▶") { tapKey("Right") }
                    }
                }
            }

            // Right thumbstick (Mouse aim) + ABXY
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // ABXY cluster
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FaceBtn("Y", MovoSecondary) { tapKey(mapKey("Y")) }
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        FaceBtn("X", MaterialTheme.colorScheme.onSurfaceVariant) { tapKey(mapKey("X")) }
                        FaceBtn("B", MovoPrimary) { tapKey(mapKey("B")) }
                    }
                    FaceBtn("A", MovoSecondary) { tapKey(mapKey("A")) }
                }
                ThumbStick(label = "AIM") { nx, ny ->
                    val dx = (nx * 18f).roundToInt().coerceIn(-32, 32).toShort()
                    val dy = (ny * 18f).roundToInt().coerceIn(-32, 32).toShort()
                    sessionClient.sendPointerDelta(dx, dy, isAirMouse = false, coalesced = false)
                }
            }
        }

        // Start / Select / Esc row
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PadChip("Tab / Map", Modifier.weight(1f)) { tapKey("Tab") }
            PadChip("Esc / Menu", Modifier.weight(1f)) { tapKey("Escape") }
        }
    }
}

@Composable
private fun ThumbStick(label: String, onAxis: (Float, Float) -> Unit) {
    var knobX by remember { mutableFloatStateOf(0f) }
    var knobY by remember { mutableFloatStateOf(0f) }
    val maxRadius = 90f

    Box(
        modifier = Modifier
            .size(128.dp)
            .clip(CircleShape)
            .background(MovoSurface)
            .border(2.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f), CircleShape)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = { knobX = 0f; knobY = 0f },
                    onDragCancel = { knobX = 0f; knobY = 0f },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        var nx = knobX + dragAmount.x
                        var ny = knobY + dragAmount.y
                        val dist = hypot(nx, ny)
                        if (dist > maxRadius) {
                            nx = nx / dist * maxRadius
                            ny = ny / dist * maxRadius
                        }
                        knobX = nx
                        knobY = ny
                        onAxis(nx / maxRadius, ny / maxRadius)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(knobX.roundToInt(), knobY.roundToInt()) }
                .size(54.dp)
                .clip(CircleShape)
                .background(MovoPrimary.copy(alpha = 0.85f)),
            contentAlignment = Alignment.Center
        ) {
            Text(label, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimary)
        }
    }
}

@Composable
private fun FaceBtn(label: String, ringColor: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(MovoSurfaceVariant)
            .border(2.dp, ringColor, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MovoText)
    }
}

@Composable
private fun PadChip(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MovoSurfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MovoText)
    }
}

@Composable
private fun PadMini(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MovoSurfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 12.sp, color = MovoText)
    }
}
