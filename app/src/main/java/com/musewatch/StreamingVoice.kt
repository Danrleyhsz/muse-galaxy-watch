package com.musewatch

import android.media.MediaDataSource
import android.os.SystemClock

/**
 * Muse's spoken MP3 while it streams in: Python's stream_tts() writes chunks, MediaPlayer
 * reads them as they arrive, so the reply starts playing before the download ends.
 * [onStart] runs once (on the writing thread) when there is enough audio to start.
 */
class StreamingVoice(private val onStart: () -> Unit) : MediaDataSource() {
    companion object {
        const val START_BYTES = 4 * 1024 // a few MP3 frames: enough for MediaPlayer to prepare
        private const val STALL_MS = 15_000L
    }

    private val lock = Object()
    private var data = ByteArray(64 * 1024)
    private var size = 0
    private var ended = false
    private var started = false

    val received: Int get() = synchronized(lock) { size }

    /** Called from Python (watch_main.stream_tts) for each chunk. */
    fun write(chunk: ByteArray) {
        var start = false
        synchronized(lock) {
            if (size + chunk.size > data.size) data = data.copyOf(maxOf(data.size * 2, size + chunk.size))
            System.arraycopy(chunk, 0, data, size, chunk.size)
            size += chunk.size
            if (!started && size >= START_BYTES) { started = true; start = true }
            lock.notifyAll()
        }
        if (start) onStart()
    }

    /** No more audio; starts playback now if the whole reply was shorter than START_BYTES. */
    fun end() {
        var start = false
        synchronized(lock) {
            ended = true
            if (!started && size > 0) { started = true; start = true }
            lock.notifyAll()
        }
        if (start) onStart()
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        synchronized(lock) {
            val deadline = SystemClock.uptimeMillis() + STALL_MS
            while (position >= size && !ended) {
                val left = deadline - SystemClock.uptimeMillis()
                if (left <= 0) return -1 // the stream stalled: end playback rather than hang
                lock.wait(left)
            }
            if (position >= size) return -1
            val n = minOf(length.toLong(), size - position).toInt()
            System.arraycopy(data, position.toInt(), buffer, offset, n)
            return n
        }
    }

    override fun getSize(): Long = synchronized(lock) { if (ended) size.toLong() else -1L }

    override fun close() {}
}
