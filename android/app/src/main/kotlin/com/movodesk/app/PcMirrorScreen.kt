package com.movodesk.app

import androidx.activity.compose.BackHandler
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode

/**
 * Full-screen PC Screen Mirroring view with pinch-to-zoom, pan, and tap-to-click.
 */
@Composable
fun PcMirrorScreen(
    sessionClient: MovoDeskSessionClient,
    onClose: () -> Unit
) {
    val snapshot by sessionClient.snapshot.collectAsState()
    val previewBytes by sessionClient.previewFrame.collectAsState()
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    val bmp = remember(previewBytes) {
        previewBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
    }

    BackHandler(enabled = true) {
        onClose()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 4f)
                    scale = nextScale
                    if (nextScale == 1f) {
                        offsetX = 0f
                        offsetY = 0f
                    } else {
                        offsetX += pan.x
                        offsetY += pan.y
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.CLICK)
                    },
                    onDoubleTap = {
                        scale = 1f
                        offsetX = 0f
                        offsetY = 0f
                    }
                )
            }
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "PC Screen Mirror",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offsetX,
                        translationY = offsetY
                    )
            )
        } else {
            Text(
                text = if (snapshot.isPreviewActive) "Waiting for PC frame..." else "Tap Start to mirror your Windows PC screen\n(Requires Live Screen Preview toggle ON on Windows)",
                color = Color(0xFF9CEAEF),
                fontSize = 13.sp,
                modifier = Modifier.align(Alignment.Center).padding(24.dp)
            )
        }

        // Slim floating top bar with OLED dark glass styling
        Surface(
            color = Color(0xCC090A0D),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("PC Mirror • ${"%.1f".format(scale)}x", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFF8FAFC))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (scale > 1.05f) {
                        OutlinedButton(onClick = { scale = 1f; offsetX = 0f; offsetY = 0f }) {
                            Text("1x", fontSize = 11.sp, color = Color(0xFFF8FAFC))
                        }
                    }
                    Button(
                        onClick = {
                            if (snapshot.isPreviewActive) sessionClient.stopScreenPreview()
                            else sessionClient.startScreenPreview()
                        },
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF07BEB8),
                            contentColor = Color(0xFF041213)
                        )
                    ) { Text(if (snapshot.isPreviewActive) "Stop" else "Start", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                    OutlinedButton(onClick = onClose) { Text("Close", fontSize = 11.sp, color = Color(0xFFF8FAFC)) }
                }
            }
        }
    }
}
