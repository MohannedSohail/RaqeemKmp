package org.mohtech.app.ai.whisper

/**
 * Metadata for a locally installed Whisper model file.
 */
data class InstalledModel(
    val id: String,
    val name: String,
    val fileName: String,
    val sizeBytes: Long,
    val isInstalled: Boolean,
    val isDefault: Boolean
)

/**
 * Configuration for an on-device Whisper transcription session.
 */
data class WhisperModelConfig(
    val modelFileName: String = "ggml-small-q5_1.bin",
    val language: String = "ar",
    val translate: Boolean = false,
    val initialPrompt: String = "دفعت خمسين شيكل بنزين، قهوة بعشرة شيكل، سوبرماركت بمية وعشرين ريال، عشاء بستين دينار بيني وبين أحمد.",
    val numThreads: Int = 4,
    val beamSize: Int = 3
)

/**
 * Strongly typed speech recognition errors.
 */
sealed interface SpeechError {
    data object ModelMissing : SpeechError
    data object ModelLoadFailed : SpeechError
    data object InitializationFailed : SpeechError
    data object TranscriptionFailed : SpeechError
    data object PermissionDenied : SpeechError
    data object AudioCapture : SpeechError
    data object EmptyResult : SpeechError
    data object OutOfMemory : SpeechError
    data class Unknown(val message: String) : SpeechError
}

/**
 * Result of a Whisper transcription operation.
 */
sealed interface TranscribeResult {
    data class Success(val text: String, val durationMs: Long) : TranscribeResult
    data class Failure(val error: SpeechError) : TranscribeResult
}

/**
 * Common contract for 100% on-device Whisper speech-to-text engine.
 */
interface LocalSpeechTranscriber {
    suspend fun transcribe(pcm16kMono: ShortArray, config: WhisperModelConfig = WhisperModelConfig()): TranscribeResult
    fun isModelReady(): Boolean
    fun getInstalledModels(): List<InstalledModel>
    fun release()
}

/**
 * Abstraction for the native Whisper context and inference operations.
 * Allows deterministic unit testing of context caching, argument passing, and clean resource release.
 */
interface WhisperNativeContextBridge {
    fun isLoaded(): Boolean
    fun loadContext(modelPath: String): Long
    fun loadContextFromFd(fd: Int, offset: Long, length: Long): Long = 0L
    fun freeContext(contextPtr: Long)
    fun fullTranscribe(
        contextPtr: Long,
        numThreads: Int,
        pcm: FloatArray,
        language: String,
        translate: Boolean,
        initialPrompt: String
    ): String

    fun fullTranscribe(
        contextPtr: Long,
        numThreads: Int,
        pcm: FloatArray,
        language: String,
        translate: Boolean,
        initialPrompt: String,
        beamSize: Int
    ): String = fullTranscribe(contextPtr, numThreads, pcm, language, translate, initialPrompt)
}

/**
 * Raw PCM audio recorder capturing 16kHz Mono 16-bit audio samples.
 */
interface RawAudioRecorder {
    fun startRecording(onAmplitudeChanged: (Float) -> Unit, onError: (SpeechError) -> Unit)
    fun stopRecording(): ShortArray?
    fun isRecording(): Boolean
    fun release()
    fun clearTempAudioCache() {}
}

/**
 * Platform factories for on-device Whisper audio recording and transcription.
 */
expect fun createLocalSpeechTranscriber(context: Any? = null): LocalSpeechTranscriber
expect fun createRawAudioRecorder(context: Any? = null): RawAudioRecorder
