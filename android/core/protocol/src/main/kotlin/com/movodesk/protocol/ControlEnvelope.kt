package com.movodesk.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * JSON control-plane envelope for MovoDesk v1.
 */
@Serializable
data class ControlEnvelope(
    @SerialName("v") val version: Int,
    @SerialName("type") val type: String,
    @SerialName("id") val id: String? = null,
    @SerialName("seq") val sequence: UInt,
    @SerialName("ts") val timestampMs: Long,
    @SerialName("payload") val payload: JsonObject
)

object ControlEnvelopeCodec {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encode(envelope: ControlEnvelope): String {
        validate(envelope)
        val encoded = json.encodeToString(envelope)
        if (encoded.encodeToByteArray().size > ProtocolConstants.MAX_JSON_FRAME_BYTES) {
            throw IllegalArgumentException(
                "Control envelope exceeds max size of ${ProtocolConstants.MAX_JSON_FRAME_BYTES} bytes."
            )
        }
        return encoded
    }

    fun decode(rawJson: String): ControlEnvelope {
        if (rawJson.isBlank()) {
            throw IllegalArgumentException("Control envelope JSON cannot be empty.")
        }
        if (rawJson.encodeToByteArray().size > ProtocolConstants.MAX_JSON_FRAME_BYTES) {
            throw IllegalArgumentException(
                "Control envelope exceeds max size of ${ProtocolConstants.MAX_JSON_FRAME_BYTES} bytes."
            )
        }
        val envelope = json.decodeFromString<ControlEnvelope>(rawJson)
        validate(envelope)
        return envelope
    }

    private fun validate(envelope: ControlEnvelope) {
        if (envelope.version != ProtocolConstants.MAJOR_VERSION) {
            throw IllegalArgumentException("Unsupported protocol version: ${envelope.version}.")
        }
        if (envelope.type.isBlank()) {
            throw IllegalArgumentException("Envelope 'type' must be non-empty.")
        }
        if (envelope.sequence == 0u) {
            throw IllegalArgumentException("Control envelope 'seq' must be >= 1.")
        }
    }
}
