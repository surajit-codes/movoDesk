package com.movodesk.data.transport

import com.movodesk.domain.ConnectionSnapshot
import com.movodesk.domain.CryptoTranscripts
import com.movodesk.domain.PairedHost
import com.movodesk.domain.QrPairingPayload
import com.movodesk.domain.SessionState
import com.movodesk.protocol.BinaryFrame
import com.movodesk.protocol.BinaryFrameCodec
import com.movodesk.protocol.ControlEnvelope
import com.movodesk.protocol.ControlEnvelopeCodec
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode
import com.movodesk.protocol.ProtocolConstants
import okio.ByteString.Companion.toByteString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Encrypted wss:// WebSocket client supporting:
 * - Strict leaf certificate SHA-256 pinning (QR pairing & paired reconnect)
 * - Restricted SAS pairing mode capturing the live socket leaf cert fingerprint
 * - ECDSA P-256 challenge-response authentication (no double-hashing)
 * - Heartbeat ping/pong RTT diagnostics
 */
class MovoDeskSessionClient(
    private val deviceId: String,
    private val deviceName: String,
    private val publicKeySpkiBase64Url: String,
    private val publicKeySpkiBytes: ByteArray,
    private val signTranscriptP1363: (ByteArray) -> ByteArray,
    private val onHostPaired: (PairedHost) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _snapshot = MutableStateFlow(ConnectionSnapshot())
    val snapshot: StateFlow<ConnectionSnapshot> = _snapshot.asStateFlow()

    private val random = SecureRandom()
    private val observedCertSha256 = AtomicReference<ByteArray?>(null)

    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var outboundSeq: UInt = 0u
    // Single shared wrapping uint16 sequence counter for ALL binary opcodes (0x01, 0x02, 0x03).
    private var fastPathSeq: UShort = 0u
    private val fastPathLock = Any()
    private var activeEndpoint: String = ""
    private var activeHostId: String = ""
    private var activeHostName: String = ""
    private var pendingQrToken: String? = null
    private var pendingSasMode: Boolean = false
    private var pendingClientNonce: ByteArray? = null

    fun connectQrPairing(payload: QrPairingPayload) {
        pendingQrToken = payload.pairTokenBase64Url
        pendingSasMode = false
        activeHostId = payload.hostId
        activeHostName = payload.hostId
        openSocket(payload.endpoint, expectedCertFpB64 = payload.certSha256Base64Url)
    }

    fun connectManualSasPairing(endpoint: String) {
        pendingQrToken = null
        pendingSasMode = true
        pendingClientNonce = ByteArray(32).also { random.nextBytes(it) }
        activeHostId = ""
        activeHostName = endpoint
        openSocket(endpoint, expectedCertFpB64 = null)
    }

    fun connectPairedHost(host: PairedHost) {
        pendingQrToken = null
        pendingSasMode = false
        activeHostId = host.hostId
        activeHostName = host.hostName
        openSocket(host.endpoint, expectedCertFpB64 = host.certSha256Base64Url)
    }

    fun confirmSasMatch() {
        if (!pendingSasMode) return
        sendControl("pair.sas_confirm", buildJsonObject { })
        _snapshot.value = _snapshot.value.copy(
            statusMessage = "Waiting for host approval..."
        )
    }

    // --- Authenticated Fast Path Binary Commands (shared uint16 seq; never mixed with JSON button events) ---

    fun sendPointerDelta(dx: Short, dy: Short, isAirMouse: Boolean = false, coalesced: Boolean = false) {
        if (dx == 0.toShort() && dy == 0.toShort()) return
        sendBinaryIfAuthenticated { seq ->
            BinaryFrame.PointerDelta(seq, dx, dy, isAirMouse, coalesced)
        }
    }

    fun sendScrollDelta(scrollX: Short, scrollY: Short) {
        if (scrollX == 0.toShort() && scrollY == 0.toShort()) return
        sendBinaryIfAuthenticated { seq ->
            BinaryFrame.ScrollDelta(seq, scrollX, scrollY)
        }
    }

    fun sendMouseButton(button: MouseButtonCode, action: MouseButtonAction) {
        sendBinaryIfAuthenticated { seq ->
            BinaryFrame.ButtonEvent(seq, button, action)
        }
    }

    // --- Authenticated Control Plane Commands ---

    fun sendText(text: String) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED || text.isEmpty()) return
        sendControl("input.text", buildJsonObject { put("text", text) })
    }

    fun sendKey(key: String, action: String = "press", modifiers: Int = 0) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl(
            "input.key",
            buildJsonObject {
                put("key", key)
                put("action", action)
                put("modifiers", modifiers)
            }
        )
    }

    fun sendMediaAction(action: String) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl("media.action", buildJsonObject { put("action", action) })
    }

    fun sendSystemAction(action: String) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl("system.action", buildJsonObject { put("action", action) })
    }

    fun requestScreenshot() {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl("capture.screenshot", buildJsonObject { })
    }

    fun startScreenRecording() {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl("capture.record_start", buildJsonObject { })
    }

    fun stopScreenRecording() {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl("capture.record_stop", buildJsonObject { })
    }

    fun clearWarning() {
        _snapshot.value = _snapshot.value.copy(warningCode = null)
    }

    private fun sendBinaryIfAuthenticated(buildFrame: (UShort) -> BinaryFrame) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        val ws = webSocket ?: return
        val frameBytes = synchronized(fastPathLock) {
            val seq = fastPathSeq
            fastPathSeq = (fastPathSeq + 1u).toUShort()
            BinaryFrameCodec.encode(buildFrame(seq))
        }
        ws.send(frameBytes.toByteString())
    }

    fun disconnect() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        if (webSocket != null) {
            try {
                sendControl("session.bye", buildJsonObject { })
            } catch (_: Exception) {
            }
            webSocket?.close(1000, "CLIENT_BYE")
            webSocket = null
        }
        _snapshot.value = ConnectionSnapshot(
            state = SessionState.CLOSED,
            statusMessage = "Disconnected"
        )
    }

    private fun openSocket(endpoint: String, expectedCertFpB64: String?) {
        disconnect()
        outboundSeq = 0u
        observedCertSha256.set(null)
        activeEndpoint = endpoint

        _snapshot.value = ConnectionSnapshot(
            state = SessionState.CONNECTING,
            activeHostName = activeHostName,
            statusMessage = "Connecting to wss://$endpoint/ws/v1..."
        )

        val expectedFpBytes = expectedCertFpB64?.let { CryptoTranscripts.fromBase64Url(it) }
        val client = buildTlsPinnedClient(expectedFpBytes)
        val request = Request.Builder().url("wss://$endpoint/ws/v1").build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _snapshot.value = _snapshot.value.copy(
                    state = SessionState.CONNECTING,
                    statusMessage = "TLS established — sending hello"
                )
                sendControl(
                    "session.hello",
                    buildJsonObject {
                        put("deviceId", deviceId)
                        put("deviceName", deviceName)
                        put("platform", "android")
                        put("major", ProtocolConstants.MAJOR_VERSION)
                        put("minor", ProtocolConstants.MINOR_VERSION)
                    }
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleControlMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                heartbeatJob?.cancel()
                _snapshot.value = ConnectionSnapshot(
                    state = SessionState.CLOSED,
                    statusMessage = "Connection failed: ${t.message ?: "TLS/Network error"}"
                )
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                heartbeatJob?.cancel()
                _snapshot.value = ConnectionSnapshot(
                    state = SessionState.CLOSED,
                    statusMessage = "Closed: $reason"
                )
            }
        })
    }

    private fun handleControlMessage(rawJson: String) {
        val env = try {
            ControlEnvelopeCodec.decode(rawJson)
        } catch (ex: Exception) {
            _snapshot.value = _snapshot.value.copy(statusMessage = "Malformed host frame: ${ex.message}")
            return
        }

        when (env.type) {
            "session.hello_ack" -> {
                activeHostId = env.payload["hostId"]?.jsonPrimitive?.content ?: activeHostId
                _snapshot.value = _snapshot.value.copy(
                    state = SessionState.HELLO_EXCHANGED,
                    activeHostName = activeHostId
                )
                val qrTok = pendingQrToken
                if (qrTok != null) {
                    pendingQrToken = null
                    sendControl(
                        "pair.request",
                        buildJsonObject {
                            put("deviceName", deviceName)
                            put("publicKeySpki", publicKeySpkiBase64Url)
                            put("pairToken", qrTok)
                        }
                    )
                    _snapshot.value = _snapshot.value.copy(
                        state = SessionState.PAIRING_PENDING,
                        statusMessage = "Waiting for host approval (QR)..."
                    )
                } else if (pendingSasMode) {
                    val nonce = pendingClientNonce ?: return
                    sendControl(
                        "pair.sas_init",
                        buildJsonObject {
                            put("deviceName", deviceName)
                            put("publicKeySpki", publicKeySpkiBase64Url)
                            put("clientNonce", CryptoTranscripts.toBase64Url(nonce))
                        }
                    )
                }
            }

            "pair.sas_challenge" -> {
                val hostId = env.payload["hostId"]?.jsonPrimitive?.content ?: return
                val hostNonceB64 = env.payload["hostNonce"]?.jsonPrimitive?.content ?: return
                val liveCertSha = observedCertSha256.get() ?: return
                val clientNonce = pendingClientNonce ?: return
                activeHostId = hostId

                // Compute SAS over the EXACT leaf cert observed on this TLS socket (ADR-003).
                val sasCode = CryptoTranscripts.computeSasCode(
                    hostTlsCertSha256 = liveCertSha,
                    hostId = hostId,
                    deviceId = deviceId,
                    clientPubKeySpki = publicKeySpkiBytes,
                    clientNonce = clientNonce,
                    hostNonce = CryptoTranscripts.fromBase64Url(hostNonceB64)
                )
                _snapshot.value = _snapshot.value.copy(
                    state = SessionState.PAIRING_PENDING,
                    pendingSasCode = sasCode,
                    statusMessage = "Compare 6-digit SAS code with Windows PC"
                )
            }

            "pair.complete" -> {
                val certSha = observedCertSha256.get() ?: return
                val hostId = env.payload["hostId"]?.jsonPrimitive?.content ?: activeHostId
                activeHostId = hostId
                pendingSasMode = false
                onHostPaired(
                    PairedHost(
                        hostId = hostId,
                        hostName = hostId,
                        endpoint = activeEndpoint,
                        certSha256Base64Url = CryptoTranscripts.toBase64Url(certSha)
                    )
                )
                _snapshot.value = _snapshot.value.copy(
                    pendingSasCode = null,
                    statusMessage = "Paired — authenticating..."
                )
            }

            "auth.challenge" -> {
                val nonceB64 = env.payload["nonce"]?.jsonPrimitive?.content ?: return
                val hostId = env.payload["hostId"]?.jsonPrimitive?.content ?: activeHostId
                activeHostId = hostId
                val nonce = CryptoTranscripts.fromBase64Url(nonceB64)
                val transcript = CryptoTranscripts.buildAuthTranscript(nonce, hostId, deviceId)
                val sigP1363 = signTranscriptP1363(transcript)
                sendControl(
                    "auth.response",
                    buildJsonObject {
                        put("signature", CryptoTranscripts.toBase64Url(sigP1363))
                    }
                )
            }

            "auth.ok" -> {
                synchronized(fastPathLock) {
                    fastPathSeq = 0u // Reset shared binary seq strictly on new authenticated session
                }
                _snapshot.value = _snapshot.value.copy(
                    state = SessionState.AUTHENTICATED,
                    pendingSasCode = null,
                    warningCode = null,
                    statusMessage = "Connected & Authenticated"
                )
                startHeartbeat()
            }

            "session.pong" -> {
                val echoTs = env.payload["echoTs"]?.jsonPrimitive?.long ?: return
                val rtt = (System.currentTimeMillis() - echoTs).coerceAtLeast(0L)
                _snapshot.value = _snapshot.value.copy(lastRttMs = rtt)
            }

            "capture.screenshot_ack" -> {
                val fileName = env.payload["fileName"]?.jsonPrimitive?.content ?: "screenshot.png"
                _snapshot.value = _snapshot.value.copy(
                    captureStatus = "Saved on PC: $fileName"
                )
            }

            "capture.record_state" -> {
                val rec = env.payload["recording"]?.jsonPrimitive?.content?.toBoolean() ?: false
                val frames = env.payload["frameCount"]?.jsonPrimitive?.content ?: "0"
                _snapshot.value = _snapshot.value.copy(
                    isRecording = rec,
                    captureStatus = if (rec) "Recording on PC (visible REC indicator active)" else "Recording stopped ($frames frames saved on PC)"
                )
            }

            "error" -> {
                val code = env.payload["code"]?.jsonPrimitive?.content ?: "ERROR"
                val msg = env.payload["message"]?.jsonPrimitive?.content ?: code
                val warning = if (code == "UIPI_BLOCKED" || code == "SESSION_BUSY") code else _snapshot.value.warningCode
                _snapshot.value = _snapshot.value.copy(
                    warningCode = warning,
                    statusMessage = "$code: $msg"
                )
            }
        }
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (_snapshot.value.state == SessionState.AUTHENTICATED) {
                val lastRtt = _snapshot.value.lastRttMs
                sendControl(
                    "session.ping",
                    buildJsonObject {
                        if (lastRtt != null) put("lastRttMs", JsonPrimitive(lastRtt))
                    }
                )
                delay(1250L)
            }
        }
    }

    private fun sendControl(type: String, payload: kotlinx.serialization.json.JsonObject) {
        val ws = webSocket ?: return
        val seq = ++outboundSeq
        val env = ControlEnvelope(
            version = ProtocolConstants.MAJOR_VERSION,
            type = type,
            id = "c-$seq",
            sequence = seq,
            timestampMs = System.currentTimeMillis(),
            payload = payload
        )
        ws.send(ControlEnvelopeCodec.encode(env))
    }

    private fun buildTlsPinnedClient(expectedCertSha256: ByteArray?): OkHttpClient {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isEmpty()) {
                    throw CertificateException("Server presented no TLS certificate.")
                }
                val leafSha256 = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
                observedCertSha256.set(leafSha256)

                if (expectedCertSha256 != null && !MessageDigest.isEqual(leafSha256, expectedCertSha256)) {
                    throw CertificateException("TLS certificate SHA-256 fingerprint mismatch!")
                }
            }
        }

        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), random)
        }

        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            // Certificate identity is enforced via pinned SHA-256 or SAS numeric comparison (no public CA on LAN).
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }
}
