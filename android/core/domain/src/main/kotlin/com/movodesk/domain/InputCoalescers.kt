package com.movodesk.domain

import kotlin.math.roundToInt

data class CoalescedDelta(
    val dx: Short,
    val dy: Short,
    val coalesced: Boolean
)

/**
 * Accumulates sub-pixel pointer deltas and coalesces bursts into compact Int16 wire deltas.
 * Pure JVM (no Android SDK dependency) for fast unit testing.
 */
class PointerDeltaCoalescer {
    private var pendingX = 0.0
    private var pendingY = 0.0
    private var sampleCount = 0

    @Synchronized
    fun add(rawDx: Float, rawDy: Float, sensitivity: Float = 1.0f) {
        pendingX += rawDx * sensitivity
        pendingY += rawDy * sensitivity
        sampleCount++
    }

    @Synchronized
    fun drain(): CoalescedDelta? {
        val ix = pendingX.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        val iy = pendingY.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        if (ix == 0 && iy == 0) {
            return null
        }

        // Preserve sub-pixel remainder for smooth slow movements.
        pendingX -= ix
        pendingY -= iy
        val wasCoalesced = sampleCount > 1
        sampleCount = 0
        return CoalescedDelta(dx = ix.toShort(), dy = iy.toShort(), coalesced = wasCoalesced)
    }

    @Synchronized
    fun reset() {
        pendingX = 0.0
        pendingY = 0.0
        sampleCount = 0
    }
}

/**
 * Accumulates touch scroll motion into Windows-friendly wheel deltas (Int16).
 */
class ScrollDeltaCoalescer {
    private var pendingX = 0.0
    private var pendingY = 0.0

    @Synchronized
    fun add(rawDx: Float, rawDy: Float, scale: Float = 1.0f) {
        // Gentle normalized scroll scaling (prevents abnormally fast jumps on high-DPI touchscreens)
        pendingX += (rawDx * scale * 0.45).coerceIn(-120.0, 120.0)
        pendingY += (rawDy * scale * 0.45).coerceIn(-120.0, 120.0)
    }

    @Synchronized
    fun drain(): Pair<Short, Short>? {
        val ix = pendingX.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        val iy = pendingY.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        if (ix == 0 && iy == 0) {
            return null
        }
        pendingX -= ix
        pendingY -= iy
        return ix.toShort() to iy.toShort()
    }

    @Synchronized
    fun reset() {
        pendingX = 0.0
        pendingY = 0.0
    }
}
