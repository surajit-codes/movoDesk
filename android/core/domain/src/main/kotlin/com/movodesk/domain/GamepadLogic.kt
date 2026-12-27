package com.movodesk.domain

import kotlin.math.hypot

/**
 * Discrete directional + sprint state derived from a virtual analog joystick.
 */
data class GamepadAxisState(
    val left: Boolean = false,
    val right: Boolean = false,
    val up: Boolean = false,
    val down: Boolean = false,
    val sprint: Boolean = false
) {
    fun toKeySet(
        leftKey: String = "A",
        rightKey: String = "D",
        upKey: String = "W",
        downKey: String = "S",
        sprintKey: String = "LeftShift",
        edgeSprintEnabled: Boolean = true
    ): Set<String> = buildSet {
        if (left) add(leftKey)
        if (right) add(rightKey)
        if (up) add(upKey)
        if (down) add(downKey)
        if (edgeSprintEnabled && sprint && up) add(sprintKey)
    }
}

/**
 * Customizable key bindings for FPS / PC Gamepad mode.
 */
data class GamepadMapping(
    val crouchKey: String = "C",       // "C" or "LeftCtrl"
    val interactKey: String = "E",     // "E" or "F"
    val reloadKey: String = "R",
    val grenadeKey: String = "G",
    val jumpKey: String = "Space",
    val sprintKey: String = "LeftShift",
    val pauseKey: String = "Escape",
    val mapKey: String = "Tab",        // "Tab" or "M"
    val deadZone: Float = 0.22f,
    val aimSensitivity: Float = 1.4f,
    val edgeSprint: Boolean = true
)

/**
 * Pure JVM logic for virtual joystick dead-zone, edge-sprint, held-key transition diffing,
 * and canonical key -> USB HID Usage Page 0x07 mapping (used by serverless BT HID mode).
 */
object GamepadLogic {
    const val DEFAULT_SPRINT_THRESHOLD = 0.88f

    fun computeAxisState(
        nx: Float,
        ny: Float,
        deadZone: Float = 0.22f,
        sprintThreshold: Float = DEFAULT_SPRINT_THRESHOLD
    ): GamepadAxisState {
        val dz = deadZone.coerceIn(0.05f, 0.70f)
        val mag = hypot(nx, ny)
        if (mag < dz) return GamepadAxisState()
        return GamepadAxisState(
            left = nx < -dz,
            right = nx > dz,
            up = ny < -dz,
            down = ny > dz,
            sprint = mag >= sprintThreshold
        )
    }

    /**
     * Returns (keysToPressDown, keysToReleaseUp) between previous and next held key sets.
     */
    fun diffHeldKeys(previous: Set<String>, next: Set<String>): Pair<List<String>, List<String>> {
        val downs = next.filter { it !in previous }
        val ups = previous.filter { it !in next }
        return downs to ups
    }

    /**
     * Maps MovoDesk canonical key names to USB HID Keyboard Usage Page (0x07) codes
     * (modifiers handled separately in the boot keyboard modifier byte).
     */
    fun canonicalToHidUsage(key: String): Int? = when {
        key.length == 1 && key[0] in 'A'..'Z' -> 0x04 + (key[0] - 'A')
        key == "D1" -> 0x1E
        key == "D2" -> 0x1F
        key == "D3" -> 0x20
        key == "D4" -> 0x21
        key == "D5" -> 0x22
        key == "D6" -> 0x23
        key == "D7" -> 0x24
        key == "D8" -> 0x25
        key == "D9" -> 0x26
        key == "D0" -> 0x27
        key == "Enter" -> 0x28
        key == "Escape" -> 0x29
        key == "Backspace" -> 0x2A
        key == "Tab" -> 0x2B
        key == "Space" -> 0x2C
        key == "Right" -> 0x4F
        key == "Left" -> 0x50
        key == "Down" -> 0x51
        key == "Up" -> 0x52
        else -> null
    }

    /**
     * Returns the USB HID modifier bit for modifier canonical keys (0 for normal keys).
     */
    fun canonicalToHidModifierBit(key: String): Int = when (key) {
        "LeftCtrl" -> 0x01
        "LeftShift" -> 0x02
        "LeftAlt" -> 0x04
        "LeftWin" -> 0x08
        "RightCtrl" -> 0x10
        "RightShift" -> 0x20
        "RightAlt" -> 0x40
        "RightWin" -> 0x80
        else -> 0
    }
}
