package com.movodesk.app

import android.content.res.Configuration
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode
import kotlin.math.roundToInt

/**
 * PC Screen Mirroring view with:
 * - Pinch-to-zoom (1x–4x), pan, double-tap zoom toggle (1x <-> 2.2x), and tap-to-click.
 * - Docked live Trackpad panel: right side in Landscape, bottom side in Portrait.
 * - Toggleable Pad button in the floating header for full-screen viewing anytime.
 */
@Composable
fun PcMirrorScreen(
    sessionClient: MovoDeskSessionClient,
    onClose: () -> Unit
) {
    val snapshot by sessionClient.snapshot.collectAsState()
    val previewBytes by sessionClient.previewFrame.collectAsState()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var showTrackpad by remember { mutableStateOf(true) }

    val bmp = remember(previewBytes) {
        previewBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
    }

    BackHandler(enabled = true) { onClose() }

    // Clean non-overlapping slim top bar (never covers the PC screen)
    val topBar: @Composable () -> Unit = {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                    Icon(
                        RemoteIcons.Back,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f).padding(start = 2.dp)) {
                    Text(
                        text = "PC Mirror",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (snapshot.isPreviewActive) "Live • ${"%.1f".format(scale)}x" else "Paused • ${"%.1f".format(scale)}x",
                        fontSize = 10.5.sp,
                        color = if (snapshot.isPreviewActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (scale > 1.05f) {
                    OutlinedButton(
                        onClick = { scale = 1f; offsetX = 0f; offsetY = 0f },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("1x", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                    Spacer(Modifier.width(4.dp))
                }
                OutlinedButton(
                    onClick = { showTrackpad = !showTrackpad },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text(
                        if (showTrackpad) "Hide Pad" else "Pad",
                        fontSize = 11.sp,
                        color = if (showTrackpad) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(Modifier.width(4.dp))
                Button(
                    onClick = {
                        if (snapshot.isPreviewActive) sessionClient.stopScreenPreview()
                        else sessionClient.startScreenPreview()
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(34.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text(if (snapshot.isPreviewActive) "Stop" else "Start", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    val mirrorContent: @Composable (Modifier) -> Unit = { mod ->
        Column(modifier = mod.background(MaterialTheme.colorScheme.background)) {
            topBar()
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 4f)
                            scale = nextScale
                            if (nextScale <= 1.01f) {
                                offsetX = 0f
                                offsetY = 0f
                            } else {
                                offsetX += pan.x
                                offsetY += pan.y
                            }
                        }
                    }
                    .pointerInput(snapshot.isPreviewActive) {
                        detectTapGestures(
                            onTap = {
                                if (snapshot.isPreviewActive) {
                                    sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.CLICK)
                                }
                            },
                            onDoubleTap = {
                                if (scale > 1.2f) {
                                    scale = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    scale = 2.2f
                                }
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
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 28.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                ActionIcons.PcMirror,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Text(
                            text = if (snapshot.isPreviewActive) "Connecting to PC display..." else "PC Screen Mirror",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = if (snapshot.isPreviewActive) {
                                "Waiting for live frames from Windows..."
                            } else {
                                "Mirror your Windows desktop right on your phone.\nEnable Live Screen Preview on PC or in Settings."
                            },
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = {
                                if (snapshot.isPreviewActive) sessionClient.stopScreenPreview()
                                else sessionClient.startScreenPreview()
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Text(
                                if (snapshot.isPreviewActive) "Stop Mirroring" else "Start Mirroring",
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    val trackpadPanel: @Composable (Modifier) -> Unit = { mod ->
        MirrorTrackpadPanel(
            sessionClient = sessionClient,
            modifier = mod
        )
    }

    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            mirrorContent(Modifier.weight(1f).fillMaxHeight())
            if (showTrackpad) {
                trackpadPanel(
                    Modifier
                        .width(205.dp)
                        .fillMaxHeight()
                        .navigationBarsPadding()
                        .statusBarsPadding()
                        .displayCutoutPadding()
                        .padding(start = 6.dp, end = 10.dp, top = 10.dp, bottom = 10.dp)
                )
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            mirrorContent(Modifier.weight(1f).fillMaxWidth())
            if (showTrackpad) {
                trackpadPanel(
                    Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .navigationBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun MirrorTrackpadPanel(
    sessionClient: MovoDeskSessionClient,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(20.dp),
        tonalElevation = 2.dp,
        modifier = modifier.border(
            1.dp,
            MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
            RoundedCornerShape(20.dp)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Glide & Tap Trackpad Surface
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.72f))
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.18f),
                        RoundedCornerShape(14.dp)
                    )
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val dx = (dragAmount.x * 1.4f).roundToInt().coerceIn(-32000, 32000).toShort()
                            val dy = (dragAmount.y * 1.4f).roundToInt().coerceIn(-32000, 32000).toShort()
                            sessionClient.sendPointerDelta(dx, dy, isAirMouse = false)
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.CLICK)
                            },
                            onDoubleTap = {
                                sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.CLICK)
                                sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.CLICK)
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "TRACKPAD\nDrag to move • Tap to click",
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                )
            }

            // Bottom Action Row: Left Click | Scroll Up | Scroll Down | Right Click
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.CLICK) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(38.dp)
                ) { Text("L", fontSize = 11.sp, fontWeight = FontWeight.Bold) }

                OutlinedButton(
                    onClick = { sessionClient.sendScrollDelta(0, 120) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(38.dp)
                ) { Text("▲", fontSize = 10.sp) }

                OutlinedButton(
                    onClick = { sessionClient.sendScrollDelta(0, -120) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(38.dp)
                ) { Text("▼", fontSize = 10.sp) }

                OutlinedButton(
                    onClick = { sessionClient.sendMouseButton(MouseButtonCode.RIGHT, MouseButtonAction.CLICK) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(38.dp)
                ) { Text("R", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}
