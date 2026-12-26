package org.mohtech.app.ai.audio

import kotlin.math.sqrt

/**
 * Result of Voice Activity Detection analysis on a 16kHz PCM buffer.
 */
sealed interface VadResult {
    /**
     * Speech was detected. [trimmedPcm] contains the speech with pre/post padding and compressed gaps.
     * [speechDurationMs] represents the cumulative estimated speech duration.
     */
    data class Speech(val trimmedPcm: ShortArray, val speechDurationMs: Long) : VadResult

    /**
     * No sufficient speech activity was detected (pure silence, ambient noise, or speech < minimum duration).
     */
    data object NoSpeech : VadResult
}

/**
 * VoiceActivityDetector:
 * 100% Offline pure Kotlin VAD engine for 16kHz Mono 16-bit PCM audio.
 * Uses adaptive moving noise floor energy threshold, hangover & pre-padding (~250ms),
 * initial/trailing silence trimming, and long interior pause compression (> 1s reduced to 500ms).
 * Rejects recordings without at least [minSpeechDurationMs] (default 300ms) of voiced frames.
 */
class VoiceActivityDetector(
    val sampleRateHz: Int = 16000,
    val frameDurationMs: Int = 25, // 20-30ms frame
    val minSpeechDurationMs: Int = 300, // minimum speech required
    val paddingMs: Int = 250, // hangover and pre-speech padding
    val maxInternalSilenceMs: Int = 1000, // pause ceiling
    val compressedSilenceMs: Int = 500 // compress pause to
) {
    private val frameSizeSamples: Int = (sampleRateHz * frameDurationMs) / 1000 // 400 samples
    private val paddingFrames: Int = (paddingMs + frameDurationMs - 1) / frameDurationMs // 10 frames
    private val minSpeechFrames: Int = (minSpeechDurationMs + frameDurationMs - 1) / frameDurationMs // 12 frames
    private val maxSilenceFrames: Int = (maxInternalSilenceMs + frameDurationMs - 1) / frameDurationMs // 40 frames
    private val targetSilenceFrames: Int = (compressedSilenceMs + frameDurationMs - 1) / frameDurationMs // 20 frames

    private data class FrameAnalysis(
        val totalFrames: Int,
        val frameEnergies: FloatArray,
        val isSpeech: BooleanArray,
        val totalSpeechFrames: Int,
        val firstKept: Int,
        val lastKept: Int
    )

    private fun analyzeFrames(pcm: ShortArray): FrameAnalysis? {
        if (pcm.isEmpty() || pcm.size < frameSizeSamples) {
            return null
        }

        val totalFrames = pcm.size / frameSizeSamples
        val frameEnergies = FloatArray(totalFrames)
        val frameZcr = FloatArray(totalFrames)

        // 1. Calculate RMS energy and Zero-Crossing Rate (ZCR) for each frame
        for (f in 0 until totalFrames) {
            val offset = f * frameSizeSamples
            var sumOfSquares = 0.0
            for (i in 0 until frameSizeSamples) {
                val s = pcm[offset + i].toDouble() / 32768.0
                sumOfSquares += s * s
            }
            frameEnergies[f] = sqrt(sumOfSquares / frameSizeSamples).toFloat()
            frameZcr[f] = AudioProcessor.calculateZeroCrossingRate(pcm, offset, frameSizeSamples)
        }

        // 2. Adaptive Percentile Noise Floor (10th percentile) to resist street/supermarket noise
        // without mistaking continuous quiet speech for the noise floor
        val sortedEnergies = frameEnergies.copyOf().apply { sort() }
        val p10Index = ((totalFrames - 1) * 0.10f).toInt().coerceIn(0, totalFrames - 1)
        val noiseFloor = sortedEnergies[p10Index].coerceIn(0.005f, 0.035f)
        val speechThreshold = maxOf(minOf(noiseFloor * 2.0f, 0.060f), 0.012f)

        // 3. Classify speech using energy + ZCR/speech-energy ratio gate
        val isSpeech = BooleanArray(totalFrames) { f ->
            val energy = frameEnergies[f]
            val zcr = frameZcr[f]
            if (energy < speechThreshold) {
                false
            } else {
                val energyRatio = energy / speechThreshold
                // High-ZCR hiss (> 0.48) or borderline low-energy non-voiced noise is rejected
                when {
                    energyRatio >= 3.0f -> zcr <= 0.55f
                    energyRatio >= 1.5f -> zcr in 0.005f..0.45f
                    else -> zcr in 0.01f..0.40f
                }
            }
        }

        var totalSpeechFrames = 0
        for (s in isSpeech) {
            if (s) totalSpeechFrames++
        }

        if (totalSpeechFrames < minSpeechFrames) {
            return null
        }

        // 4. Mark frames with hangover and pre-speech padding
        val keepFrame = BooleanArray(totalFrames)
        for (f in 0 until totalFrames) {
            if (isSpeech[f]) {
                val start = maxOf(0, f - paddingFrames)
                val end = minOf(totalFrames - 1, f + paddingFrames)
                for (k in start..end) {
                    keepFrame[k] = true
                }
            }
        }

        var firstKept = -1
        var lastKept = -1
        for (f in 0 until totalFrames) {
            if (keepFrame[f]) {
                if (firstKept == -1) firstKept = f
                lastKept = f
            }
        }

        if (firstKept == -1 || lastKept == -1 || (lastKept - firstKept + 1) < minSpeechFrames) {
            return null
        }

        return FrameAnalysis(
            totalFrames = totalFrames,
            frameEnergies = frameEnergies,
            isSpeech = isSpeech,
            totalSpeechFrames = totalSpeechFrames,
            firstKept = firstKept,
            lastKept = lastKept
        )
    }

    /**
     * Processes raw 16kHz linear PCM audio and returns trimmed audio or [VadResult.NoSpeech].
     * Guarantees output PCM size <= input PCM size.
     */
    fun process(pcm: ShortArray): VadResult {
        val analysis = analyzeFrames(pcm) ?: return VadResult.NoSpeech

        // Compress long interior silence down to targetSilenceFrames
        val outputFrames = mutableListOf<Int>()
        var currentSilenceStreak = 0
        for (f in analysis.firstKept..analysis.lastKept) {
            val speech = analysis.isSpeech[f]
            if (!speech) {
                currentSilenceStreak++
                if (currentSilenceStreak <= targetSilenceFrames) {
                    outputFrames.add(f)
                }
            } else {
                currentSilenceStreak = 0
                outputFrames.add(f)
            }
        }

        if (outputFrames.isEmpty()) {
            return VadResult.NoSpeech
        }

        val resultPcm = ShortArray(outputFrames.size * frameSizeSamples)
        for (i in outputFrames.indices) {
            val frameIndex = outputFrames[i]
            val srcOffset = frameIndex * frameSizeSamples
            val dstOffset = i * frameSizeSamples
            pcm.copyInto(
                destination = resultPcm,
                destinationOffset = dstOffset,
                startIndex = srcOffset,
                endIndex = srcOffset + frameSizeSamples
            )
        }

        val speechDurationMs = (analysis.totalSpeechFrames.toLong() * frameDurationMs)
        return VadResult.Speech(resultPcm, speechDurationMs)
    }

    /**
     * Splits long speech audio at natural silence boundaries into chunks of at most [maxChunkSamples]
     * (default 400,000 samples = 25s @ 16kHz). Returns an empty list when no speech is detected.
     */
    fun chunkBySilence(
        pcm: ShortArray,
        maxChunkSamples: Int = AudioProcessor.SAMPLES_PER_25S_CHUNK
    ): List<ShortArray> {
        require(maxChunkSamples > 0) { "maxChunkSamples must be positive: $maxChunkSamples" }
        val analysis = analyzeFrames(pcm) ?: return emptyList()

        val maxChunkFrames = maxChunkSamples / frameSizeSamples
        if (maxChunkFrames <= 0) {
            val trimmed = pcm.copyOfRange(
                analysis.firstKept * frameSizeSamples,
                minOf((analysis.lastKept + 1) * frameSizeSamples, pcm.size)
            )
            return AudioProcessor.chunkAudio(trimmed, maxChunkSamples)
        }

        val chunks = mutableListOf<ShortArray>()
        var currentFrame = analysis.firstKept

        while (currentFrame <= analysis.lastKept) {
            val remainingFrames = analysis.lastKept - currentFrame + 1
            if (remainingFrames <= maxChunkFrames) {
                val hasSpeech = (currentFrame..analysis.lastKept).any { analysis.isSpeech[it] }
                if (hasSpeech) {
                    val startSample = currentFrame * frameSizeSamples
                    val endSample = minOf((analysis.lastKept + 1) * frameSizeSamples, pcm.size)
                    if (endSample > startSample) {
                        chunks.add(pcm.copyOfRange(startSample, endSample))
                    }
                }
                break
            }

            val windowEnd = currentFrame + maxChunkFrames - 1
            val splitFrame = findBestSilenceSplitFrame(
                analysis = analysis,
                startFrame = currentFrame,
                windowEnd = windowEnd
            )

            val hasSpeech = (currentFrame..splitFrame).any { analysis.isSpeech[it] }
            if (hasSpeech) {
                val startSample = currentFrame * frameSizeSamples
                val endSample = minOf((splitFrame + 1) * frameSizeSamples, pcm.size)
                if (endSample > startSample) {
                    chunks.add(pcm.copyOfRange(startSample, endSample))
                }
            }
            currentFrame = splitFrame + 1
        }

        return chunks
    }

    private fun findBestSilenceSplitFrame(
        analysis: FrameAnalysis,
        startFrame: Int,
        windowEnd: Int
    ): Int {
        // Prefer the latest silence run in the upper 75% of the window; fall back to any silence in (startFrame..windowEnd]
        val preferredStart = minOf(windowEnd, startFrame + maxOf(1, (windowEnd - startFrame) / 4))
        var runStart = -1
        var runEnd = -1

        var f = windowEnd
        while (f >= preferredStart) {
            if (!analysis.isSpeech[f]) {
                if (runEnd == -1) runEnd = f
                runStart = f
            } else if (runEnd != -1) {
                break
            }
            f--
        }

        if (runEnd == -1) {
            f = preferredStart - 1
            while (f > startFrame) {
                if (!analysis.isSpeech[f]) {
                    if (runEnd == -1) runEnd = f
                    runStart = f
                } else if (runEnd != -1) {
                    break
                }
                f--
            }
        }

        if (runStart != -1 && runEnd != -1) {
            // Pick the lowest-energy frame near the middle of the silence run so chunk ends cleanly in silence
            var bestFrame = (runStart + runEnd) / 2
            var minEnergy = analysis.frameEnergies[bestFrame]
            for (k in runStart..runEnd) {
                if (analysis.frameEnergies[k] < minEnergy) {
                    minEnergy = analysis.frameEnergies[k]
                    bestFrame = k
                }
            }
            return bestFrame
        }

        // Continuous speech fallback: pick quietest frame in the last 20% of the window
        val fallbackStart = minOf(windowEnd, startFrame + ((windowEnd - startFrame) * 4) / 5)
        var quietestFrame = windowEnd
        var minEnergy = analysis.frameEnergies[windowEnd]
        for (k in fallbackStart..windowEnd) {
            if (analysis.frameEnergies[k] < minEnergy) {
                minEnergy = analysis.frameEnergies[k]
                quietestFrame = k
            }
        }
        return quietestFrame
    }
}

