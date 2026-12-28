package com.movodesk.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures 16 kHz mono 16-bit PCM audio from the Android microphone and streams
 * low-latency chunks over the authenticated LAN session for VB-CABLE meeting routing.
 */
class PhoneMicStreamer(
    private val onPcmChunk: (ByteArray) -> Unit
) {
    companion object {
        const val SAMPLE_RATE = 16000
    }

    private val running = AtomicBoolean(false)
    @Volatile var muted: Boolean = false
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (running.getAndSet(true)) return
        thread = Thread({
            var recorder: AudioRecord? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val bufSize = maxOf(minBuf, 3200) // ~100 ms chunks at 16 kHz 16-bit mono
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    running.set(false)
                    return@Thread
                }
                recorder.startRecording()
                val chunk = ByteArray(1600) // 50 ms at 16 kHz mono 16-bit
                while (running.get()) {
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (read > 0 && !muted) {
                        onPcmChunk(if (read == chunk.size) chunk.clone() else chunk.copyOf(read))
                    }
                }
            } catch (_: Exception) {
                // Stop quietly on disconnect / permission revoke
            } finally {
                try {
                    recorder?.stop()
                } catch (_: Exception) { }
                try {
                    recorder?.release()
                } catch (_: Exception) { }
                running.set(false)
            }
        }, "MovoDeskMicStreamer").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        thread = null
    }
}
