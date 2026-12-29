package com.movodesk.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Environment
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Authenticated, LAN-only HTTP server on Android exposing allowed user folders
 * (`Camera`, `Pictures`, `Videos`, `Downloads`, `Documents`) with directory listing,
 * real photo & video thumbnails, and HTTP 206 Partial Content Range streaming.
 */
class PhoneStorageServer(private val context: Context) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val tokenBytes = ByteArray(18).also { SecureRandom().nextBytes(it) }
    val token: String = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)

    @Volatile
    var port: Int = 0
        private set

    fun isPermissionGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    fun getLanIpv4(): String {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: ""
                    }
                }
            }
            ""
        } catch (_: Exception) {
            ""
        }
    }

    fun start() {
        if (running.getAndSet(true)) return
        pool.execute {
            try {
                val ss = ServerSocket(0)
                serverSocket = ss
                port = ss.localPort
                while (running.get()) {
                    val client = ss.accept()
                    pool.execute { handleClient(client) }
                }
            } catch (_: Exception) {
                // Socket closed on stop
            } finally {
                running.set(false)
            }
        }
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) { }
        serverSocket = null
        port = 0
    }

    private fun resolveRootDir(root: String): File? {
        val ext = Environment.getExternalStorageDirectory()
        return when (root) {
            "Camera" -> File(ext, "DCIM/Camera")
            "Pictures" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
            "Videos" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            "Downloads" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            "Documents" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            else -> null
        }
    }

    private fun resolveSafeFile(root: String, relativePath: String): File? {
        val rootDir = resolveRootDir(root) ?: return null
        val clean = relativePath.replace('\\', '/').trimStart('/')
        if (clean.contains("..")) return null
        val candidate = if (clean.isEmpty()) rootDir else File(rootDir, clean)
        val rootCanon = rootDir.canonicalPath
        val candCanon = candidate.canonicalPath
        if (candCanon != rootCanon && !candCanon.startsWith(rootCanon + File.separator)) {
            return null
        }
        return candidate
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 15_000
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val rawTarget = parts[1]
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    }
                }

                val pathOnly = rawTarget.substringBefore('?')
                val query = parseQuery(rawTarget.substringAfter('?', ""))
                val reqToken = query["token"] ?: headers["x-movodesk-phone-token"] ?: ""
                val out = BufferedOutputStream(s.getOutputStream())

                if (reqToken != token) {
                    sendSimpleResponse(out, "401 Unauthorized", "text/plain", "Unauthorized".toByteArray())
                    return
                }

                if (!isPermissionGranted()) {
                    sendSimpleResponse(out, "403 Forbidden", "text/plain", "Storage permission not granted on phone.".toByteArray())
                    return
                }

                val root = query["root"] ?: "Downloads"
                val relPath = query["path"] ?: ""

                when (pathOnly) {
                    "/api/phone/list" -> handleList(out, root, relPath)
                    "/api/phone/thumb" -> handleThumb(out, root, relPath, query["size"]?.toIntOrNull() ?: 240)
                    "/api/phone/stream" -> handleStream(out, root, relPath, headers["range"])
                    else -> sendSimpleResponse(out, "404 Not Found", "text/plain", "Not found".toByteArray())
                }
            } catch (_: Exception) {
                // Client disconnected mid-stream
            }
        }
    }

    private fun handleList(out: BufferedOutputStream, root: String, relPath: String) {
        val dir = resolveSafeFile(root, relPath)
        val rootDir = resolveRootDir(root)
        if (dir == null || rootDir == null || !dir.exists() || !dir.isDirectory) {
            val empty = JSONObject()
                .put("root", root)
                .put("path", relPath)
                .put("entries", JSONArray())
                .toString()
            sendSimpleResponse(out, "200 OK", "application/json", empty.toByteArray(Charsets.UTF_8))
            return
        }

        val children = (dir.listFiles() ?: emptyArray())
            .asSequence()
            .filter { !it.name.startsWith(".") }
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenByDescending { it.lastModified() })
            .take(400)
            .toList()

        val cleanBase = relPath.replace('\\', '/').trim('/')
        val arr = JSONArray()
        for (f in children) {
            val rel = if (cleanBase.isEmpty()) f.name else "$cleanBase/${f.name}"
            val isDir = f.isDirectory
            val cat = categorize(f)
            arr.put(
                JSONObject()
                    .put("name", f.name)
                    .put("relativePath", rel)
                    .put("isDirectory", isDir)
                    .put("sizeBytes", if (isDir) 0L else f.length())
                    .put("category", cat)
                    .put("modifiedMs", f.lastModified())
            )
        }
        val json = JSONObject()
            .put("root", root)
            .put("path", relPath)
            .put("entries", arr)
            .toString()

        sendSimpleResponse(out, "200 OK", "application/json", json.toByteArray(Charsets.UTF_8))
    }

    private fun handleThumb(out: BufferedOutputStream, root: String, relPath: String, maxSize: Int) {
        val file = resolveSafeFile(root, relPath)
        if (file == null || !file.exists() || !file.isFile) {
            sendSimpleResponse(out, "404 Not Found", "text/plain", ByteArray(0))
            return
        }
        val size = maxSize.coerceIn(64, 512)
        val cat = categorize(file)
        val bytes = try {
            val bmp = when (cat) {
                "Photos" -> decodeSampledBitmap(file.absolutePath, size)
                "Videos" -> extractVideoFrame(file.absolutePath, size)
                else -> null
            } ?: return sendSimpleResponse(out, "404 Not Found", "text/plain", ByteArray(0))
            ByteArrayOutputStream().use { baos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 76, baos)
                bmp.recycle()
                baos.toByteArray()
            }
        } catch (_: Exception) {
            return sendSimpleResponse(out, "404 Not Found", "text/plain", ByteArray(0))
        }
        sendSimpleResponse(out, "200 OK", "image/jpeg", bytes)
    }

    private fun handleStream(out: BufferedOutputStream, root: String, relPath: String, rangeHeader: String?) {
        val file = resolveSafeFile(root, relPath)
        if (file == null || !file.exists() || !file.isFile) {
            sendSimpleResponse(out, "404 Not Found", "text/plain", "File not found".toByteArray())
            return
        }
        val total = file.length()
        val mime = guessMime(file.name)
        var start = 0L
        var end = (total - 1).coerceAtLeast(0L)
        var isPartial = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val sPart = spec.substring(0, dash).trim()
                val ePart = spec.substring(dash + 1).trim()
                start = sPart.toLongOrNull() ?: 0L
                end = ePart.toLongOrNull() ?: (total - 1).coerceAtLeast(0L)
                if (end >= total) end = (total - 1).coerceAtLeast(0L)
                if (start in 0..end) isPartial = true
            }
        }

        val length = (end - start + 1).coerceAtLeast(0L)
        val status = if (isPartial) "206 Partial Content" else "200 OK"
        val hdr = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $mime\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Content-Length: $length\r\n")
            if (isPartial) {
                append("Content-Range: bytes $start-$end/$total\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(64 * 1024)
            var remaining = length
            while (remaining > 0) {
                val read = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (read <= 0) break
                out.write(buf, 0, read)
                remaining -= read
            }
        }
        out.flush()
    }

    private fun decodeSampledBitmap(path: String, reqSize: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        var sample = 1
        while (opts.outWidth / sample > reqSize * 2 || opts.outHeight / sample > reqSize * 2) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun extractVideoFrame(path: String, reqSize: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val ratio = minOf(reqSize.toFloat() / raw.width.coerceAtLeast(1), reqSize.toFloat() / raw.height.coerceAtLeast(1), 1f)
            if (ratio < 1f) {
                val scaled = Bitmap.createScaledBitmap(raw, (raw.width * ratio).toInt().coerceAtLeast(1), (raw.height * ratio).toInt().coerceAtLeast(1), true)
                if (scaled !== raw) raw.recycle()
                scaled
            } else {
                raw
            }
        } catch (_: Exception) {
            null
        } finally {
            try { retriever.release() } catch (_: Exception) { }
        }
    }

    private fun sendSimpleResponse(out: BufferedOutputStream, status: String, contentType: String, body: ByteArray) {
        val hdr = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun parseQuery(q: String): Map<String, String> {
        if (q.isBlank()) return emptyMap()
        return q.split('&').mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) null
            else URLDecoder.decode(pair.substring(0, eq), "UTF-8") to URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
        }.toMap()
    }

    private fun categorize(file: File): String {
        if (file.isDirectory) return "Folder"
        return when (file.extension.lowercase()) {
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic" -> "Photos"
            "mp4", "mkv", "mov", "avi", "webm", "3gp" -> "Videos"
            "mp3", "wav", "flac", "aac", "ogg", "m4a" -> "Audio"
            "apk" -> "APKs"
            "pdf", "doc", "docx", "txt", "md", "xls", "xlsx", "ppt", "pptx" -> "Docs"
            "zip", "rar", "7z", "tar", "gz" -> "Archives"
            else -> "Other"
        }
    }

    private fun guessMime(name: String): String {
        return when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "pdf" -> "application/pdf"
            else -> "application/octet-stream"
        }
    }
}
