package com.movodesk.domain

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class QrPairingPayload(
    val hostId: String,
    val endpoint: String,
    val certSha256Base64Url: String,
    val pairTokenBase64Url: String
)

object PairingUriParser {
    fun parse(rawUri: String): QrPairingPayload {
        val uri = URI(rawUri.trim())
        require(uri.scheme == "movodesk" && uri.host == "pair") {
            "Expected movodesk://pair URI."
        }
        val params = (uri.rawQuery ?: "")
            .split("&")
            .filter { it.contains("=") }
            .associate {
                val (k, v) = it.split("=", limit = 2)
                URLDecoder.decode(k, StandardCharsets.UTF_8) to
                    URLDecoder.decode(v, StandardCharsets.UTF_8)
            }
        require(params["v"] == "1") { "Unsupported pairing URI version." }
        return QrPairingPayload(
            hostId = requireNotNull(params["host"]?.takeIf { it.isNotBlank() }) { "Missing host." },
            endpoint = requireNotNull(params["ep"]?.takeIf { it.isNotBlank() }) { "Missing endpoint." },
            certSha256Base64Url = requireNotNull(params["fp"]?.takeIf { it.isNotBlank() }) { "Missing fp." },
            pairTokenBase64Url = requireNotNull(params["tok"]?.takeIf { it.isNotBlank() }) { "Missing tok." }
        )
    }
}

data class PairedHost(
    val hostId: String,
    val hostName: String,
    val endpoint: String,
    val certSha256Base64Url: String
)

data class DiscoveredHost(
    val serviceName: String,
    val hostAddress: String,
    val port: Int,
    val hostId: String?
)

data class ConnectionSnapshot(
    val state: SessionState = SessionState.CLOSED,
    val activeHostName: String? = null,
    val transportLabel: String = "Wi-Fi (wss://)",
    val lastRttMs: Long? = null,
    val pendingSasCode: String? = null,
    val warningCode: String? = null,
    val statusMessage: String = "Disconnected",
    val isRecording: Boolean = false,
    val isPreviewActive: Boolean = false,
    val captureStatus: String? = null,
    val fileTransferStatus: String? = null,
    val uploadProgress: Float? = null
)

object ReconnectBackoff {
    fun delayMs(attempt: Int): Long {
        val clamped = attempt.coerceIn(0, 5)
        return (500L * (1L shl clamped)).coerceAtMost(15_000L)
    }
}
