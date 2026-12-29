package com.movodesk.protocol

enum class MouseButtonCode(val wireValue: UByte) {
    LEFT(1u),
    RIGHT(2u),
    MIDDLE(3u);

    companion object {
        fun fromWire(value: UByte): MouseButtonCode =
            entries.firstOrNull { it.wireValue == value }
                ?: throw IllegalArgumentException("Invalid mouse button code: $value.")
    }
}

enum class MouseButtonAction(val wireValue: UByte) {
    UP(0u),
    DOWN(1u),
    CLICK(2u);

    companion object {
        fun fromWire(value: UByte): MouseButtonAction =
            entries.firstOrNull { it.wireValue == value }
                ?: throw IllegalArgumentException("Invalid mouse button action code: $value.")
    }
}

sealed class BinaryFrame(open val sequence: UShort) {
    data class PointerDelta(
        override val sequence: UShort,
        val dx: Short,
        val dy: Short,
        val isAirMouse: Boolean,
        val coalesced: Boolean
    ) : BinaryFrame(sequence)

    data class ScrollDelta(
        override val sequence: UShort,
        val scrollX: Short,
        val scrollY: Short
    ) : BinaryFrame(sequence)

    data class ButtonEvent(
        override val sequence: UShort,
        val button: MouseButtonCode,
        val action: MouseButtonAction
    ) : BinaryFrame(sequence)

    data class GamepadState(
        override val sequence: UShort,
        val buttons: UShort,
        val leftStickX: Short,
        val leftStickY: Short,
        val rightStickX: Short,
        val rightStickY: Short,
        val leftTrigger: UByte,
        val rightTrigger: UByte
    ) : BinaryFrame(sequence)
}

/**
 * Little-endian codec for MovoDesk v1 binary fast-path frames (opcodes 0x01..0x04).
 * Uses explicit bit masking so Kotlin signed Bytes never cause sign-extension bugs.
 */
object BinaryFrameCodec {
    fun encode(frame: BinaryFrame): ByteArray = when (frame) {
        is BinaryFrame.PointerDelta -> {
            val buf = ByteArray(ProtocolConstants.POINTER_DELTA_FRAME_LENGTH)
            buf[0] = ProtocolConstants.OPCODE_POINTER_DELTA.toByte()
            writeUInt16LE(buf, 1, frame.sequence)
            writeInt16LE(buf, 3, frame.dx)
            writeInt16LE(buf, 5, frame.dy)
            var flags = 0
            if (frame.isAirMouse) flags = flags or ProtocolConstants.POINTER_FLAG_AIR_MOUSE
            if (frame.coalesced) flags = flags or ProtocolConstants.POINTER_FLAG_COALESCED
            buf[7] = flags.toByte()
            buf[8] = 0x00
            buf
        }
        is BinaryFrame.ScrollDelta -> {
            val buf = ByteArray(ProtocolConstants.SCROLL_DELTA_FRAME_LENGTH)
            buf[0] = ProtocolConstants.OPCODE_SCROLL_DELTA.toByte()
            writeUInt16LE(buf, 1, frame.sequence)
            writeInt16LE(buf, 3, frame.scrollX)
            writeInt16LE(buf, 5, frame.scrollY)
            buf[7] = 0x00
            buf
        }
        is BinaryFrame.ButtonEvent -> {
            val buf = ByteArray(ProtocolConstants.BUTTON_EVENT_FRAME_LENGTH)
            buf[0] = ProtocolConstants.OPCODE_BUTTON_EVENT.toByte()
            writeUInt16LE(buf, 1, frame.sequence)
            buf[3] = frame.button.wireValue.toByte()
            buf[4] = frame.action.wireValue.toByte()
            buf
        }
        is BinaryFrame.GamepadState -> {
            val buf = ByteArray(ProtocolConstants.GAMEPAD_STATE_FRAME_LENGTH)
            buf[0] = ProtocolConstants.OPCODE_GAMEPAD_STATE.toByte()
            writeUInt16LE(buf, 1, frame.sequence)
            writeUInt16LE(buf, 3, frame.buttons)
            writeInt16LE(buf, 5, frame.leftStickX)
            writeInt16LE(buf, 7, frame.leftStickY)
            writeInt16LE(buf, 9, frame.rightStickX)
            writeInt16LE(buf, 11, frame.rightStickY)
            buf[13] = frame.leftTrigger.toByte()
            buf[14] = frame.rightTrigger.toByte()
            buf
        }
    }

    fun decode(data: ByteArray): BinaryFrame {
        if (data.isEmpty()) {
            throw IllegalArgumentException("Binary frame is empty.")
        }

        return when (val opcode = data[0].toUByte()) {
            ProtocolConstants.OPCODE_POINTER_DELTA -> decodePointerDelta(data)
            ProtocolConstants.OPCODE_SCROLL_DELTA -> decodeScrollDelta(data)
            ProtocolConstants.OPCODE_BUTTON_EVENT -> decodeButtonEvent(data)
            ProtocolConstants.OPCODE_GAMEPAD_STATE -> decodeGamepadState(data)
            else -> throw IllegalArgumentException("Unknown binary opcode: 0x${opcode.toString(16).uppercase()}.")
        }
    }

    private fun decodePointerDelta(data: ByteArray): BinaryFrame.PointerDelta {
        if (data.size != ProtocolConstants.POINTER_DELTA_FRAME_LENGTH) {
            throw IllegalArgumentException(
                "POINTER_DELTA frame must be ${ProtocolConstants.POINTER_DELTA_FRAME_LENGTH} bytes, got ${data.size}."
            )
        }
        val flags = data[7].toInt() and 0xFF
        if ((flags and ProtocolConstants.POINTER_FLAGS_ALLOWED_MASK.inv()) != 0) {
            throw IllegalArgumentException("POINTER_DELTA reserved flag bits must be zero.")
        }
        if (data[8].toInt() != 0) {
            throw IllegalArgumentException("POINTER_DELTA reserved byte must be 0x00.")
        }
        return BinaryFrame.PointerDelta(
            sequence = readUInt16LE(data, 1),
            dx = readInt16LE(data, 3),
            dy = readInt16LE(data, 5),
            isAirMouse = (flags and ProtocolConstants.POINTER_FLAG_AIR_MOUSE) != 0,
            coalesced = (flags and ProtocolConstants.POINTER_FLAG_COALESCED) != 0
        )
    }

    private fun decodeScrollDelta(data: ByteArray): BinaryFrame.ScrollDelta {
        if (data.size != ProtocolConstants.SCROLL_DELTA_FRAME_LENGTH) {
            throw IllegalArgumentException(
                "SCROLL_DELTA frame must be ${ProtocolConstants.SCROLL_DELTA_FRAME_LENGTH} bytes, got ${data.size}."
            )
        }
        if (data[7].toInt() != 0) {
            throw IllegalArgumentException("SCROLL_DELTA reserved flags byte must be 0x00.")
        }
        return BinaryFrame.ScrollDelta(
            sequence = readUInt16LE(data, 1),
            scrollX = readInt16LE(data, 3),
            scrollY = readInt16LE(data, 5)
        )
    }

    private fun decodeButtonEvent(data: ByteArray): BinaryFrame.ButtonEvent {
        if (data.size != ProtocolConstants.BUTTON_EVENT_FRAME_LENGTH) {
            throw IllegalArgumentException(
                "BUTTON_EVENT frame must be ${ProtocolConstants.BUTTON_EVENT_FRAME_LENGTH} bytes, got ${data.size}."
            )
        }
        return BinaryFrame.ButtonEvent(
            sequence = readUInt16LE(data, 1),
            button = MouseButtonCode.fromWire(data[3].toUByte()),
            action = MouseButtonAction.fromWire(data[4].toUByte())
        )
    }

    private fun decodeGamepadState(data: ByteArray): BinaryFrame.GamepadState {
        if (data.size != ProtocolConstants.GAMEPAD_STATE_FRAME_LENGTH) {
            throw IllegalArgumentException(
                "GAMEPAD_STATE frame must be ${ProtocolConstants.GAMEPAD_STATE_FRAME_LENGTH} bytes, got ${data.size}."
            )
        }
        return BinaryFrame.GamepadState(
            sequence = readUInt16LE(data, 1),
            buttons = readUInt16LE(data, 3),
            leftStickX = readInt16LE(data, 5),
            leftStickY = readInt16LE(data, 7),
            rightStickX = readInt16LE(data, 9),
            rightStickY = readInt16LE(data, 11),
            leftTrigger = data[13].toUByte(),
            rightTrigger = data[14].toUByte()
        )
    }

    private fun writeUInt16LE(buf: ByteArray, offset: Int, value: UShort) {
        val v = value.toInt()
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun writeInt16LE(buf: ByteArray, offset: Int, value: Short) {
        val v = value.toInt()
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun readUInt16LE(buf: ByteArray, offset: Int): UShort {
        val lo = buf[offset].toInt() and 0xFF
        val hi = buf[offset + 1].toInt() and 0xFF
        return (lo or (hi shl 8)).toUShort()
    }

    private fun readInt16LE(buf: ByteArray, offset: Int): Short {
        val lo = buf[offset].toInt() and 0xFF
        val hi = buf[offset + 1].toInt() and 0xFF
        return (lo or (hi shl 8)).toShort()
    }
}
