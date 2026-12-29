package com.movodesk.app

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.domain.GamepadLogic
import com.movodesk.domain.GamepadMapping
import com.movodesk.platform.android.BtHidController
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode
import kotlin.math.hypot
import kotlin.math.roundToInt

private val MovoHighlight = Color(0xFFC4FFF9)

/**
 * Dedicated multi-touch FPS & Console Gamepad controller.
 * - Independent pointerId tracking lets Move (left stick), Aim (right look pad), and Fire/Actions run simultaneously.
 * - Zero-driver PC Keyboard+Mouse emulation via SendInput (or native BT HID reports when serverless).
 * - Guaranteed release-all on tab exit, phone lock/background, or disconnect.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GamepadScreen(
    sessionClient: MovoDeskSessionClient,
    btHidConnected: Boolean = false,
    btHidController: BtHidController? = null,
    gyroAimEnabled: Boolean = false,
    onToggleGyroAim: (Boolean) -> Unit = {}
) {
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var preset by remember { mutableStateOf("FPS") } // FPS | Console
    var xInputMode by remember { mutableStateOf(false) } // false = Keyboard+Mouse (WASD), true = Xbox 360 (Analog XInput)
    var mapping by remember { mutableStateOf(GamepadMapping()) }
    var showMappingSheet by remember { mutableStateOf(false) }

    // Analog XInput state (XInput standard bit positions)
    var xiButtons by remember { mutableStateOf(0) }
    var xiLx by remember { mutableStateOf(0.toShort()) }
    var xiLy by remember { mutableStateOf(0.toShort()) }
    var xiRx by remember { mutableStateOf(0.toShort()) }
    var xiRy by remember { mutableStateOf(0.toShort()) }
    var xiLt by remember { mutableStateOf(0.toUByte()) }
    var xiRt by remember { mutableStateOf(0.toUByte()) }

    fun pushXInputState() {
        if (!xInputMode || btHidConnected) return
        sessionClient.sendGamepadState(
            buttons = xiButtons.toUShort(),
            leftStickX = xiLx,
            leftStickY = xiLy,
            rightStickX = xiRx,
            rightStickY = xiRy,
            leftTrigger = xiLt,
            rightTrigger = xiRt
        )
    }

    fun applyRadialDeadzone(nx: Float, ny: Float, deadZone: Float): Pair<Short, Short> {
        val mag = hypot(nx.toDouble(), ny.toDouble()).toFloat()
        if (mag < deadZone || mag <= 0.0001f) return 0.toShort() to 0.toShort()
        val scaled = ((mag - deadZone) / (1f - deadZone)).coerceIn(0f, 1f)
        val sx = (nx / mag) * scaled
        val sy = (-ny / mag) * scaled // Invert screen Y so UP = +32767 in XInput
        return (sx * 32767f).roundToInt().coerceIn(-32768, 32767).toShort() to
            (sy * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
    }

    fun setXiButton(mask: Int, held: Boolean) {
        val next = if (held) xiButtons or mask else xiButtons and mask.inv()
        if (next != xiButtons) {
            xiButtons = next
            pushXInputState()
        }
    }

    // Track currently held keys and mouse buttons across independent multi-touch pointers.
    val heldKeys = remember { mutableSetOf<String>() }
    var stickKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    val buttonHeldKeys = remember { mutableSetOf<String>() }
    var heldLeftMouse by remember { mutableStateOf(false) }
    var heldRightMouse by remember { mutableStateOf(false) }

    fun pushHidKeyboardState() {
        var modMask = 0
        val usages = mutableSetOf<Int>()
        for (k in heldKeys) {
            val bit = GamepadLogic.canonicalToHidModifierBit(k)
            if (bit != 0) {
                modMask = modMask or bit
            } else {
                GamepadLogic.canonicalToHidUsage(k)?.let { usages.add(it) }
            }
        }
        btHidController?.sendKeyboardState(modMask, usages)
    }

    fun pushHidMouseButtons() {
        val mask = (if (heldLeftMouse) 0x01 else 0) or (if (heldRightMouse) 0x02 else 0)
        btHidController?.sendMouseReport(mask, 0, 0, 0)
    }

    fun syncHeldKeys() {
        val next = stickKeys + buttonHeldKeys
        val (downs, ups) = GamepadLogic.diffHeldKeys(heldKeys, next)
        if (downs.isEmpty() && ups.isEmpty()) return
        heldKeys.clear()
        heldKeys.addAll(next)

        if (btHidConnected) {
            pushHidKeyboardState()
        } else {
            downs.forEach { sessionClient.sendKey(it, action = "down", modifiers = 0) }
            ups.forEach { sessionClient.sendKey(it, action = "up", modifiers = 0) }
        }
    }

    fun setStickKeys(nextStick: Set<String>) {
        if (stickKeys == nextStick) return
        stickKeys = nextStick
        syncHeldKeys()
    }

    fun setButtonKeyHeld(key: String, pressed: Boolean) {
        val changed = if (pressed) buttonHeldKeys.add(key) else buttonHeldKeys.remove(key)
        if (changed) {
            haptics.performHapticFeedback(if (pressed) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove)
            syncHeldKeys()
        }
    }

    fun setMouseHeld(button: MouseButtonCode, pressed: Boolean) {
        if (button == MouseButtonCode.LEFT) {
            if (heldLeftMouse == pressed) return
            heldLeftMouse = pressed
        } else if (button == MouseButtonCode.RIGHT) {
            if (heldRightMouse == pressed) return
            heldRightMouse = pressed
        }
        haptics.performHapticFeedback(if (pressed) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove)
        if (btHidConnected) {
            pushHidMouseButtons()
        } else {
            sessionClient.sendMouseButton(
                button,
                if (pressed) MouseButtonAction.DOWN else MouseButtonAction.UP
            )
        }
    }

    fun sendLookDelta(rawDx: Float, rawDy: Float) {
        val dx = (rawDx * mapping.aimSensitivity).roundToInt().coerceIn(-64, 64)
        val dy = (rawDy * mapping.aimSensitivity).roundToInt().coerceIn(-64, 64)
        if (dx == 0 && dy == 0) return
        if (btHidConnected) {
            val mask = (if (heldLeftMouse) 0x01 else 0) or (if (heldRightMouse) 0x02 else 0)
            btHidController?.sendMouseReport(mask, dx, dy, 0)
        } else {
            sessionClient.sendPointerDelta(dx.toShort(), dy.toShort(), isAirMouse = false, coalesced = false)
        }
    }

    fun releaseAllInputs() {
        val toRelease = heldKeys.toList()
        heldKeys.clear()
        stickKeys = emptySet()
        buttonHeldKeys.clear()
        val relL = heldLeftMouse
        val relR = heldRightMouse
        heldLeftMouse = false
        heldRightMouse = false

        val wasXi = xInputMode && (xiButtons != 0 || xiLx != 0.toShort() || xiLy != 0.toShort() || xiRx != 0.toShort() || xiRy != 0.toShort() || xiLt != 0.toUByte() || xiRt != 0.toUByte())
        xiButtons = 0
        xiLx = 0
        xiLy = 0
        xiRx = 0
        xiRy = 0
        xiLt = 0u
        xiRt = 0u

        if (btHidConnected) {
            btHidController?.releaseAll()
        } else {
            toRelease.forEach { sessionClient.sendKey(it, action = "up", modifiers = 0) }
            if (relL) sessionClient.sendMouseButton(MouseButtonCode.LEFT, MouseButtonAction.UP)
            if (relR) sessionClient.sendMouseButton(MouseButtonCode.RIGHT, MouseButtonAction.UP)
            if (wasXi || xInputMode) {
                sessionClient.sendGamepadState(0u, 0, 0, 0, 0, 0u, 0u)
            }
        }
    }

    // Release every held key/button on tab leave, screen lock, or app backgrounding.
    DisposableEffect(lifecycleOwner, btHidConnected) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                releaseAllInputs()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            releaseAllInputs()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF060E10), Color(0xFF0A1719), Color(0xFF060D0F))
                )
            )
    ) {
        // Right-side full touch-look / camera surface underneath the FPS action arc
        if (preset == "FPS") {
            MultiTouchLookPad(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxWidth(0.56f)
                    .fillMaxHeight(),
                onLookDelta = { dx, dy -> sendLookDelta(dx, dy) }
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = if (isLandscape) 14.dp else 10.dp, vertical = if (isLandscape) 6.dp else 10.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Compact top bar: preset switcher, Pause/Map, Weapon slots (1-4), Gyro toggle, Customize button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    PresetPill("WASD", !xInputMode) { releaseAllInputs(); xInputMode = false }
                    PresetPill("XInput", xInputMode) { releaseAllInputs(); xInputMode = true; preset = "Console" }
                    if (!xInputMode) {
                        PresetPill("FPS", preset == "FPS") { releaseAllInputs(); preset = "FPS" }
                        PresetPill("Console", preset == "Console") { releaseAllInputs(); preset = "Console" }
                    }
                    if (!xInputMode && preset == "FPS") {
                        Spacer(modifier = Modifier.width(4.dp))
                        WeaponSlotPill("1") { setButtonKeyHeld("D1", true); setButtonKeyHeld("D1", false) }
                        WeaponSlotPill("2") { setButtonKeyHeld("D2", true); setButtonKeyHeld("D2", false) }
                        WeaponSlotPill("3") { setButtonKeyHeld("D3", true); setButtonKeyHeld("D3", false) }
                        WeaponSlotPill("4") { setButtonKeyHeld("D4", true); setButtonKeyHeld("D4", false) }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    PresetPill(if (gyroAimEnabled) "Gyro ON" else "Gyro", gyroAimEnabled) {
                        onToggleGyroAim(!gyroAimEnabled)
                    }
                    Surface(
                        color = Color(0xFF102427),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .border(1.dp, MovoSecondary.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                            .clickable { showMappingSheet = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(GamepadIcons.Sliders, contentDescription = "Map", tint = MovoHighlight, modifier = Modifier.size(14.dp))
                            Text("Map", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MovoHighlight)
                        }
                    }
                }
            }

            if (!isLandscape) {
                Text(
                    text = "Rotate to Landscape for full two-thumb FPS layout",
                    fontSize = 11.sp,
                    color = MovoSecondary.copy(alpha = 0.85f),
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
            }

            // Main Controls Area
            if (preset == "FPS") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    // Left Side: Pause/Map micro cluster + Big Analog Thumbstick (WASD + edge Shift) + Sprint/Grenade
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(bottom = if (isLandscape) 6.dp else 14.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TactileActionButton(
                                icon = GamepadIcons.Pause,
                                label = "ESC",
                                size = 44.dp,
                                onPressChange = { setButtonKeyHeld(mapping.pauseKey, it) }
                            )
                            TactileActionButton(
                                icon = GamepadIcons.Map,
                                label = mapping.mapKey.uppercase(),
                                size = 44.dp,
                                onPressChange = { setButtonKeyHeld(mapping.mapKey, it) }
                            )
                            TactileActionButton(
                                icon = GamepadIcons.Sprint,
                                label = "RUN",
                                size = 44.dp,
                                onPressChange = { setButtonKeyHeld(mapping.sprintKey, it) }
                            )
                        }

                        MultiTouchThumbStick(
                            label = if (stickKeys.contains(mapping.sprintKey)) "SPRINT" else "WASD",
                            sizeDp = if (isLandscape) 152.dp else 132.dp,
                            activeGlow = stickKeys.isNotEmpty(),
                            onAxis = { nx, ny ->
                                val axis = GamepadLogic.computeAxisState(nx, ny, mapping.deadZone)
                                setStickKeys(
                                    axis.toKeySet(
                                        sprintKey = mapping.sprintKey,
                                        edgeSprintEnabled = mapping.edgeSprint
                                    )
                                )
                            }
                        )
                    }

                    // Right Side: Mathematically non-overlapping radial arc around FIRE (>= 16dp clearance)
                    androidx.compose.foundation.layout.BoxWithConstraints(
                        modifier = Modifier
                            .width(if (isLandscape) 268.dp else 218.dp)
                            .height(if (isLandscape) 216.dp else 198.dp)
                    ) {
                        val s = if (isLandscape) 1f else 0.80f
                        val w = maxWidth
                        val h = maxHeight

                        val fireSize = (72.dp * s)
                        val adsSize = (50.dp * s)
                        val jumpSize = (50.dp * s)
                        val auxSize = (46.dp * s)

                        // FIRE (LMB) — bottom-right anchor
                        TactileActionButton(
                            icon = GamepadIcons.Crosshair,
                            label = "FIRE",
                            size = fireSize,
                            accent = Color(0xFFFF6B6B),
                            onPressChange = { setMouseHeld(MouseButtonCode.LEFT, it) },
                            modifier = Modifier.offset(x = w - fireSize - 6.dp, y = h - fireSize - 6.dp)
                        )
                        // JUMP (Space) — directly above Fire on right edge
                        TactileActionButton(
                            icon = GamepadIcons.Jump,
                            label = "JUMP",
                            size = jumpSize,
                            onPressChange = { setButtonKeyHeld(mapping.jumpKey, it) },
                            modifier = Modifier.offset(x = w - jumpSize - 10.dp, y = h - fireSize - jumpSize - 24.dp)
                        )
                        // ADS (RMB) — above-left of Fire (diagonal inner arc)
                        TactileActionButton(
                            icon = GamepadIcons.Scope,
                            label = "ADS",
                            size = adsSize,
                            accent = MovoHighlight,
                            onPressChange = { setMouseHeld(MouseButtonCode.RIGHT, it) },
                            modifier = Modifier.offset(x = w - fireSize - adsSize - 18.dp, y = h - fireSize - adsSize - 10.dp)
                        )
                        // RELOAD (R) — left of Fire on bottom row
                        TactileActionButton(
                            icon = GamepadIcons.Reload,
                            label = mapping.reloadKey,
                            size = auxSize,
                            onPressChange = { setButtonKeyHeld(mapping.reloadKey, it) },
                            modifier = Modifier.offset(x = w - fireSize - auxSize - 26.dp, y = h - auxSize - 8.dp)
                        )
                        // CROUCH (C / Ctrl) — outer left bottom row
                        TactileActionButton(
                            icon = GamepadIcons.Crouch,
                            label = if (mapping.crouchKey == "LeftCtrl") "CTRL" else mapping.crouchKey,
                            size = auxSize,
                            onPressChange = { setButtonKeyHeld(mapping.crouchKey, it) },
                            modifier = Modifier.offset(x = w - fireSize - auxSize * 2 - 42.dp, y = h - auxSize - 8.dp)
                        )
                        // INTERACT (E / F) — outer left mid row
                        TactileActionButton(
                            icon = GamepadIcons.Interact,
                            label = mapping.interactKey,
                            size = auxSize,
                            onPressChange = { setButtonKeyHeld(mapping.interactKey, it) },
                            modifier = Modifier.offset(x = w - fireSize - adsSize - auxSize - 34.dp, y = h - fireSize - adsSize - 2.dp)
                        )
                        // GRENADE (G) — top of inner arc above ADS
                        TactileActionButton(
                            icon = GamepadIcons.Grenade,
                            label = mapping.grenadeKey,
                            size = auxSize,
                            onPressChange = { setButtonKeyHeld(mapping.grenadeKey, it) },
                            modifier = Modifier.offset(x = w - fireSize - adsSize - 12.dp, y = h - fireSize - adsSize - auxSize - 26.dp)
                        )
                    }
                }
            } else {
                // Console / Arcade Mode (Xbox / PS-style)
                Column(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ShoulderButton("LT", Modifier.weight(1f)) { held ->
                            if (xInputMode) { xiLt = if (held) 255u else 0u; pushXInputState() }
                            else setMouseHeld(MouseButtonCode.RIGHT, held)
                        }
                        ShoulderButton("LB", Modifier.weight(1f)) { held ->
                            if (xInputMode) setXiButton(0x0100, held)
                            else setButtonKeyHeld("Q", held)
                        }
                        Spacer(modifier = Modifier.weight(0.5f))
                        ShoulderButton("RB", Modifier.weight(1f)) { held ->
                            if (xInputMode) setXiButton(0x0200, held)
                            else setButtonKeyHeld("E", held)
                        }
                        ShoulderButton("RT", Modifier.weight(1f)) { held ->
                            if (xInputMode) { xiRt = if (held) 255u else 0u; pushXInputState() }
                            else setMouseHeld(MouseButtonCode.LEFT, held)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            MultiTouchThumbStick(
                                label = if (xInputMode) "L-ANALOG" else "L-STICK",
                                sizeDp = if (isLandscape) 128.dp else 112.dp,
                                activeGlow = stickKeys.isNotEmpty() || (xInputMode && (xiLx != 0.toShort() || xiLy != 0.toShort())),
                                onAxis = { nx, ny ->
                                    if (xInputMode) {
                                        val (lx, ly) = applyRadialDeadzone(nx, ny, mapping.deadZone)
                                        if (lx != xiLx || ly != xiLy) {
                                            xiLx = lx; xiLy = ly; pushXInputState()
                                        }
                                    } else {
                                        val axis = GamepadLogic.computeAxisState(nx, ny, mapping.deadZone)
                                        setStickKeys(axis.toKeySet(edgeSprintEnabled = false))
                                    }
                                }
                            )
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                DPadHoldBtn("▲") { if (xInputMode) setXiButton(0x0001, it) else setButtonKeyHeld("Up", it) }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    DPadHoldBtn("◀") { if (xInputMode) setXiButton(0x0004, it) else setButtonKeyHeld("Left", it) }
                                    DPadHoldBtn("▼") { if (xInputMode) setXiButton(0x0002, it) else setButtonKeyHeld("Down", it) }
                                    DPadHoldBtn("▶") { if (xInputMode) setXiButton(0x0008, it) else setButtonKeyHeld("Right", it) }
                                }
                            }
                        }

                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                TactileFaceButton("Y", Color(0xFFFACC15)) { if (xInputMode) setXiButton(0x8000, it) else setButtonKeyHeld("F", it) }
                                Row(horizontalArrangement = Arrangement.spacedBy(34.dp)) {
                                    TactileFaceButton("X", Color(0xFF38BDF8)) { if (xInputMode) setXiButton(0x4000, it) else setButtonKeyHeld("R", it) }
                                    TactileFaceButton("B", Color(0xFFF87171)) { if (xInputMode) setXiButton(0x2000, it) else setButtonKeyHeld("C", it) }
                                }
                                TactileFaceButton("A", MovoPrimary) { if (xInputMode) setXiButton(0x1000, it) else setButtonKeyHeld("Space", it) }
                            }
                            MultiTouchThumbStick(
                                label = if (xInputMode) "R-ANALOG" else "R-STICK",
                                sizeDp = if (isLandscape) 108.dp else 98.dp,
                                activeGlow = xInputMode && (xiRx != 0.toShort() || xiRy != 0.toShort()),
                                onAxis = { nx, ny ->
                                    if (xInputMode) {
                                        val (rx, ry) = applyRadialDeadzone(nx, ny, mapping.deadZone)
                                        if (rx != xiRx || ry != xiRy) {
                                            xiRx = rx; xiRy = ry; pushXInputState()
                                        }
                                    } else {
                                        sendLookDelta(nx * 14f, ny * 14f)
                                    }
                                }
                            )
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ShoulderButton(if (xInputMode) "Back" else "Select / Tab", Modifier.weight(1f)) {
                            if (xInputMode) setXiButton(0x0020, it) else setButtonKeyHeld("Tab", it)
                        }
                        ShoulderButton(if (xInputMode) "Start" else "Start / Esc", Modifier.weight(1f)) {
                            if (xInputMode) setXiButton(0x0010, it) else setButtonKeyHeld("Escape", it)
                        }
                    }
                }
            }
        }
    }

    if (showMappingSheet) {
        ModalBottomSheet(
            onDismissRequest = { showMappingSheet = false },
            containerColor = MovoSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Customize FPS Mapping", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = MovoText)

                Text("Crouch Key", fontSize = 12.sp, color = MovoMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = mapping.crouchKey == "C", onClick = { mapping = mapping.copy(crouchKey = "C") }, label = { Text("C") })
                    FilterChip(selected = mapping.crouchKey == "LeftCtrl", onClick = { mapping = mapping.copy(crouchKey = "LeftCtrl") }, label = { Text("Left Ctrl") })
                }

                Text("Interact Key", fontSize = 12.sp, color = MovoMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = mapping.interactKey == "E", onClick = { mapping = mapping.copy(interactKey = "E") }, label = { Text("E") })
                    FilterChip(selected = mapping.interactKey == "F", onClick = { mapping = mapping.copy(interactKey = "F") }, label = { Text("F") })
                }

                Text("Map Key", fontSize = 12.sp, color = MovoMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = mapping.mapKey == "Tab", onClick = { mapping = mapping.copy(mapKey = "Tab") }, label = { Text("Tab") })
                    FilterChip(selected = mapping.mapKey == "M", onClick = { mapping = mapping.copy(mapKey = "M") }, label = { Text("M") })
                }

                Text("Joystick Dead-Zone: ${"%.2f".format(mapping.deadZone)}", fontSize = 12.sp, color = MovoMuted)
                Slider(
                    value = mapping.deadZone,
                    onValueChange = { mapping = mapping.copy(deadZone = it) },
                    valueRange = 0.08f..0.45f
                )

                Text("Aim Sensitivity: ${"%.1f".format(mapping.aimSensitivity)}x", fontSize = 12.sp, color = MovoMuted)
                Slider(
                    value = mapping.aimSensitivity,
                    onValueChange = { mapping = mapping.copy(aimSensitivity = it) },
                    valueRange = 0.5f..3.5f
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Edge-zone Shift Sprint (push stick to rim)", fontSize = 12.sp, color = MovoText)
                    Switch(checked = mapping.edgeSprint, onCheckedChange = { mapping = mapping.copy(edgeSprint = it) })
                }
                Spacer(modifier = Modifier.height(14.dp))
            }
        }
    }
}

@Composable
private fun MultiTouchLookPad(
    modifier: Modifier = Modifier,
    onLookDelta: (Float, Float) -> Unit
) {
    Box(
        modifier = modifier
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid: PointerId = down.id
                    var prev = down.position
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == pid } ?: break
                        if (!ch.pressed) break
                        val delta = ch.position - prev
                        prev = ch.position
                        if (delta.x != 0f || delta.y != 0f) {
                            onLookDelta(delta.x, delta.y)
                        }
                        ch.consume()
                    }
                }
            }
    ) {
        Text(
            text = "AIM / LOOK PAD",
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = MovoSecondary.copy(alpha = 0.25f),
            modifier = Modifier.align(Alignment.Center)
        )
    }
}

@Composable
private fun MultiTouchThumbStick(
    label: String,
    sizeDp: Dp,
    activeGlow: Boolean,
    onAxis: (Float, Float) -> Unit
) {
    var knobX by remember { mutableFloatStateOf(0f) }
    var knobY by remember { mutableFloatStateOf(0f) }
    var pressed by remember { mutableStateOf(false) }
    val maxRadius = 105f

    Box(
        modifier = Modifier
            .size(sizeDp)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF0E2225), Color(0xFF071314))
                )
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid: PointerId = down.id
                    pressed = true
                    var origin = Offset(size.width / 2f, size.height / 2f)
                    fun update(pos: Offset) {
                        var nx = pos.x - origin.x
                        var ny = pos.y - origin.y
                        val dist = hypot(nx, ny)
                        if (dist > maxRadius) {
                            nx = nx / dist * maxRadius
                            ny = ny / dist * maxRadius
                        }
                        knobX = nx
                        knobY = ny
                        onAxis(nx / maxRadius, ny / maxRadius)
                    }
                    update(down.position)
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == pid } ?: break
                        if (!ch.pressed) {
                            ch.consume()
                            break
                        }
                        update(ch.position)
                        ch.consume()
                    }
                    pressed = false
                    knobX = 0f
                    knobY = 0f
                    onAxis(0f, 0f)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val primaryColor = MovoPrimary
        val secondaryColor = MovoSecondary
        Canvas(modifier = Modifier.fillMaxSize()) {
            val ringColor = if (pressed || activeGlow) primaryColor else secondaryColor.copy(alpha = 0.45f)
            drawCircle(color = ringColor.copy(alpha = if (pressed) 0.25f else 0.10f), style = Stroke(width = 6f))
            drawCircle(color = ringColor, radius = size.minDimension / 2f - 4f, style = Stroke(width = 2.5f))
            drawCircle(color = secondaryColor.copy(alpha = 0.22f), radius = size.minDimension * 0.28f, style = Stroke(width = 1.5f))
        }

        Box(
            modifier = Modifier
                .offset { IntOffset(knobX.roundToInt(), knobY.roundToInt()) }
                .size(sizeDp * 0.42f)
                .shadow(if (pressed) 14.dp else 4.dp, CircleShape, ambientColor = MovoPrimary, spotColor = MovoPrimary)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = if (pressed) listOf(Color(0xFF28D6CF), Color(0xFF0A4F52))
                        else listOf(Color(0xFF1F383C), Color(0xFF0C1A1C))
                    )
                )
                .border(
                    width = 2.dp,
                    color = if (pressed || activeGlow) MovoHighlight else MovoSecondary.copy(alpha = 0.65f),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                label,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = if (pressed || activeGlow) Color(0xFF051112) else MovoHighlight
            )
        }
    }
}

@Composable
private fun TactileActionButton(
    icon: ImageVector,
    label: String,
    size: Dp,
    accent: Color = MovoPrimary,
    modifier: Modifier = Modifier,
    onPressChange: (Boolean) -> Unit
) {
    var pressed by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(size)
            .shadow(if (pressed) 14.dp else 4.dp, CircleShape, ambientColor = accent, spotColor = accent)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = if (pressed) listOf(accent.copy(alpha = 0.45f), Color(0xFF0B1F21))
                    else listOf(Color(0xFF1B2E31), Color(0xFF091416))
                )
            )
            .border(
                width = if (pressed) 2.5.dp else 1.5.dp,
                color = if (pressed) MovoHighlight else accent.copy(alpha = 0.65f),
                shape = CircleShape
            )
            .pointerInput(label) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid: PointerId = down.id
                    pressed = true
                    onPressChange(true)
                    down.consume()
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == pid } ?: break
                        if (!ch.pressed) {
                            ch.consume()
                            break
                        }
                        ch.consume()
                    }
                    pressed = false
                    onPressChange(false)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (pressed) MovoHighlight else Color(0xFFDFE8EA),
                modifier = Modifier.size(size * 0.36f)
            )
            Text(
                text = label,
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
                color = if (pressed) MovoHighlight else MovoSecondary
            )
        }
    }
}

@Composable
private fun TactileFaceButton(label: String, accent: Color, onPressChange: (Boolean) -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(if (pressed) accent.copy(alpha = 0.35f) else Color(0xFF152629))
            .border(2.dp, if (pressed) MovoHighlight else accent, CircleShape)
            .pointerInput(label) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid = down.id
                    pressed = true
                    onPressChange(true)
                    down.consume()
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == pid } ?: break
                        if (!ch.pressed) break
                        ch.consume()
                    }
                    pressed = false
                    onPressChange(false)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xFFEAF6F6))
    }
}

@Composable
private fun ShoulderButton(label: String, modifier: Modifier = Modifier, onPressChange: (Boolean) -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .height(36.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (pressed) MovoPrimary.copy(alpha = 0.35f) else Color(0xFF122326))
            .border(1.5.dp, if (pressed) MovoHighlight else MovoSecondary.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .pointerInput(label) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid = down.id
                    pressed = true
                    onPressChange(true)
                    down.consume()
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == pid } ?: break
                        if (!ch.pressed) break
                        ch.consume()
                    }
                    pressed = false
                    onPressChange(false)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFFDFE8EA))
    }
}

@Composable
private fun DPadHoldBtn(label: String, onPressChange: (Boolean) -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (pressed) MovoPrimary.copy(alpha = 0.35f) else Color(0xFF122326))
            .border(1.dp, if (pressed) MovoHighlight else MovoSecondary.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .pointerInput(label) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pid = down.id
                    pressed = true
                    onPressChange(true)
                    down.consume()
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == pid } ?: break
                        if (!ch.pressed) break
                        ch.consume()
                    }
                    pressed = false
                    onPressChange(false)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 12.sp, color = Color(0xFFDFE8EA))
    }
}

@Composable
private fun PresetPill(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) MovoPrimary.copy(alpha = 0.25f) else Color(0xFF0E1D20))
            .border(1.dp, if (active) MovoHighlight else MovoSecondary.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (active) MovoHighlight else MovoMuted)
    }
}

@Composable
private fun WeaponSlotPill(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(Color(0xFF112225))
            .border(1.dp, MovoSecondary.copy(alpha = 0.4f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFFDFE8EA))
    }
}
