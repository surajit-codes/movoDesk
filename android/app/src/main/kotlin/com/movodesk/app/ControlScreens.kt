package com.movodesk.app

import android.content.res.Configuration
import android.graphics.BitmapFactory
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.domain.PointerDeltaCoalescer
import com.movodesk.domain.ScrollDeltaCoalescer
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode
import kotlinx.coroutines.delay
import kotlin.math.hypot

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteScreen(
    sessionClient: MovoDeskSessionClient,
    onSendFilesClick: () -> Unit,
    btHidConnected: Boolean = false,
    onSendBtHidTvKey: (String) -> Unit = {}
) {
    val snapshot by sessionClient.snapshot.collectAsState()
    val previewBytes by sessionClient.previewFrame.collectAsState()
    val haptics = LocalHapticFeedback.current

    var subTab by remember { mutableIntStateOf(0) } // 0 = TV Remote, 1 = Media, 2 = Presenter
    var showNumpad by remember { mutableStateOf(false) }
    var showCustomUrlDialog by remember { mutableStateOf(false) }
    var customUrlInput by remember { mutableStateOf("https://") }
    var ottStatusHint by remember { mutableStateOf<String?>(null) }
    var showLockDialog by remember { mutableStateOf(false) }
    var showRecordDialog by remember { mutableStateOf(false) }
    var showKeyboardSheet by remember { mutableStateOf(false) }
    var showGamepadSheet by remember { mutableStateOf(false) }
    var sleepTimerMins by remember { mutableIntStateOf(0) }
    var timerRunning by remember { mutableStateOf(false) }
    var elapsedSeconds by remember { mutableIntStateOf(0) }

    LaunchedEffect(sleepTimerMins) {
        if (sleepTimerMins > 0) {
            delay(sleepTimerMins * 60_000L)
            sleepTimerMins = 0
            sessionClient.sendSystemAction("sleep_pc")
        }
    }

    LaunchedEffect(timerRunning) {
        while (timerRunning) {
            delay(1000L)
            elapsedSeconds++
        }
    }

    fun tapHaptic() = haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    fun key(name: String, mods: Int = 0) {
        tapHaptic()
        if (btHidConnected && mods == 0) {
            onSendBtHidTvKey(name)
        } else {
            sessionClient.sendKey(name, action = "press", modifiers = mods)
        }
    }
    fun media(action: String) {
        tapHaptic()
        if (btHidConnected) {
            onSendBtHidTvKey(action)
        } else {
            sessionClient.sendMediaAction(action)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Sub-tab switcher: TV Remote | Media | Presenter
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = subTab == 0,
                onClick = { subTab = 0 },
                label = { Text("TV Remote", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) },
                modifier = Modifier.weight(1.1f)
            )
            FilterChip(
                selected = subTab == 1,
                onClick = { subTab = 1 },
                label = { Text("Media", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) },
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = subTab == 2,
                onClick = { subTab = 2 },
                label = { Text("Presenter", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) },
                modifier = Modifier.weight(1f)
            )
        }

        if (subTab == 1) {
            // Live Screen Preview surface (opt-in on Windows)
            if (snapshot.isPreviewActive && previewBytes != null) {
                val bmp = remember(previewBytes) {
                    previewBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                }
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Live PC Screen Preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, MovoPrimary, RoundedCornerShape(12.dp))
                    )
                }
            }

            // Large centered Play/Pause + Prev/Next (crisp vector icons, zero emoji)
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    modifier = Modifier.size(64.dp),
                    shape = CircleShape,
                    onClick = { media("prev") }
                ) { Icon(RemoteIcons.Prev, contentDescription = "Previous track", modifier = Modifier.size(24.dp)) }
                Box(
                    modifier = Modifier
                        .size(104.dp)
                        .clip(CircleShape)
                        .background(MovoPrimary)
                        .clickable { media("play_pause") },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(RemoteIcons.PlayPause, contentDescription = "Play or Pause", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(34.dp))
                }
                OutlinedButton(
                    modifier = Modifier.size(64.dp),
                    shape = CircleShape,
                    onClick = { media("next") }
                ) { Icon(RemoteIcons.Next, contentDescription = "Next track", modifier = Modifier.size(24.dp)) }
            }

            SectionLabel("VOLUME & MICROPHONE")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(modifier = Modifier.weight(1f).height(46.dp), onClick = { media("vol_down") }) { Text("Vol -") }
                OutlinedButton(modifier = Modifier.weight(1f).height(46.dp), onClick = { media("mute") }) { Text("Mute") }
                OutlinedButton(modifier = Modifier.weight(1f).height(46.dp), onClick = { media("vol_up") }) { Text("Vol +") }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(modifier = Modifier.weight(1f).height(46.dp), onClick = { media("mic_mute") }) { Text("Mic Mute") }
                OutlinedButton(modifier = Modifier.weight(1f).height(46.dp), onClick = { media("brightness_down") }) { Text("Bright -") }
                OutlinedButton(modifier = Modifier.weight(1f).height(46.dp), onClick = { media("brightness_up") }) { Text("Bright +") }
            }

            SectionLabel("SCREEN, CAPTURE & FILES")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (snapshot.isPreviewActive) {
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = { tapHaptic(); sessionClient.stopScreenPreview() }
                    ) { Text("Stop Screen", fontSize = 12.sp) }
                } else {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = { tapHaptic(); sessionClient.startScreenPreview() }
                    ) { Text("Screen", fontSize = 12.sp) }
                }
                OutlinedButton(modifier = Modifier.weight(1f), onClick = { tapHaptic(); sessionClient.requestScreenshot() }) {
                    Text("Screenshot", fontSize = 12.sp)
                }
                OutlinedButton(modifier = Modifier.weight(1f), onClick = onSendFilesClick) {
                    Text("Send Files", fontSize = 12.sp)
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (snapshot.isRecording) {
                    Button(
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = MovoDanger),
                        onClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); sessionClient.stopScreenRecording() }
                    ) { Text("Stop REC") }
                } else {
                    OutlinedButton(modifier = Modifier.weight(1f), onClick = { showRecordDialog = true }) { Text("Record") }
                }
                OutlinedButton(modifier = Modifier.weight(1f), onClick = { showKeyboardSheet = true }) { Text("Keys", fontSize = 12.sp) }
                OutlinedButton(modifier = Modifier.weight(1f), onClick = { showGamepadSheet = true }) { Text("Gamepad", fontSize = 12.sp) }
                OutlinedButton(modifier = Modifier.weight(1f), onClick = { showLockDialog = true }) { Text("Lock", fontSize = 12.sp) }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(modifier = Modifier.weight(1f), onClick = { key("H", 8) }) { Text("Voice (Win+H)", fontSize = 11.sp) }
                OutlinedButton(modifier = Modifier.weight(1f), onClick = {
                    sleepTimerMins = when (sleepTimerMins) { 0 -> 15; 15 -> 30; 30 -> 60; else -> 0 }
                }) {
                    Text(if (sleepTimerMins == 0) "Sleep Timer: Off" else "Sleep: ${sleepTimerMins}m", fontSize = 11.sp)
                }
            }

            snapshot.uploadProgress?.let { prog ->
                LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth())
            }
            snapshot.fileTransferStatus?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MovoSecondary)
            }
            snapshot.captureStatus?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MovoMuted)
            }
        } else if (subTab == 0) {
            // FULL SMART TV REMOTE (Bluetooth HID or Wi-Fi / BLE)
            val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

            fun launchOtt(appId: String, label: String) {
                tapHaptic()
                if (btHidConnected) {
                    ottStatusHint = "Direct TV app launch requires a TV companion/ADB mode."
                } else {
                    ottStatusHint = "Launching $label on Windows PC..."
                    sessionClient.launchApp(appId)
                }
            }

            val topUtilityRow: @Composable () -> Unit = {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvIconPill(RemoteIcons.Power, "Sleep", Modifier.weight(1f)) {
                        if (btHidConnected) ottStatusHint = "Use TV power button (HID cannot wake/sleep TV)."
                        else sessionClient.sendSystemAction("sleep_pc")
                    }
                    TvIconPill(RemoteIcons.InputSource, "Input", Modifier.weight(1f)) {
                        if (btHidConnected) onSendBtHidTvKey("Menu") else key("P", 8)
                    }
                    TvIconPill(NavIcons.Settings, "Settings", Modifier.weight(1f)) {
                        if (btHidConnected) onSendBtHidTvKey("Menu") else key("I", 8)
                    }
                    TvIconPill(RemoteIcons.Mic, "Voice", Modifier.weight(1f)) {
                        if (btHidConnected) onSendBtHidTvKey("Voice") else key("H", 8)
                    }
                }
            }

            val dPadBlock: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier
                            .size(210.dp)
                            .clip(CircleShape)
                            .background(MovoSurface),
                        contentAlignment = Alignment.Center
                    ) {
                        TextButton(onClick = { key("Up") }, modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp)) {
                            Icon(RemoteIcons.ChevronUp, contentDescription = "Up", tint = MovoText, modifier = Modifier.size(26.dp))
                        }
                        TextButton(onClick = { key("Down") }, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)) {
                            Icon(RemoteIcons.ChevronDown, contentDescription = "Down", tint = MovoText, modifier = Modifier.size(26.dp))
                        }
                        TextButton(onClick = { key("Left") }, modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp)) {
                            Icon(RemoteIcons.ChevronLeft, contentDescription = "Left", tint = MovoText, modifier = Modifier.size(26.dp))
                        }
                        TextButton(onClick = { key("Right") }, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp)) {
                            Icon(RemoteIcons.ChevronRight, contentDescription = "Right", tint = MovoText, modifier = Modifier.size(26.dp))
                        }
                        Box(
                            modifier = Modifier
                                .size(82.dp)
                                .clip(CircleShape)
                                .background(MovoPrimary)
                                .clickable { key("Enter") },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("OK", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimary)
                        }
                    }

                    // Primary Navigation row directly beneath D-Pad
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvIconPill(RemoteIcons.Back, "Back", Modifier.weight(1f)) {
                            if (btHidConnected) onSendBtHidTvKey("Back") else key("Left", 2)
                        }
                        TvIconPill(RemoteIcons.Home, "Home", Modifier.weight(1f)) {
                            if (btHidConnected) onSendBtHidTvKey("Home") else key("D", 8)
                        }
                        TvIconPill(RemoteIcons.Menu, "Menu", Modifier.weight(1f)) {
                            if (btHidConnected) onSendBtHidTvKey("Menu") else key("Tab", 2)
                        }
                    }
                }
            }

            val rockersAndOttBlock: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Vertical Vol +/- | Center Play+Mute | Vertical Ch/Pg +/-
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VerticalRocker(
                            label = "VOL",
                            onUp = { media("vol_up") },
                            onDown = { media("vol_down") }
                        )
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(MovoPrimary)
                                    .clickable { media("play_pause") },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(RemoteIcons.PlayPause, contentDescription = "Play or Pause", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(28.dp))
                            }
                            TvIconPill(RemoteIcons.VolumeOff, "Mute", Modifier.width(96.dp)) { media("mute") }
                        }
                        VerticalRocker(
                            label = "CH",
                            onUp = { key("PageUp") },
                            onDown = { key("PageDown") }
                        )
                    }

                    // Transport strip: Prev / Rewind / FF / Next / 0-9 Pad (crisp vector icons)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TvIconOnlyBtn(RemoteIcons.Prev, "Previous", Modifier.weight(1f)) { media("prev") }
                        TvIconOnlyBtn(RemoteIcons.Rewind, "Rewind", Modifier.weight(1f)) {
                            if (btHidConnected) onSendBtHidTvKey("rewind") else key("Left")
                        }
                        TvIconOnlyBtn(RemoteIcons.FastForward, "Fast Forward", Modifier.weight(1f)) {
                            if (btHidConnected) onSendBtHidTvKey("fast_forward") else key("Right")
                        }
                        TvIconOnlyBtn(RemoteIcons.Next, "Next", Modifier.weight(1f)) { media("next") }
                        TvPillBtn(if (showNumpad) "Hide" else "0–9", Modifier.weight(1.1f)) { showNumpad = !showNumpad }
                    }

                    if (showNumpad) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9")).forEach { row ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    row.forEach { digit ->
                                        TvPillBtn(digit, Modifier.weight(1f)) { key("D$digit") }
                                    }
                                }
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TvIconOnlyBtn(RemoteIcons.VolumeOff, "Mute", Modifier.weight(1f)) { media("mute") }
                                TvPillBtn("0", Modifier.weight(1f)) { key("D0") }
                                TvIconOnlyBtn(RemoteIcons.Backspace, "Backspace", Modifier.weight(1f)) { key("Backspace") }
                            }
                        }
                    }

                    // OTT Quick-Launch Grid
                    SectionLabel("QUICK LAUNCH APPS")
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OttPill("YouTube", Modifier.weight(1f)) { launchOtt("youtube", "YouTube") }
                            OttPill("Prime Video", Modifier.weight(1f)) { launchOtt("prime_video", "Prime Video") }
                            OttPill("Netflix", Modifier.weight(1f)) { launchOtt("netflix", "Netflix") }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OttPill("JioHotstar", Modifier.weight(1f)) { launchOtt("hotstar", "JioHotstar") }
                            OttPill("Spotify", Modifier.weight(1f)) { launchOtt("spotify", "Spotify") }
                            OttPill("Custom URL", Modifier.weight(1f)) {
                                if (btHidConnected) {
                                    ottStatusHint = "Direct TV app launch requires a TV companion/ADB mode."
                                } else {
                                    showCustomUrlDialog = true
                                }
                            }
                        }
                    }
                    ottStatusHint?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MovoSecondary)
                    }
                }
            }

            topUtilityRow()
            if (isLandscape) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) { dPadBlock() }
                    Box(modifier = Modifier.weight(1.25f)) { rockersAndOttBlock() }
                }
            } else {
                dPadBlock()
                rockersAndOttBlock()
            }
        } else {
            // PRESENTER SUB-TAB
            val mins = elapsedSeconds / 60
            val secs = elapsedSeconds % 60
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("PRESENTER TIMER", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MovoMuted)
                    Text("%02d:%02d".format(mins, secs), fontSize = 44.sp, fontWeight = FontWeight.Bold, color = MovoPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { timerRunning = !timerRunning }) {
                            Text(if (timerRunning) "Pause" else "Start")
                        }
                        OutlinedButton(onClick = { timerRunning = false; elapsedSeconds = 0 }) {
                            Text("Reset")
                        }
                    }
                }
            }

            // Big Prev / Next Slide buttons
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    modifier = Modifier.weight(1f).height(96.dp),
                    shape = RoundedCornerShape(16.dp),
                    onClick = { key("Left") }
                ) { Text("◀\nPrev Slide", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                Button(
                    modifier = Modifier.weight(1.3f).height(96.dp),
                    shape = RoundedCornerShape(16.dp),
                    onClick = { key("Right") }
                ) { Text("Next Slide\n▶", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    modifier = Modifier.weight(1f).height(52.dp),
                    onClick = { key("F5") }
                ) { Text("Start (F5)") }
                OutlinedButton(
                    modifier = Modifier.weight(1f).height(52.dp),
                    onClick = { key("Escape") }
                ) { Text("End (Esc)") }
            }
            OutlinedButton(
                modifier = Modifier.fillMaxWidth().height(52.dp),
                onClick = { key("B") }
            ) { Text("Black Screen (B)") }
        }
        Spacer(modifier = Modifier.height(6.dp))
    }

    if (showKeyboardSheet) {
        ModalBottomSheet(onDismissRequest = { showKeyboardSheet = false }) {
            KeyboardPanel(sessionClient)
        }
    }

    if (showGamepadSheet) {
        ModalBottomSheet(onDismissRequest = { showGamepadSheet = false }, containerColor = MovoBg) {
            Box(modifier = Modifier.fillMaxWidth().height(540.dp)) {
                GamepadScreen(sessionClient)
            }
        }
    }

    if (showRecordDialog) {
        AlertDialog(
            onDismissRequest = { showRecordDialog = false },
            title = { Text("Start Screen Recording?") },
            text = { Text("Saves timestamped PNG frames locally in Videos\\MovoDesk on your PC with a visible REC indicator.") },
            confirmButton = {
                Button(onClick = {
                    showRecordDialog = false
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    sessionClient.startScreenRecording()
                }) { Text("Start") }
            },
            dismissButton = { TextButton(onClick = { showRecordDialog = false }) { Text("Cancel") } }
        )
    }

    if (showLockDialog) {
        AlertDialog(
            onDismissRequest = { showLockDialog = false },
            title = { Text("Lock Windows PC?") },
            text = { Text("This immediately locks your Windows session.") },
            confirmButton = {
                Button(onClick = {
                    showLockDialog = false
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    sessionClient.sendSystemAction("lock_screen")
                }) { Text("Lock") }
            },
            dismissButton = { TextButton(onClick = { showLockDialog = false }) { Text("Cancel") } }
        )
    }

    if (showCustomUrlDialog) {
        AlertDialog(
            onDismissRequest = { showCustomUrlDialog = false },
            title = { Text("Launch Custom HTTPS URL") },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = customUrlInput,
                    onValueChange = { customUrlInput = it },
                    label = { Text("https://...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    showCustomUrlDialog = false
                    sessionClient.launchUrl(customUrlInput.trim())
                    ottStatusHint = "Requested URL launch on Windows PC"
                }) { Text("Launch") }
            },
            dismissButton = { TextButton(onClick = { showCustomUrlDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun TvIconPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        color = MovoSurfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 6.dp)
        ) {
            Icon(icon, contentDescription = label, tint = MovoText, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MovoText, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun TvIconOnlyBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        color = MovoSurfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = contentDescription, tint = MovoText, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun TvPillBtn(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        color = MovoSurfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MovoText, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun OttPill(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        color = MovoSurface,
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 2.dp,
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MovoSecondary, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun VerticalRocker(label: String, onUp: () -> Unit, onDown: () -> Unit) {
    Column(
        modifier = Modifier
            .width(66.dp)
            .clip(RoundedCornerShape(32.dp))
            .background(MovoSurfaceVariant),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().height(50.dp).clickable(onClick = onUp),
            contentAlignment = Alignment.Center
        ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MovoText) }
        Text(label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MovoSecondary)
        Box(
            modifier = Modifier.fillMaxWidth().height(50.dp).clickable(onClick = onDown),
            contentAlignment = Alignment.Center
        ) { Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MovoText) }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = MovoMuted,
        modifier = Modifier.fillMaxWidth()
    )
}

/**
 * Full-bleed WiMouse-inspired touchpad:
 * - #071013 OLED touch surface with subtle #75ABBC border and dedicated right-edge scroll strip
 * - Clean flat Left / Middle / Right + Drag bar pinned to the bottom
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackpadScreen(
    sessionClient: MovoDeskSessionClient,
    sensitivity: Float,
    scrollSpeed: Float = 3.0f,
    airMouseEnabled: Boolean = false,
    onToggleAirMouse: () -> Unit = {}
) {
    val snapshot by sessionClient.snapshot.collectAsState()
    val haptics = LocalHapticFeedback.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var dragLocked by remember { mutableStateOf(false) }
    var showKeyboardSheet by remember { mutableStateOf(false) }
    val pointerCoalescer = remember { PointerDeltaCoalescer() }
    val scrollCoalescer = remember { ScrollDeltaCoalescer() }

    Column(modifier = Modifier.fillMaxSize().background(MovoBg)) {
        // Touchpad + right-edge scroll strip
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .border(1.dp, MovoSecondary.copy(alpha = 0.25f))
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(sensitivity, scrollSpeed) {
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
                                        scrollCoalescer.add(-dx, dy, scale = scrollSpeed)
                                        scrollCoalescer.drain()?.let { (sx, sy) ->
                                            sessionClient.sendScrollDelta(sx, sy)
                                        }
                                    } else {
                                        pointerCoalescer.add(dx, dy, sensitivity = sensitivity)
                                        pointerCoalescer.drain()?.let { d ->
                                            sessionClient.sendPointerDelta(d.dx, d.dy, isAirMouse = false, coalesced = d.coalesced)
                                        }
                                    }
                                }

                                prevCentroidX = cx
                                prevCentroidY = cy
                                prevCount = pressed.size
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
            ) {
                Text(
                    text = "${snapshot.lastRttMs?.let { "${it}ms" } ?: "—"} • ${"%.1f".format(sensitivity)}x",
                    fontSize = 11.sp,
                    color = MovoMuted.copy(alpha = 0.6f),
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                )
                TextButton(
                    onClick = { showKeyboardSheet = true },
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
                ) { Text("Keys", fontSize = 12.sp, color = MovoSecondary) }
            }

            // Sleek right-edge vertical scroll strip (matching Air Mouse rail)
            Box(
                modifier = Modifier
                    .width(42.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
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
                    modifier = Modifier.fillMaxHeight().padding(vertical = 76.dp)
                ) {
                    Text("▲", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "S\nC\nR\nO\nL\nL",
                        fontSize = 9.sp,
                        lineHeight = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("▼", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        // Slim flat button bar with direct Air Mouse ON/OFF toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isLandscape) 42.dp else 52.dp)
                .background(MovoSurface),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            FlatPadButton("Left", modifier = Modifier.weight(1.1f).fillMaxHeight()) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.CLICK)
            }
            PadDivider()
            FlatPadButton("Mid", modifier = Modifier.weight(0.7f).fillMaxHeight()) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                sessionClient.sendMouseButton(MouseButtonCode.MIDDLE, MouseButtonAction.CLICK)
            }
            PadDivider()
            FlatPadButton("Right", modifier = Modifier.weight(1.1f).fillMaxHeight()) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                sessionClient.sendMouseButton(MouseButtonCode.RIGHT, MouseButtonAction.CLICK)
            }
            PadDivider()
            FlatPadButton(
                label = if (dragLocked) "Drag ●" else "Drag",
                active = dragLocked,
                modifier = Modifier.weight(0.8f).fillMaxHeight()
            ) {
                dragLocked = !dragLocked
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                sessionClient.sendMouseButton(MouseButtonCode.LEFT, if (dragLocked) MouseButtonAction.DOWN else MouseButtonAction.UP)
            }
            PadDivider()
            FlatPadButton(
                label = if (airMouseEnabled) "Air: ON" else "Air: OFF",
                active = airMouseEnabled,
                modifier = Modifier.weight(0.95f).fillMaxHeight()
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleAirMouse()
            }
        }
    }

    if (showKeyboardSheet) {
        ModalBottomSheet(onDismissRequest = { showKeyboardSheet = false }) {
            KeyboardPanel(sessionClient)
        }
    }
}

@Composable
private fun FlatPadButton(
    label: String,
    active: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .background(if (active) MovoPrimary.copy(alpha = 0.22f) else MovoSurface)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (active) MovoPrimary else MovoText
        )
    }
}

@Composable
private fun PadDivider() {
    Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(MovoSecondary.copy(alpha = 0.28f)))
}
