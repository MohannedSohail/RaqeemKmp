package org.mohtech.app.ai.whisper

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import org.mohtech.app.ai.audio.AudioProcessor
import org.mohtech.app.data.storage.AndroidContextHolder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * AndroidRawAudioRecorder:
 * Captures 16kHz Mono 16-bit linear PCM audio using android.media.AudioRecord.
 * Emits real-time normalized RMS amplitude for UI audio wave visualization.
 * Guarantees safe release of microphone hardware resources.
 */
class AndroidRawAudioRecorder(
    private val context: Context? = null
) : RawAudioRecorder {

    companion object {
        const val SAMPLE_RATE_HZ = 16000
        const val BUFFER_SIZE_FACTOR = 2
    }

    private val isRecordingState = AtomicBoolean(false)
    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null
    private val pcmChunks = mutableListOf<ShortArray>()
    private val bufferLock = Any()

    override fun startRecording(
        onAmplitudeChanged: (Float) -> Unit,
        onError: (SpeechError) -> Unit
    ) {
        if (!isRecordingState.compareAndSet(false, true)) {
            return
        }

        val appContext = context ?: AndroidContextHolder.context
        if (appContext != null &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            isRecordingState.set(false)
            onError(SpeechError.PermissionDenied)
            return
        }

        try {
            val minBufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )

            if (minBufferSize == AudioRecord.ERROR || minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
                isRecordingState.set(false)
                onError(SpeechError.AudioCapture)
                return
            }

            val bufferSize = maxOf(minBufferSize, SAMPLE_RATE_HZ * BUFFER_SIZE_FACTOR)
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                isRecordingState.set(false)
                onError(SpeechError.AudioCapture)
                return
            }

            audioRecord = record
            synchronized(bufferLock) {
                pcmChunks.clear()
            }
            record.startRecording()

            recordingThread = thread(name = "Raqeem-AudioRecord-Thread") {
                val readBuffer = ShortArray(1600) // 100ms at 16kHz
                try {
                    while (isRecordingState.get()) {
                        val readCount = record.read(readBuffer, 0, readBuffer.size)
                        if (readCount > 0) {
                            val chunk = if (readCount == readBuffer.size) {
                                readBuffer.clone()
                            } else {
                                readBuffer.copyOf(readCount)
                            }
                            synchronized(bufferLock) {
                                pcmChunks.add(chunk)
                            }
                            val rms = AudioProcessor.calculateRmsAmplitude(chunk)
                            onAmplitudeChanged(rms)
                        } else if (readCount < 0) {
                            if (isRecordingState.get()) {
                                onError(SpeechError.AudioCapture)
                            }
                            break
                        }
                    }
                } catch (_: Throwable) {
                    if (isRecordingState.get()) {
                        onError(SpeechError.AudioCapture)
                    }
                } finally {
                    isRecordingState.set(false)
                    try {
                        record.stop()
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: SecurityException) {
            isRecordingState.set(false)
            try { audioRecord?.release() } catch (_: Throwable) {}
            audioRecord = null
            onError(SpeechError.PermissionDenied)
        } catch (_: Throwable) {
            isRecordingState.set(false)
            try { audioRecord?.release() } catch (_: Throwable) {}
            audioRecord = null
            onError(SpeechError.AudioCapture)
        }
    }

    override fun stopRecording(): ShortArray? {
        isRecordingState.set(false)
        try {
            audioRecord?.stop()
        } catch (_: Throwable) {
        }

        try {
            recordingThread?.join(500)
        } catch (_: Throwable) {
        } finally {
            recordingThread = null
        }

        try {
            audioRecord?.release()
        } catch (_: Throwable) {
        } finally {
            audioRecord = null
        }

        return synchronized(bufferLock) {
            if (pcmChunks.isEmpty()) {
                null
            } else {
                val totalSamples = pcmChunks.sumOf { it.size }
                val fullPcm = ShortArray(totalSamples)
                var offset = 0
                for (chunk in pcmChunks) {
                    chunk.copyInto(fullPcm, destinationOffset = offset)
                    offset += chunk.size
                }
                pcmChunks.clear()
                fullPcm
            }
        }
    }

    override fun isRecording(): Boolean = isRecordingState.get()

    override fun release() {
        isRecordingState.set(false)
        try {
            audioRecord?.stop()
        } catch (_: Throwable) {
        }
        try {
            recordingThread?.join(300)
        } catch (_: Throwable) {
        } finally {
            recordingThread = null
        }
        try {
            audioRecord?.release()
        } catch (_: Throwable) {
        } finally {
            audioRecord = null
        }
        synchronized(bufferLock) {
            pcmChunks.clear()
        }
    }
}

actual fun createLocalSpeechTranscriber(context: Any?): LocalSpeechTranscriber {
    val ctx = (context as? Context) ?: AndroidContextHolder.context
    return AndroidSherpaTranscriber(context = ctx)
}

actual fun createRawAudioRecorder(context: Any?): RawAudioRecorder {
    val ctx = (context as? Context) ?: AndroidContextHolder.context
    return AndroidRawAudioRecorder(ctx)
}
