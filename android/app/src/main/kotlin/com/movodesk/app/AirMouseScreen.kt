package com.movodesk.app

import android.content.Context
import android.view.Surface
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.domain.AirMouseConfig
import com.movodesk.domain.AirMouseProcessor
import com.movodesk.platform.android.AirMouseSensorReader
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode

@Composable
fun AirMouseScreen(sessionClient: MovoDeskSessionClient) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val processor = remember { AirMouseProcessor() }

    var active by remember { mutableStateOf(false) }
    var sensitivity by remember { mutableFloatStateOf(950f) }
    var smoothing by remember { mutableFloatStateOf(0.35f) }
    var invertX by remember { mutableStateOf(false) }
    var invertY by remember { mutableStateOf(false) }

    val rotationDegrees = remember(context) {
        @Suppress("DEPRECATION")
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        when (wm.defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    val sensorReader = remember {
        AirMouseSensorReader(context) { wx, wy, wz, dt ->
            if (!active) return@AirMouseSensorReader
            val config = AirMouseConfig(
                sensitivity = sensitivity,
                baseSmoothingAlpha = smoothing,
                rotationDegrees = rotationDegrees,
                invertX = invertX,
                invertY = invertY
            )
            processor.processGyroSample(wx, wy, wz, dt, config)?.let { delta ->
                sessionClient.sendPointerDelta(
                    dx = delta.dx,
                    dy = delta.dy,
                    isAirMouse = true,
                    coalesced = delta.coalesced
                )
            }
        }
    }

    DisposableEffect(active) {
        if (active && sensorReader.isAvailable) {
            processor.recenter()
            sensorReader.start()
        } else {
            sensorReader.stop()
        }
        onDispose {
            sensorReader.stop()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Air Mouse (Magic Remote Mode)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (sensorReader.isAvailable)
                        "Sensor: ${sensorReader.sensorName}"
                    else
                        "No calibrated gyroscope detected — physical device required.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "Tip: Hold phone flat for 1 second after enabling so idle bias calibration settles.",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = sensorReader.isAvailable,
                onClick = {
                    active = !active
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            ) {
                Text(if (active) "Pause Air Mouse" else "Enable Air Mouse")
            }
            OutlinedButton(onClick = {
                processor.recenter()
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }) {
                Text("Recenter")
            }
        }

        // Quick click triggers for one-handed Magic Remote grip
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                modifier = Modifier.weight(1f),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.CLICK)
                }
            ) { Text("OK / Left Click") }
            OutlinedButton(
                modifier = Modifier.weight(0.8f),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    sessionClient.sendMouseButton(MouseButtonCode.RIGHT, MouseButtonAction.CLICK)
                }
            ) { Text("Right") }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text("Sensitivity: ${sensitivity.toInt()}", style = MaterialTheme.typography.bodySmall)
        Slider(value = sensitivity, onValueChange = { sensitivity = it }, valueRange = 300f..2200f)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = sensitivity == 650f, onClick = { sensitivity = 650f; smoothing = 0.25f }, label = { Text("Precision") })
            FilterChip(selected = sensitivity == 950f, onClick = { sensitivity = 950f; smoothing = 0.35f }, label = { Text("Balanced") })
            FilterChip(selected = sensitivity == 1500f, onClick = { sensitivity = 1500f; smoothing = 0.50f }, label = { Text("Fast") })
        }

        Text("Smoothing (alpha): ${"%.2f".format(smoothing)}", style = MaterialTheme.typography.bodySmall)
        Slider(value = smoothing, onValueChange = { smoothing = it }, valueRange = 0.1f..0.85f)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = invertX, onClick = { invertX = !invertX }, label = { Text("Invert X") })
            FilterChip(selected = invertY, onClick = { invertY = !invertY }, label = { Text("Invert Y") })
            OutlinedButton(onClick = {
                processor.resetCalibration()
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }) { Text("Reset Bias") }
        }
    }
}
