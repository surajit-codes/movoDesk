package com.movodesk.protocol

object ProtocolConstants {
    const val MAJOR_VERSION = 1
    const val MINOR_VERSION = 0
    const val MAX_JSON_FRAME_BYTES = 65_536
    const val DEFAULT_POINTER_SCALE = 0.25f

    const val OPCODE_POINTER_DELTA: UByte = 0x01u
    const val OPCODE_SCROLL_DELTA: UByte = 0x02u
    const val OPCODE_BUTTON_EVENT: UByte = 0x03u
    const val OPCODE_GAMEPAD_STATE: UByte = 0x04u

    const val POINTER_DELTA_FRAME_LENGTH = 9
    const val SCROLL_DELTA_FRAME_LENGTH = 8
    const val BUTTON_EVENT_FRAME_LENGTH = 5
    const val GAMEPAD_STATE_FRAME_LENGTH = 15

    const val POINTER_FLAG_AIR_MOUSE = 0x01
    const val POINTER_FLAG_COALESCED = 0x02
    const val POINTER_FLAGS_ALLOWED_MASK = POINTER_FLAG_AIR_MOUSE or POINTER_FLAG_COALESCED

    const val ECDSA_P256_SCALAR_LENGTH = 32
    const val ECDSA_P1363_SIGNATURE_LENGTH = 64
}
