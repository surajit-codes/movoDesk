package com.movodesk.protocol

enum class ReplayCheckResult {
    Accept,
    Duplicate,
    TooOld
}

/**
 * 64-frame sliding replay window for wrapping 16-bit binary sequence numbers (RFC 1982 semantics).
 * Shared across binary opcodes 0x01, 0x02, and 0x03 per authenticated session per channel.
 */
class ReplayWindow {
    private var initialized = false
    private var highestSeq: UShort = 0u
    private var bitmap: ULong = 0uL

    fun checkAndRecord(incoming: UShort): ReplayCheckResult {
        if (!initialized) {
            initialized = true
            highestSeq = incoming
            bitmap = 1uL
            return ReplayCheckResult.Accept
        }

        val diff: Short = (incoming.toInt() - highestSeq.toInt()).toShort()
        if (diff > 0) {
            bitmap = if (diff >= WINDOW_SIZE) 1uL else (bitmap shl diff.toInt()) or 1uL
            highestSeq = incoming
            return ReplayCheckResult.Accept
        }

        if (diff < -(WINDOW_SIZE - 1)) {
            return ReplayCheckResult.TooOld
        }

        val offset = -diff.toInt()
        val mask = 1uL shl offset
        if ((bitmap and mask) != 0uL) {
            return ReplayCheckResult.Duplicate
        }

        bitmap = bitmap or mask
        return ReplayCheckResult.Accept
    }

    fun reset() {
        initialized = false
        highestSeq = 0u
        bitmap = 0uL
    }

    private companion object {
        const val WINDOW_SIZE = 64
    }
}
