package org.mohtech.app.ai.whisper

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Swift-to-Kotlin bridge for iOS on-device Sherpa-ONNX (FastConformer Arabic) & AVAudioEngine.
 * Registered from Swift at app startup in iOSApp.swift.
 */
interface IosSpeechPlatformBridge {
    fun isModelReady(): Boolean
    fun transcribePcm16kMono(pcm: ShortArray): String?
    fun startRecording(onAmplitudeChanged: (Float) -> Unit, onError: (String) -> Unit)
    fun stopRecording(): ShortArray?
    fun release()
}

object IosSpeechBridgeHolder {
    var bridge: IosSpeechPlatformBridge? = null
}

class IosLocalSpeechTranscriber : LocalSpeechTranscriber {
    override suspend fun transcribe(
        pcm16kMono: ShortArray,
        config: WhisperModelConfig
    ): TranscribeResult = withContext(Dispatchers.Default) {
        val activeBridge = IosSpeechBridgeHolder.bridge
            ?: return@withContext TranscribeResult.Failure(SpeechError.ModelMissing)
        if (!activeBridge.isModelReady()) {
            return@withContext TranscribeResult.Failure(SpeechError.ModelMissing)
        }
        if (pcm16kMono.isEmpty()) {
            return@withContext TranscribeResult.Failure(SpeechError.EmptyResult)
        }
        return@withContext try {
            val rawText = activeBridge.transcribePcm16kMono(pcm16kMono)?.trim().orEmpty()
            val cleaned = org.mohtech.app.ai.nlp.ArabicSpeechPostProcessor.clean(rawText)
            if (cleaned.isBlank()) {
                TranscribeResult.Failure(SpeechError.EmptyResult)
            } else {
                TranscribeResult.Success(text = cleaned, durationMs = 0L)
            }
        } catch (_: Throwable) {
            TranscribeResult.Failure(SpeechError.TranscriptionFailed)
        }
    }

    override fun isModelReady(): Boolean = IosSpeechBridgeHolder.bridge?.isModelReady() ?: false

    override fun getInstalledModels(): List<InstalledModel> {
        val ready = isModelReady()
        return listOf(
            InstalledModel(
                id = "sherpa-fastconformer-ar-int8",
                name = "NVIDIA FastConformer Arabic CTC (INT8)",
                fileName = "sherpa-fastconformer-ar/model.int8.onnx",
                sizeBytes = 131_700_000L,
                isInstalled = ready,
                isDefault = ready
            )
        )
    }

    override fun release() {
        IosSpeechBridgeHolder.bridge?.release()
    }
}

class IosRawAudioRecorder : RawAudioRecorder {
    private var recording = false

    override fun startRecording(
        onAmplitudeChanged: (Float) -> Unit,
        onError: (SpeechError) -> Unit
    ) {
        val activeBridge = IosSpeechBridgeHolder.bridge
        if (activeBridge == null) {
            recording = false
            onError(SpeechError.ModelMissing)
            return
        }
        recording = true
        activeBridge.startRecording(
            onAmplitudeChanged = onAmplitudeChanged,
            onError = { errCode ->
                recording = false
                val mapped = when (errCode) {
                    "PERMISSION_DENIED" -> SpeechError.PermissionDenied
                    "MODEL_MISSING" -> SpeechError.ModelMissing
                    else -> SpeechError.AudioCapture
                }
                onError(mapped)
            }
        )
    }

    override fun stopRecording(): ShortArray? {
        recording = false
        return IosSpeechBridgeHolder.bridge?.stopRecording()
    }

    override fun isRecording(): Boolean = recording

    override fun release() {
        recording = false
        IosSpeechBridgeHolder.bridge?.release()
    }
}

actual fun createLocalSpeechTranscriber(context: Any?): LocalSpeechTranscriber = IosLocalSpeechTranscriber()

actual fun createRawAudioRecorder(context: Any?): RawAudioRecorder = IosRawAudioRecorder()
