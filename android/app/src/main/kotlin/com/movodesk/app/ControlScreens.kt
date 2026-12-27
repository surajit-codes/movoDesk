package com.movodesk.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.domain.PointerDeltaCoalescer
import com.movodesk.domain.ScrollDeltaCoalescer
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode
import kotlin.math.hypot

@Composable
fun TrackpadScreen(sessionClient: MovoDeskSessionClient) {
    val haptics = LocalHapticFeedback.current
    var sensitivity by remember { mutableFloatStateOf(1.6f) }
    var dragLocked by remember { mutableStateOf(false) }
    val pointerCoalescer = remember { PointerDeltaCoalescer() }
    val scrollCoalescer = remember { ScrollDeltaCoalescer() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Sensitivity: ${"%.1f".format(sensitivity)}x", style = MaterialTheme.typography.bodySmall)
            FilterChip(
                selected = dragLocked,
                onClick = {
                    dragLocked = !dragLocked
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    sessionClient.sendMouseButton(
                        MouseButtonCode.LEFT,
                        if (dragLocked) MouseButtonAction.DOWN else MouseButtonAction.UP
                    )
                },
                label = { Text(if (dragLocked) "Drag ON" else "Drag") }
            )
        }
        Slider(
            value = sensitivity,
            onValueChange = { sensitivity = it },
            valueRange = 0.5f..4.0f
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = sensitivity == 0.9f, onClick = { sensitivity = 0.9f }, label = { Text("Slow") })
            FilterChip(selected = sensitivity == 1.6f, onClick = { sensitivity = 1.6f }, label = { Text("Normal") })
            FilterChip(selected = sensitivity == 2.8f, onClick = { sensitivity = 2.8f }, label = { Text("Fast") })
        }

        // Multi-touch trackpad surface
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                .pointerInput(sensitivity) {
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val downTime = firstDown.uptimeMillis
                        var maxPointers = 1
                        var totalMoved = 0f
                        var prevCentroidX = firstDown.position.x
                        var prevCentroidY = firstDown.position.y
                        var prevCount = 1

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                val elapsed = event.changes.maxOfOrNull { it.uptimeMillis - downTime } ?: 0L
                                if (elapsed < 220L && totalMoved < 14f) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    val button = if (maxPointers >= 2) MouseButtonCode.RIGHT else MouseButtonCode.LEFT
                                    sessionClient.sendMouseButton(button, MouseButtonAction.CLICK)
                                }
                                break
                            }

                            if (pressed.size > maxPointers) maxPointers = pressed.size
                            val cx = pressed.map { it.position.x }.average().toFloat()
                            val cy = pressed.map { it.position.y }.average().toFloat()

                            if (pressed.size == prevCount) {
                                val dx = cx - prevCentroidX
                                val dy = cy - prevCentroidY
                                totalMoved += hypot(dx, dy)

                                if (pressed.size >= 2) {
                                    // Two-finger vertical/horizontal scroll
                                    scrollCoalescer.add(-dx, dy, scale = 3.0f)
                                    scrollCoalescer.drain()?.let { (sx, sy) ->
                                        sessionClient.sendScrollDelta(sx, sy)
                                    }
                                } else {
                                    pointerCoalescer.add(dx, dy, sensitivity = sensitivity)
                                    pointerCoalescer.drain()?.let { d ->
                                        sessionClient.sendPointerDelta(
                                            dx = d.dx,
                                            dy = d.dy,
                                            isAirMouse = false,
                                            coalesced = d.coalesced
                                        )
                                    }
                                }
                            }

                            prevCentroidX = cx
                            prevCentroidY = cy
                            prevCount = pressed.size
                            event.changes.forEach { it.consume() }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                "1 finger: Move / Tap Click\n2 fingers: Scroll / Tap Right-Click",
                style = MaterialTheme.typography.bodySmall
            )
        }

        // Dedicated mouse buttons (binary fast path)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                modifier = Modifier.weight(1f),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.CLICK)
                }
            ) { Text("Left") }
            OutlinedButton(
                modifier = Modifier.weight(0.8f),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    sessionClient.sendMouseButton(MouseButtonCode.MIDDLE, MouseButtonAction.CLICK)
                }
            ) { Text("Mid") }
            Button(
                modifier = Modifier.weight(1f),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    sessionClient.sendMouseButton(MouseButtonCode.RIGHT, MouseButtonAction.CLICK)
                }
            ) { Text("Right") }
        }
    }
}

@Composable
fun KeyboardScreen(sessionClient: MovoDeskSessionClient) {
    val haptics = LocalHapticFeedback.current
    var textInput by remember { mutableStateOf("") }
    var ctrlOn by remember { mutableStateOf(false) }
    var altOn by remember { mutableStateOf(false) }
    var shiftOn by remember { mutableStateOf(false) }
    var winOn by remember { mutableStateOf(false) }

    fun currentModMask(): Int {
        var mask = 0
        if (ctrlOn) mask = mask or 1
        if (altOn) mask = mask or 2
        if (shiftOn) mask = mask or 4
        if (winOn) mask = mask or 8
        return mask
    }

    fun sendChord(key: String) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        sessionClient.sendKey(key, action = "press", modifiers = currentModMask())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedTextField(
            value = textInput,
            onValueChange = { textInput = it },
            label = { Text("Type text to send to PC") },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (textInput.isNotEmpty()) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    sessionClient.sendText(textInput)
                    textInput = ""
                }
            }) { Text("Send Text") }
            OutlinedButton(onClick = { sendChord("Enter") }) { Text("Enter") }
            OutlinedButton(onClick = { sendChord("Backspace") }) { Text("Bksp") }
        }

        Text("Modifiers", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = ctrlOn, onClick = { ctrlOn = !ctrlOn }, label = { Text("Ctrl") })
            FilterChip(selected = altOn, onClick = { altOn = !altOn }, label = { Text("Alt") })
            FilterChip(selected = shiftOn, onClick = { shiftOn = !shiftOn }, label = { Text("Shift") })
            FilterChip(selected = winOn, onClick = { winOn = !winOn }, label = { Text("Win") })
        }

        Text("Quick Shortcuts", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { sessionClient.sendKey("C", "press", 1) }) { Text("Ctrl+C") }
            OutlinedButton(onClick = { sessionClient.sendKey("V", "press", 1) }) { Text("Ctrl+V") }
            OutlinedButton(onClick = { sessionClient.sendKey("Z", "press", 1) }) { Text("Ctrl+Z") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { sessionClient.sendKey("Tab", "press", 2) }) { Text("Alt+Tab") }
            OutlinedButton(onClick = { sessionClient.sendKey("D", "press", 8) }) { Text("Win+D") }
            OutlinedButton(onClick = { sendChord("Escape") }) { Text("Esc") }
        }

        Text("Navigation", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { sendChord("Tab") }) { Text("Tab") }
            OutlinedButton(onClick = { sendChord("Up") }) { Text("Up") }
            OutlinedButton(onClick = { sendChord("Space") }) { Text("Space") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { sendChord("Left") }) { Text("Left") }
            OutlinedButton(onClick = { sendChord("Down") }) { Text("Down") }
            OutlinedButton(onClick = { sendChord("Right") }) { Text("Right") }
        }
    }
}

@Composable
fun RemoteScreen(sessionClient: MovoDeskSessionClient) {
    val snapshot by sessionClient.snapshot.collectAsState()
    val haptics = LocalHapticFeedback.current
    var showLockDialog by remember { mutableStateOf(false) }
    var showRecordDialog by remember { mutableStateOf(false) }

    fun media(action: String) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        sessionClient.sendMediaAction(action)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Media Playback", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { media("prev") }) { Text("Prev") }
            Button(onClick = { media("play_pause") }) { Text("Play / Pause") }
            OutlinedButton(onClick = { media("next") }) { Text("Next") }
        }
        OutlinedButton(onClick = { media("stop") }) { Text("Stop") }

        Spacer(modifier = Modifier.height(6.dp))
        Text("Volume", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { media("vol_down") }) { Text("Vol -") }
            Button(onClick = { media("mute") }) { Text("Mute") }
            OutlinedButton(onClick = { media("vol_up") }) { Text("Vol +") }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text("Capture & Recording (Requires Host Consent)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                sessionClient.requestScreenshot()
            }) { Text("Screenshot") }
            if (snapshot.isRecording) {
                Button(onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    sessionClient.stopScreenRecording()
                }) { Text("Stop Recording") }
            } else {
                Button(onClick = { showRecordDialog = true }) { Text("Start Recording") }
            }
        }
        snapshot.captureStatus?.let { status ->
            Text(status, style = MaterialTheme.typography.bodySmall)
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text("System", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        OutlinedButton(onClick = { showLockDialog = true }) {
            Text("Lock PC")
        }
    }

    if (showRecordDialog) {
        AlertDialog(
            onDismissRequest = { showRecordDialog = false },
            title = { Text("Start Screen Recording?") },
            text = { Text("Saves timestamped PNG frames locally in Videos\\MovoDesk on your PC and displays a visible REC indicator.") },
            confirmButton = {
                Button(onClick = {
                    showRecordDialog = false
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    sessionClient.startScreenRecording()
                }) { Text("Start") }
            },
            dismissButton = {
                TextButton(onClick = { showRecordDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showLockDialog) {
        AlertDialog(
            onDismissRequest = { showLockDialog = false },
            title = { Text("Lock Windows PC?") },
            text = { Text("This will immediately lock your Windows session.") },
            confirmButton = {
                Button(onClick = {
                    showLockDialog = false
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    sessionClient.sendSystemAction("lock_screen")
                }) { Text("Lock") }
            },
            dismissButton = {
                TextButton(onClick = { showLockDialog = false }) { Text("Cancel") }
            }
        )
    }
}
