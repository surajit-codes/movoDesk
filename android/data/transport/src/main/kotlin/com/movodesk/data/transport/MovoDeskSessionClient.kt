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
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import okio.ByteString
import java.io.InputStream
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

    private val _previewFrame = MutableStateFlow<ByteArray?>(null)
    val previewFrame: StateFlow<ByteArray?> = _previewFrame.asStateFlow()

    data class PcFileEntry(
        val name: String,
        val relativePath: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val category: String
    )

    data class PcFilesListing(
        val root: String = "Downloads",
        val path: String = "",
        val browseToken: String? = null,
        val entries: List<PcFileEntry> = emptyList()
    )

    private val _pcFiles = MutableStateFlow(PcFilesListing())
    val pcFiles: StateFlow<PcFilesListing> = _pcFiles.asStateFlow()

    var onRemoteClipboardText: ((String) -> Unit)? = null
    var onHostFileReceived: ((String, Long) -> Unit)? = null
    var onRemoteClipboardImagePng: ((ByteArray) -> Unit)? = null
    var onCameraCommand: ((command: String, lens: String, resolution: String, fps: Int) -> Unit)? = null
    var onPhoneStorageCommand: ((command: String) -> Unit)? = null
    var onClipboardAck: ((String) -> Unit)? = null
    var onClipboardResult: ((com.movodesk.domain.ClipboardResult) -> Unit)? = null
    var onCursorStyleChanged: ((String) -> Unit)? = null
    private var pendingClipboardPng: ByteArray? = null
    @Volatile
    private var pendingPasteAfterAck: Boolean = false

    private val random = SecureRandom()
    private val observedCertSha256 = AtomicReference<ByteArray?>(null)
    private var activeHttpClient: OkHttpClient? = null
    private var pendingUpload: PendingUpload? = null
    private val uploadQueue = ArrayDeque<PendingUpload>()
    private val uploadLock = Any()
    private var batchTotal = 0
    private var batchIndex = 0
    private var batchSucceeded = 0
    private val batchFailedNames = mutableListOf<String>()
    @Volatile
    private var queueCancelled = false
    @Volatile
    private var activeUploadCall: okhttp3.Call? = null

    data class UploadQueueItem(
        val fileName: String,
        val contentType: String,
        val sizeBytes: Long,
        val openStream: () -> InputStream?
    )

    private data class PendingUpload(
        val fileName: String,
        val contentType: String,
        val sizeBytes: Long,
        val openStream: () -> InputStream?,
        val isClipboardImage: Boolean = false
    )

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

    fun sendGamepadState(
        buttons: UShort,
        leftStickX: Short,
        leftStickY: Short,
        rightStickX: Short,
        rightStickY: Short,
        leftTrigger: UByte,
        rightTrigger: UByte
    ) {
        sendBinaryIfAuthenticated { seq ->
            BinaryFrame.GamepadState(
                sequence = seq,
                buttons = buttons,
                leftStickX = leftStickX,
                leftStickY = leftStickY,
                rightStickX = rightStickX,
                rightStickY = rightStickY,
                leftTrigger = leftTrigger,
                rightTrigger = rightTrigger
            )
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

    fun launchApp(appId: String) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl("media.launch_app", buildJsonObject { put("appId", appId) })
    }

    fun launchUrl(url: String) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl("media.launch_url", buildJsonObject { put("url", url) })
    }

    fun sendClipboardText(text: String, pasteAfterAck: Boolean = false) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) {
            onClipboardResult?.invoke(com.movodesk.domain.ClipboardResult(false, "text", 0L, "Not connected to Windows PC"))
            return
        }
        if (!com.movodesk.domain.ClipboardValidation.isValidText(text)) {
            onClipboardResult?.invoke(com.movodesk.domain.ClipboardResult(false, "text", text.encodeToByteArray().size.toLong(), "Clipboard text empty or exceeds 48 KB"))
            return
        }
        pendingPasteAfterAck = pasteAfterAck
        sendControl("clipboard.text", buildJsonObject { put("text", text) })
    }

    fun sendClipboardImagePng(pngBytes: ByteArray, pasteAfterAck: Boolean = false) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) {
            onClipboardResult?.invoke(com.movodesk.domain.ClipboardResult(false, "image", 0L, "Not connected to Windows PC"))
            return
        }
        if (!com.movodesk.domain.ClipboardValidation.isValidPng(pngBytes)) {
            onClipboardResult?.invoke(com.movodesk.domain.ClipboardResult(false, "image", pngBytes.size.toLong(), "Invalid PNG image or exceeds 10 MB"))
            return
        }
        pendingPasteAfterAck = pasteAfterAck
        pendingClipboardPng = pngBytes
        sendControl("clipboard.image_init", buildJsonObject { put("sizeBytes", pngBytes.size.toLong()) })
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

    fun sendCursorStyle(style: String) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl("session.cursor_style", buildJsonObject { put("style", style) })
    }

    fun startScreenPreview() {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl("capture.preview_start", buildJsonObject { })
    }

    fun stopScreenPreview() {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl("capture.preview_stop", buildJsonObject { })
        _previewFrame.value = null
        _snapshot.value = _snapshot.value.copy(isPreviewActive = false)
    }

    fun browsePc(root: String = "Downloads", path: String = "") {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        if (!com.movodesk.domain.FileOrganizer.isSafeRelativePath(path)) return
        sendControl("files.browse_pc", buildJsonObject {
            put("root", root)
            put("path", path)
        })
    }

    fun buildPcStreamUrl(root: String, relativePath: String): String? {
        val tok = _pcFiles.value.browseToken ?: return null
        if (activeEndpoint.isBlank()) return null
        val encRoot = java.net.URLEncoder.encode(root, "UTF-8")
        val encPath = java.net.URLEncoder.encode(relativePath, "UTF-8")
        val encTok = java.net.URLEncoder.encode(tok, "UTF-8")
        return "https://$activeEndpoint/api/v1/files/stream?root=$encRoot&path=$encPath&token=$encTok"
    }

    /**
     * Fetches a ~320px JPEG thumbnail from Windows using the pinned TLS OkHttpClient.
     */
    fun fetchPcThumbnailBytes(root: String, relativePath: String, size: Int = 320): ByteArray? {
        val client = activeHttpClient ?: return null
        val tok = _pcFiles.value.browseToken ?: return null
        if (activeEndpoint.isBlank() || _snapshot.value.state != SessionState.AUTHENTICATED) return null
        val encRoot = java.net.URLEncoder.encode(root, "UTF-8")
        val encPath = java.net.URLEncoder.encode(relativePath, "UTF-8")
        val encTok = java.net.URLEncoder.encode(tok, "UTF-8")
        val req = Request.Builder()
            .url("https://$activeEndpoint/api/v1/files/thumb?root=$encRoot&path=$encPath&token=$encTok&size=$size")
            .get()
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.bytes() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Streams a PC file directly to a local file using the pinned TLS OkHttpClient so
     * Android viewers (Gallery, Video Player, PDF, etc.) can open it via FileProvider.
     */
    private fun receiveHostPushedFile(fileName: String, expectedSize: Long, token: String) {
        val client = activeHttpClient ?: return
        if (activeEndpoint.isBlank()) return
        val url = "https://$activeEndpoint/api/v1/host/push/$token"
        Thread {
            try {
                _snapshot.value = _snapshot.value.copy(
                    fileTransferStatus = "Receiving $fileName...",
                    uploadProgress = 0f
                )
                val req = Request.Builder().url(url).get().build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        _snapshot.value = _snapshot.value.copy(
                            fileTransferStatus = "Failed receiving $fileName (HTTP ${resp.code})",
                            uploadProgress = null
                        )
                        return@Thread
                    }
                    val body = resp.body ?: return@Thread
                    val total = if (expectedSize > 0) expectedSize else body.contentLength().coerceAtLeast(1L)
                    val safeName = fileName.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").ifBlank { "received_file" }
                    val downloadsDir = java.io.File(
                        android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
                        "MovoDesk"
                    )
                    downloadsDir.mkdirs()
                    var dest = java.io.File(downloadsDir, safeName)
                    if (dest.exists()) {
                        val dot = safeName.lastIndexOf('.')
                        val base = if (dot > 0) safeName.substring(0, dot) else safeName
                        val ext = if (dot > 0) safeName.substring(dot) else ""
                        dest = java.io.File(downloadsDir, "${base}_${System.currentTimeMillis() % 10000}$ext")
                    }

                    body.byteStream().use { input ->
                        dest.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var copied = 0L
                            var lastEmit = 0L
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                copied += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmit > 120L || copied >= total) {
                                    lastEmit = now
                                    val frac = (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                    val pct = (frac * 100).toInt()
                                    _snapshot.value = _snapshot.value.copy(
                                        fileTransferStatus = "Receiving $safeName — $pct%",
                                        uploadProgress = frac
                                    )
                                }
                            }
                        }
                    }
                    _snapshot.value = _snapshot.value.copy(
                        fileTransferStatus = "Saved $safeName to Downloads/MovoDesk",
                        uploadProgress = null
                    )
                    onHostFileReceived?.invoke(safeName, expectedSize)
                }
            } catch (ex: Exception) {
                _snapshot.value = _snapshot.value.copy(
                    fileTransferStatus = "Receive error ($fileName): ${ex.message}",
                    uploadProgress = null
                )
            }
        }.start()
    }

    fun downloadPcFile(root: String, relativePath: String, destFile: java.io.File): Boolean {
        val client = activeHttpClient ?: return false
        val url = buildPcStreamUrl(root, relativePath) ?: return false
        val req = Request.Builder().url(url).get().build()
        return try {
            destFile.parentFile?.mkdirs()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val body = resp.body ?: return false
                body.byteStream().use { input ->
                    destFile.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                true
            }
        } catch (_: Exception) {
            destFile.delete()
            false
        }
    }

    fun uploadMirrorFrame(jpegBytes: ByteArray) {
        val client = activeHttpClient ?: return
        val tok = _pcFiles.value.browseToken ?: return
        if (activeEndpoint.isBlank() || _snapshot.value.state != SessionState.AUTHENTICATED) return
        val body = object : RequestBody() {
            override fun contentType() = "image/jpeg".toMediaTypeOrNull()
            override fun contentLength() = jpegBytes.size.toLong()
            override fun writeTo(sink: BufferedSink) {
                sink.write(jpegBytes)
            }
        }
        val req = Request.Builder()
            .url("https://$activeEndpoint/api/v1/mirror?token=$tok")
            .put(body)
            .build()
        try {
            client.newCall(req).execute().use { /* fire-and-forget latest frame */ }
        } catch (_: Exception) { }
    }

    fun uploadCameraFrame(jpegBytes: ByteArray) {
        val client = activeHttpClient ?: return
        val tok = _pcFiles.value.browseToken ?: return
        if (activeEndpoint.isBlank() || _snapshot.value.state != SessionState.AUTHENTICATED) return
        val body = object : RequestBody() {
            override fun contentType() = "image/jpeg".toMediaTypeOrNull()
            override fun contentLength() = jpegBytes.size.toLong()
            override fun writeTo(sink: BufferedSink) {
                sink.write(jpegBytes)
            }
        }
        val req = Request.Builder()
            .url("https://$activeEndpoint/api/v1/camera/frame?token=$tok")
            .put(body)
            .build()
        try {
            client.newCall(req).execute().use { /* fire-and-forget latest frame */ }
        } catch (_: Exception) { }
    }

    fun uploadCameraAudioChunk(pcmBytes: ByteArray) {
        val client = activeHttpClient ?: return
        val tok = _pcFiles.value.browseToken ?: return
        if (activeEndpoint.isBlank() || _snapshot.value.state != SessionState.AUTHENTICATED) return
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaTypeOrNull()
            override fun contentLength() = pcmBytes.size.toLong()
            override fun writeTo(sink: BufferedSink) {
                sink.write(pcmBytes)
            }
        }
        val req = Request.Builder()
            .url("https://$activeEndpoint/api/v1/camera/audio?token=$tok")
            .put(body)
            .build()
        try {
            client.newCall(req).execute().use { /* low-latency latest PCM chunk */ }
        } catch (_: Exception) { }
    }

    fun sendSettingsSync(key: String, value: Boolean) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl(
            "settings.sync",
            buildJsonObject {
                put("key", key)
                put("value", value)
            }
        )
    }

    @Volatile
    var onSettingsSync: ((key: String, value: Boolean) -> Unit)? = null

    fun sendCameraStatus(active: Boolean, lens: String, torchOn: Boolean, micMuted: Boolean, error: String?) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl(
            "camera.status",
            buildJsonObject {
                put("active", active)
                put("lens", lens)
                put("torchOn", torchOn)
                put("micMuted", micMuted)
                if (error != null) put("error", error)
            }
        )
    }

    fun sendPhoneStorageStatus(granted: Boolean, ip: String, port: Int, token: String) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) return
        sendControl(
            "phone.storage.status",
            buildJsonObject {
                put("granted", granted)
                put("ip", ip)
                put("port", port)
                put("token", token)
            }
        )
    }

    fun queueFileUpload(
        fileName: String,
        contentType: String,
        sizeBytes: Long,
        openStream: () -> InputStream?
    ) {
        queueMultipleFileUploads(listOf(UploadQueueItem(fileName, contentType, sizeBytes, openStream)))
    }

    /**
     * Queues one or more selected files and streams them sequentially (one active HTTPS stream at a time)
     * to prevent corrupting frames or spiking RAM.
     */
    fun queueMultipleFileUploads(items: List<UploadQueueItem>) {
        if (_snapshot.value.state != SessionState.AUTHENTICATED) {
            _snapshot.value = _snapshot.value.copy(fileTransferStatus = "Connect to Windows PC first.")
            return
        }
        val valid = mutableListOf<PendingUpload>()
        val skipped = mutableListOf<String>()
        for (item in items) {
            if (item.sizeBytes in 1L..(10L * 1024L * 1024L * 1024L)) {
                valid.add(PendingUpload(item.fileName, item.contentType, item.sizeBytes, item.openStream))
            } else {
                skipped.add(item.fileName)
            }
        }
        if (valid.isEmpty()) {
            _snapshot.value = _snapshot.value.copy(
                fileTransferStatus = if (skipped.isNotEmpty())
                    "Skipped invalid file(s): must be 1 B to 10 GB."
                else
                    "No files selected."
            )
            return
        }

        val startNow: Boolean
        synchronized(uploadLock) {
            queueCancelled = false
            val idle = pendingUpload == null && activeUploadCall == null && uploadQueue.isEmpty()
            if (idle) {
                batchTotal = valid.size
                batchIndex = 0
                batchSucceeded = 0
                batchFailedNames.clear()
                batchFailedNames.addAll(skipped)
                if (skipped.isNotEmpty()) batchTotal += skipped.size
            } else {
                batchTotal += valid.size + skipped.size
                batchFailedNames.addAll(skipped)
            }
            uploadQueue.addAll(valid)
            startNow = idle
        }
        if (startNow) {
            dispatchNextUpload()
        }
    }

    fun cancelUploadQueue() {
        synchronized(uploadLock) {
            queueCancelled = true
            uploadQueue.clear()
            pendingUpload = null
        }
        activeUploadCall?.cancel()
        activeUploadCall = null
        _snapshot.value = _snapshot.value.copy(
            fileTransferStatus = "Upload queue cancelled.",
            uploadProgress = null
        )
    }

    private fun dispatchNextUpload() {
        val next: PendingUpload
        val idx: Int
        val total: Int
        synchronized(uploadLock) {
            if (queueCancelled) return
            val polled = uploadQueue.removeFirstOrNull()
            if (polled == null) {
                val summary = when {
                    batchTotal <= 1 && batchSucceeded == 1 && batchFailedNames.isEmpty() ->
                        "Sent file to Downloads\\MovoDesk\\"
                    batchFailedNames.isEmpty() ->
                        "Sent $batchSucceeded files to Downloads\\MovoDesk\\"
                    else ->
                        "Sent $batchSucceeded of $batchTotal files (${batchFailedNames.size} failed: ${batchFailedNames.take(2).joinToString(", ")})"
                }
                _snapshot.value = _snapshot.value.copy(
                    fileTransferStatus = summary,
                    uploadProgress = null
                )
                return
            }
            next = polled
            pendingUpload = next
            batchIndex++
            idx = batchIndex
            total = batchTotal
        }

        val label = if (total > 1) "($idx of $total)" else ""
        _snapshot.value = _snapshot.value.copy(
            fileTransferStatus = "Preparing ${next.fileName} $label...".trim(),
            uploadProgress = 0f
        )
        sendControl(
            "file.upload_init",
            buildJsonObject {
                put("fileName", next.fileName)
                put("sizeBytes", next.sizeBytes)
                put("contentType", next.contentType)
            }
        )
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
        activeHttpClient = client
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

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (bytes.size <= 1) return
                when (bytes[0]) {
                    0x10.toByte() -> _previewFrame.value = bytes.substring(1).toByteArray()
                    0x11.toByte() -> {
                        val png = bytes.substring(1).toByteArray()
                        if (com.movodesk.domain.ClipboardValidation.isValidPng(png)) {
                            onRemoteClipboardImagePng?.invoke(png)
                        }
                    }
                }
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

            "capture.preview_state" -> {
                val active = env.payload["active"]?.jsonPrimitive?.content?.toBoolean() ?: false
                if (!active) _previewFrame.value = null
                _snapshot.value = _snapshot.value.copy(
                    isPreviewActive = active,
                    captureStatus = if (active) "Live PC screen preview active" else "Screen preview stopped"
                )
            }

            "camera.start", "camera.stop", "camera.switch_lens", "camera.toggle_torch", "camera.mute_mic" -> {
                val lens = env.payload["lens"]?.jsonPrimitive?.content ?: "back"
                val res = env.payload["resolution"]?.jsonPrimitive?.content ?: "720p"
                val fps = env.payload["fps"]?.jsonPrimitive?.content?.toIntOrNull() ?: 15
                onCameraCommand?.invoke(env.type, lens, res, fps)
            }

            "phone.storage.request_permission", "phone.storage.query" -> {
                onPhoneStorageCommand?.invoke(env.type)
            }

            "file.upload_ready" -> {
                val token = env.payload["uploadToken"]?.jsonPrimitive?.content ?: return
                val path = env.payload["path"]?.jsonPrimitive?.content ?: "/api/v1/files"
                val upload = pendingUpload ?: return
                pendingUpload = null
                performHttpsUpload(upload, token, path)
            }

            "files.pc_listing" -> {
                val root = env.payload["root"]?.jsonPrimitive?.content ?: "Downloads"
                val path = env.payload["path"]?.jsonPrimitive?.content ?: ""
                val token = env.payload["browseToken"]?.jsonPrimitive?.content
                val arr = env.payload["entries"] as? kotlinx.serialization.json.JsonArray
                val list = arr?.mapNotNull { el ->
                    val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                    PcFileEntry(
                        name = obj["name"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                        relativePath = obj["relativePath"]?.jsonPrimitive?.content ?: "",
                        isDirectory = obj["isDirectory"]?.jsonPrimitive?.content?.toBoolean() ?: false,
                        sizeBytes = obj["sizeBytes"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
                        category = obj["category"]?.jsonPrimitive?.content ?: "Other"
                    )
                } ?: emptyList()
                _pcFiles.value = PcFilesListing(root, path, token, list)
            }

            "host.file_offer" -> {
                val fileName = env.payload["fileName"]?.jsonPrimitive?.content ?: return
                val sizeBytes = env.payload["sizeBytes"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                val token = env.payload["token"]?.jsonPrimitive?.content ?: return
                receiveHostPushedFile(fileName, sizeBytes, token)
            }
            "settings.sync" -> {
                val key = env.payload["key"]?.jsonPrimitive?.content ?: return
                val value = env.payload["value"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: return
                onSettingsSync?.invoke(key, value)
            }
            "session.cursor_style" -> {
                val style = env.payload["style"]?.jsonPrimitive?.content?.lowercase() ?: return
                if (style in setOf("system", "aero", "crosshair", "dot")) {
                    onCursorStyleChanged?.invoke(style)
                }
            }
            "clipboard.text" -> {
                val text = env.payload["text"]?.jsonPrimitive?.content ?: return
                onRemoteClipboardText?.invoke(text)
            }

            "clipboard.result" -> {
                val ok = env.payload["ok"]?.jsonPrimitive?.content?.toBoolean() ?: false
                val kind = env.payload["kind"]?.jsonPrimitive?.content ?: "text"
                val bytes = env.payload["bytes"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                val reason = env.payload["reason"]?.jsonPrimitive?.content
                val result = com.movodesk.domain.ClipboardResult(ok, kind, bytes, reason)
                val msg = com.movodesk.domain.ClipboardValidation.formatResultMessage(result)
                val shouldPaste = pendingPasteAfterAck
                pendingPasteAfterAck = false
                if (ok && shouldPaste) {
                    sendKey("V", action = "press", modifiers = 1)
                }
                onClipboardResult?.invoke(result)
                onClipboardAck?.invoke(msg)
                _snapshot.value = _snapshot.value.copy(
                    statusMessage = msg
                )
            }

            "clipboard.ack" -> {
                // Kept for backward compatibility with older hosts that do not emit clipboard.result
                val kind = env.payload["kind"]?.jsonPrimitive?.content ?: "text"
                val msg = "Sent $kind to PC — press Ctrl+V"
                _snapshot.value = _snapshot.value.copy(
                    statusMessage = msg
                )
            }

            "clipboard.image_ready" -> {
                val token = env.payload["uploadToken"]?.jsonPrimitive?.content ?: return
                val path = env.payload["path"]?.jsonPrimitive?.content ?: "/api/v1/clipboard"
                val png = pendingClipboardPng ?: return
                pendingClipboardPng = null
                performHttpsUpload(
                    PendingUpload("clipboard.png", "image/png", png.size.toLong(), { png.inputStream() }, isClipboardImage = true),
                    token,
                    path
                )
            }

            "error" -> {
                val code = env.payload["code"]?.jsonPrimitive?.content ?: "ERROR"
                val msg = env.payload["message"]?.jsonPrimitive?.content ?: code
                val warning = if (code == "UIPI_BLOCKED" || code == "SESSION_BUSY" || code == "RATE_LIMITED" || code == "PAIRING_CLOSED" || code == "CAPABILITY_UNSUPPORTED") {
                    code
                } else {
                    _snapshot.value.warningCode
                }
                val capMsg = if (code == "CAPABILITY_UNSUPPORTED" &&
                    (msg.contains("Screenshot", true) || msg.contains("Recording", true) || msg.contains("Preview", true) || msg.contains("Clipboard", true))
                ) {
                    msg
                } else {
                    _snapshot.value.captureStatus
                }
                if (code == "CAPABILITY_UNSUPPORTED" && msg.contains("Clipboard", true)) {
                    pendingPasteAfterAck = false
                    onClipboardResult?.invoke(com.movodesk.domain.ClipboardResult(false, "clipboard", 0L, msg))
                    onClipboardAck?.invoke(msg)
                }
                _snapshot.value = _snapshot.value.copy(
                    warningCode = warning,
                    captureStatus = capMsg,
                    statusMessage = "$code: $msg"
                )
            }
        }
    }

    private fun performHttpsUpload(upload: PendingUpload, token: String, path: String) {
        val client = activeHttpClient ?: return
        val endpoint = activeEndpoint
        val (curIdx, curTotal) = synchronized(uploadLock) { batchIndex to batchTotal }
        scope.launch {
            var succeeded = false
            try {
                val mediaType = upload.contentType.toMediaTypeOrNull() ?: "application/octet-stream".toMediaTypeOrNull()
                val body = object : RequestBody() {
                    override fun contentType() = mediaType
                    override fun contentLength() = upload.sizeBytes
                    override fun writeTo(sink: BufferedSink) {
                        val stream = upload.openStream() ?: throw IllegalStateException("Cannot open selected file.")
                        stream.use { input ->
                            val buf = ByteArray(256 * 1024) // 256 KiB streaming chunk (zero full-file RAM buffer)
                            var sent = 0L
                            var lastReport = 0L
                            while (true) {
                                if (queueCancelled && !upload.isClipboardImage) {
                                    throw java.io.IOException("Cancelled")
                                }
                                val read = input.read(buf)
                                if (read <= 0) break
                                sink.write(buf, 0, read)
                                sent += read
                                if (sent - lastReport >= 128 * 1024 || sent == upload.sizeBytes) {
                                    lastReport = sent
                                    val frac = (sent.toFloat() / upload.sizeBytes.toFloat()).coerceIn(0f, 1f)
                                    val pct = (frac * 100f).toInt()
                                    val counter = if (!upload.isClipboardImage && curTotal > 1) " ($curIdx of $curTotal)" else ""
                                    _snapshot.value = _snapshot.value.copy(
                                        fileTransferStatus = if (upload.isClipboardImage)
                                            _snapshot.value.fileTransferStatus
                                        else
                                            "Sending ${upload.fileName}$counter — $pct%",
                                        uploadProgress = if (upload.isClipboardImage) _snapshot.value.uploadProgress else frac
                                    )
                                }
                            }
                        }
                    }
                }

                val request = Request.Builder()
                    .url("https://$endpoint$path")
                    .header("X-MovoDesk-Upload-Token", token)
                    .header("X-MovoDesk-File-Name", upload.fileName)
                    .put(body)
                    .build()

                val call = client.newCall(request)
                if (!upload.isClipboardImage) activeUploadCall = call
                call.execute().use { resp ->
                    if (resp.isSuccessful) {
                        succeeded = true
                        if (upload.isClipboardImage) {
                            _snapshot.value = _snapshot.value.copy(statusMessage = "Copied image to PC — ready to Ctrl+V")
                        }
                    } else if (!upload.isClipboardImage) {
                        _snapshot.value = _snapshot.value.copy(
                            fileTransferStatus = "Failed ${upload.fileName} (HTTP ${resp.code}): ${resp.message}"
                        )
                    }
                }
            } catch (ex: Exception) {
                if (!upload.isClipboardImage && !queueCancelled) {
                    _snapshot.value = _snapshot.value.copy(
                        fileTransferStatus = "Error on ${upload.fileName}: ${ex.message}"
                    )
                }
            } finally {
                if (!upload.isClipboardImage) {
                    activeUploadCall = null
                    synchronized(uploadLock) {
                        if (succeeded) batchSucceeded++
                        else if (!queueCancelled) batchFailedNames.add(upload.fileName)
                    }
                    if (!queueCancelled) {
                        dispatchNextUpload()
                    }
                }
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
            .pingInterval(3, TimeUnit.SECONDS)
            .build()
    }
}
