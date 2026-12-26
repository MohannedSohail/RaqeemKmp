package org.mohtech.app.ai.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import org.mohtech.app.data.storage.AndroidContextHolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * AndroidVoicePlaybackController:
 * Plays back 16kHz Mono 16-bit PCM session audio via Android AudioTrack and manages
 * ephemeral temp WAV/PCM files inside `cacheDir/raqeem_voice_temp`.
 */
class AndroidVoicePlaybackController(
    private val context: Context? = null
) : VoicePlaybackController {

    companion object {
        private const val SAMPLE_RATE_HZ = 16_000
        private const val TEMP_DIR_NAME = "raqeem_voice_temp"
        private const val SESSION_FILE_NAME = "session_voice.pcm"
        private const val WRITE_CHUNK_SAMPLES = 1600
    }

    private val isPlayingState = AtomicBoolean(false)
    private val audioLock = Any()

    private var sessionPcm: ShortArray? = null
    private var playbackThread: Thread? = null
    private var activeTrack: AudioTrack? = null

    override val isPlaying: Boolean
        get() = isPlayingState.get()

    override val hasSessionAudio: Boolean
        get() = synchronized(audioLock) {
            val inMemory = sessionPcm
            if (inMemory != null && inMemory.isNotEmpty()) return true
            val file = resolveSessionFile()
            file != null && file.exists() && file.length() > 0L
        }

    override fun cacheSessionAudio(pcm16kMono: ShortArray) {
        stop()
        synchronized(audioLock) {
            sessionPcm = pcm16kMono.copyOf()
            writeTempPcmFile(pcm16kMono)
        }
    }

    override fun togglePlayPause(
        onPlaybackStateChanged: (Boolean) -> Unit,
        onPlaybackCompleted: () -> Unit
    ) {
        if (isPlayingState.get()) {
            stop()
            onPlaybackStateChanged(false)
            return
        }

        val pcmToPlay = synchronized(audioLock) {
            sessionPcm ?: readTempPcmFile()?.also { sessionPcm = it }
        }
        if (pcmToPlay == null || pcmToPlay.isEmpty()) {
            onPlaybackStateChanged(false)
            return
        }

        isPlayingState.set(true)
        onPlaybackStateChanged(true)

        playbackThread = thread(name = "Raqeem-VoicePlayback-Thread") {
            var track: AudioTrack? = null
            var completedNaturally = false
            try {
                val minBufferBytes = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val bufferBytes = maxOf(minBufferBytes, WRITE_CHUNK_SAMPLES * 2 * 2)

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE_HZ)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                synchronized(audioLock) {
                    activeTrack = track
                }

                track.play()
                var offset = 0
                while (isPlayingState.get() && offset < pcmToPlay.size) {
                    val count = minOf(WRITE_CHUNK_SAMPLES, pcmToPlay.size - offset)
                    val written = track.write(pcmToPlay, offset, count)
                    if (written < 0) break
                    offset += written
                }
                if (isPlayingState.get() && offset >= pcmToPlay.size) {
                    completedNaturally = true
                }
            } catch (_: Throwable) {
                completedNaturally = false
            } finally {
                isPlayingState.set(false)
                synchronized(audioLock) {
                    if (activeTrack === track) {
                        activeTrack = null
                    }
                }
                try {
                    track?.pause()
                    track?.flush()
                    track?.stop()
                } catch (_: Throwable) {}
                try {
                    track?.release()
                } catch (_: Throwable) {}

                onPlaybackStateChanged(false)
                if (completedNaturally) {
                    onPlaybackCompleted()
                }
            }
        }
    }

    override fun stop() {
        isPlayingState.set(false)
        val trackToStop = synchronized(audioLock) { activeTrack }
        try {
            trackToStop?.pause()
            trackToStop?.flush()
            trackToStop?.stop()
        } catch (_: Throwable) {}

        val threadToJoin = playbackThread
        playbackThread = null
        if (threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            try {
                threadToJoin.join(250L)
            } catch (_: InterruptedException) {}
        }
    }

    override fun clearSessionAudio() {
        stop()
        synchronized(audioLock) {
            sessionPcm = null
            deleteTempFiles()
        }
    }

    override fun cleanupStaleTempFiles() {
        synchronized(audioLock) {
            if (!isPlayingState.get()) {
                deleteTempFiles()
            }
        }
    }

    override fun release() {
        clearSessionAudio()
    }

    private fun resolveTempDir(): File? {
        val appContext = context ?: AndroidContextHolder.context ?: return null
        return File(appContext.cacheDir, TEMP_DIR_NAME)
    }

    private fun resolveSessionFile(): File? {
        val dir = resolveTempDir() ?: return null
        return File(dir, SESSION_FILE_NAME)
    }

    private fun writeTempPcmFile(pcm: ShortArray) {
        val dir = resolveTempDir() ?: return
        try {
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val file = File(dir, SESSION_FILE_NAME)
            val bytes = ByteArray(pcm.size * 2)
            for (i in pcm.indices) {
                val sample = pcm[i].toInt()
                bytes[i * 2] = (sample and 0xFF).toByte()
                bytes[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
            }
            file.writeBytes(bytes)
        } catch (_: Throwable) {
            // In-memory PCM remains available even if cache dir write fails
        }
    }

    private fun readTempPcmFile(): ShortArray? {
        val file = resolveSessionFile() ?: return null
        if (!file.exists() || file.length() < 2L) return null
        return try {
            val bytes = file.readBytes()
            val sampleCount = bytes.size / 2
            ShortArray(sampleCount) { i ->
                val low = bytes[i * 2].toInt() and 0xFF
                val high = bytes[i * 2 + 1].toInt()
                ((high shl 8) or low).toShort()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun deleteTempFiles() {
        val dir = resolveTempDir() ?: return
        try {
            if (dir.exists() && dir.isDirectory) {
                dir.listFiles()?.forEach { file ->
                    val name = file.name.lowercase()
                    if (name.endsWith(".pcm") || name.endsWith(".wav") || file.isFile) {
                        file.delete()
                    }
                }
            }
        } catch (_: Throwable) {}
    }
}

actual fun createVoicePlaybackController(context: Any?): VoicePlaybackController {
    val ctx = (context as? Context) ?: AndroidContextHolder.context
    return AndroidVoicePlaybackController(ctx)
}

