package org.mohtech.app.ai.whisper

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.mohtech.app.ai.audio.AudioProcessor
import org.mohtech.app.ai.nlp.ArabicSpeechPostProcessor
import org.mohtech.app.data.storage.AndroidContextHolder

/**
 * AndroidSherpaTranscriber:
 * 100% on-device Arabic speech-to-text powered by Sherpa-ONNX NVIDIA FastConformer CTC INT8.
 * Reads directly from Android assets with zero disk copy, manages recognizer lifecycle safely
 * with Mutex + 120s idle release + onTrimMemory, and falls back to [fallback] if unavailable.
 */
class AndroidSherpaTranscriber(
    private val context: Context? = null,
    private val fallback: LocalSpeechTranscriber? = null
) : LocalSpeechTranscriber {

    companion object {
        private const val TAG = "RaqeemSherpa"
        private const val ASSET_DIR = "sherpa-fastconformer-ar"
        private const val MODEL_ASSET = "$ASSET_DIR/model.int8.onnx"
        private const val TOKENS_ASSET = "$ASSET_DIR/tokens.txt"
        private const val IDLE_UNLOAD_DELAY_MS = 120_000L
    }

    private val recognizerMutex = Mutex()
    private var recognizer: OfflineRecognizer? = null
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var idleUnloadJob: Job? = null
    private var trimCallbackRegistered = false

    private val trimCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                idleScope.launch { releaseLocked() }
            }
        }
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onLowMemory() {
            idleScope.launch { releaseLocked() }
        }
    }

    private fun registerTrimCallbacksIfNeeded(appContext: Context) {
        if (trimCallbackRegistered) return
        try {
            appContext.applicationContext?.registerComponentCallbacks(trimCallbacks)
            trimCallbackRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun hasFastConformerAssets(appContext: Context): Boolean {
        return try {
            val entries = appContext.assets.list(ASSET_DIR)?.toSet() ?: emptySet()
            "model.int8.onnx" in entries && "tokens.txt" in entries
        } catch (_: Throwable) {
            false
        }
    }

    private fun ensureRecognizerLocked(appContext: Context): OfflineRecognizer? {
        recognizer?.let { return it }
        if (!hasFastConformerAssets(appContext)) return null
        return try {
            registerTrimCallbacksIfNeeded(appContext)
            val nemoConfig = OfflineNemoEncDecCtcModelConfig(
                model = MODEL_ASSET
            )
            val modelConfig = OfflineModelConfig(
                nemo = nemoConfig,
                tokens = TOKENS_ASSET,
                numThreads = 4,
                debug = false
            )
            val recognizerConfig = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = modelConfig,
                decodingMethod = "greedy_search"
            )
            val created = OfflineRecognizer(
                assetManager = appContext.assets,
                config = recognizerConfig
            )
            recognizer = created
            Log.i(TAG, "Initialized Sherpa-ONNX NVIDIA FastConformer Arabic CTC INT8 recognizer")
            created
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize Sherpa-ONNX FastConformer AR", t)
            null
        }
    }

    private fun scheduleIdleUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = idleScope.launch {
            delay(IDLE_UNLOAD_DELAY_MS)
            releaseLocked()
        }
    }

    private suspend fun releaseLocked() {
        recognizerMutex.withLock {
            try {
                recognizer?.release()
            } catch (_: Throwable) {
            } finally {
                recognizer = null
            }
        }
    }

    override fun isModelReady(): Boolean {
        val appContext = context ?: AndroidContextHolder.context
        if (appContext != null && hasFastConformerAssets(appContext)) {
            return true
        }
        return fallback?.isModelReady() ?: false
    }

    override fun getInstalledModels(): List<InstalledModel> {
        val appContext = context ?: AndroidContextHolder.context
        val fastConformerReady = appContext != null && hasFastConformerAssets(appContext)
        val fastConformerModel = InstalledModel(
            id = "sherpa-fastconformer-ar-int8",
            name = "NVIDIA FastConformer Arabic CTC (INT8)",
            fileName = MODEL_ASSET,
            sizeBytes = 131_700_000L,
            isInstalled = fastConformerReady,
            isDefault = fastConformerReady
        )
        val fallbackModels = fallback?.getInstalledModels().orEmpty().map {
            if (fastConformerReady) it.copy(isDefault = false) else it
        }
        return listOf(fastConformerModel) + fallbackModels
    }

    override suspend fun transcribe(
        pcm16kMono: ShortArray,
        config: WhisperModelConfig
    ): TranscribeResult = withContext(Dispatchers.Default) {
        if (pcm16kMono.isEmpty()) {
            return@withContext TranscribeResult.Failure(SpeechError.EmptyResult)
        }

        val appContext = context ?: AndroidContextHolder.context
        if (appContext == null || !hasFastConformerAssets(appContext)) {
            return@withContext fallback?.transcribe(pcm16kMono, config)
                ?: TranscribeResult.Failure(SpeechError.ModelMissing)
        }

        idleUnloadJob?.cancel()
        val startTime = System.currentTimeMillis()
        try {
            val rawText = recognizerMutex.withLock {
                val rec = ensureRecognizerLocked(appContext) ?: return@withLock null
                val floatPcm = AudioProcessor.preprocessForWhisper(pcm16kMono)
                val stream = rec.createStream()
                try {
                    stream.acceptWaveform(floatPcm, 16000)
                    rec.decode(stream)
                    rec.getResult(stream).text
                } finally {
                    stream.release()
                }
            }

            if (rawText == null) {
                return@withContext fallback?.transcribe(pcm16kMono, config)
                    ?: TranscribeResult.Failure(SpeechError.ModelLoadFailed)
            }

            val cleaned = ArabicSpeechPostProcessor.clean(rawText)
            val durationMs = System.currentTimeMillis() - startTime
            Log.i(TAG, "Moonshine-AR transcribed in ${durationMs}ms: $cleaned")

            if (cleaned.isBlank()) {
                TranscribeResult.Failure(SpeechError.EmptyResult)
            } else {
                TranscribeResult.Success(text = cleaned, durationMs = durationMs)
            }
        } catch (_: OutOfMemoryError) {
            TranscribeResult.Failure(SpeechError.OutOfMemory)
        } catch (t: Throwable) {
            Log.e(TAG, "Moonshine-AR transcription failed, trying fallback", t)
            fallback?.transcribe(pcm16kMono, config)
                ?: TranscribeResult.Failure(SpeechError.TranscriptionFailed)
        } finally {
            scheduleIdleUnload()
        }
    }

    override fun release() {
        idleUnloadJob?.cancel()
        if (trimCallbackRegistered) {
            try {
                (context ?: AndroidContextHolder.context)?.applicationContext?.unregisterComponentCallbacks(trimCallbacks)
            } catch (_: Throwable) {
            }
            trimCallbackRegistered = false
        }
        idleScope.launch { releaseLocked() }
        fallback?.release()
    }
}

