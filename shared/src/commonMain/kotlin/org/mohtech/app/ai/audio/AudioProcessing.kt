package org.mohtech.app.ai.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * AudioProcessor:
 * Mathematical utilities for raw PCM 16kHz Mono 16-bit audio buffers.
 * Includes RMS amplitude normalization, 2nd-order Butterworth High-Pass filtering,
 * and sliding/sequential chunking for audio > 30s.
 */
object AudioProcessor {

    /**
     * Standard audio parameters for Whisper.cpp.
     */
    const val SAMPLE_RATE_HZ = 16000
    const val MAX_CHUNK_DURATION_SECONDS = 30
    const val SAMPLES_PER_30S_CHUNK = SAMPLE_RATE_HZ * MAX_CHUNK_DURATION_SECONDS // 480,000 samples
    const val MAX_VAD_CHUNK_DURATION_SECONDS = 25
    const val SAMPLES_PER_25S_CHUNK = SAMPLE_RATE_HZ * MAX_VAD_CHUNK_DURATION_SECONDS // 400,000 samples

    /**
     * Applies a 2nd-order Butterworth High-Pass Biquad filter (Q = 1 / sqrt(2))
     * using Double internal state and DC-transient-free initialization.
     */
    fun applyHighPassFilter(
        samples: FloatArray,
        cutoffHz: Float = 80.0f,
        sampleRateHz: Int = SAMPLE_RATE_HZ
    ): FloatArray {
        if (samples.isEmpty()) return FloatArray(0)
        if (!cutoffHz.isFinite() || cutoffHz <= 0.0f || sampleRateHz <= 0 || cutoffHz >= sampleRateHz / 2.0f) {
            return samples.copyOf()
        }

        val q = 1.0 / sqrt(2.0)
        val omega0 = 2.0 * PI * cutoffHz.toDouble() / sampleRateHz.toDouble()
        val cosOmega0 = cos(omega0)
        val sinOmega0 = sin(omega0)
        val alpha = sinOmega0 / (2.0 * q)

        val a0 = 1.0 + alpha
        val b0 = ((1.0 + cosOmega0) / 2.0) / a0
        val b1 = (-(1.0 + cosOmega0)) / a0
        val b2 = ((1.0 + cosOmega0) / 2.0) / a0
        val a1 = (-2.0 * cosOmega0) / a0
        val a2 = (1.0 - alpha) / a0

        val output = FloatArray(samples.size)
        var x1 = samples[0].toDouble()
        var x2 = samples[0].toDouble()
        var y1 = 0.0
        var y2 = 0.0

        for (i in samples.indices) {
            val x0 = samples[i].toDouble()
            val y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            output[i] = y0.toFloat()
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
        }

        return output
    }

    /**
     * Applies the 2nd-order Butterworth High-Pass Biquad filter to 16-bit linear PCM samples.
     */
    fun applyHighPassFilter(
        pcm: ShortArray,
        cutoffHz: Float = 80.0f,
        sampleRateHz: Int = SAMPLE_RATE_HZ
    ): ShortArray {
        if (pcm.isEmpty()) return ShortArray(0)
        if (!cutoffHz.isFinite() || cutoffHz <= 0.0f || sampleRateHz <= 0 || cutoffHz >= sampleRateHz / 2.0f) {
            return pcm.copyOf()
        }

        val floatSamples = FloatArray(pcm.size) { i -> pcm[i].toFloat() / 32768.0f }
        val filtered = applyHighPassFilter(floatSamples, cutoffHz = cutoffHz, sampleRateHz = sampleRateHz)
        return ShortArray(filtered.size) { i ->
            (filtered[i] * 32767.0f).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }

    /**
     * Calculates normalized RMS audio amplitude in the range [0.0f, 1.0f]
     * from a 16-bit linear PCM ShortArray buffer.
     */
    fun calculateRmsAmplitude(pcm: ShortArray): Float {
        if (pcm.isEmpty()) return 0.0f

        var sumOfSquares = 0.0
        for (sample in pcm) {
            val normalized = sample.toDouble() / 32768.0
            sumOfSquares += normalized * normalized
        }
        val meanSquare = sumOfSquares / pcm.size
        val rms = sqrt(meanSquare).toFloat()
        return rms.coerceIn(0.0f, 1.0f)
    }

    /**
     * Calculates the Zero-Crossing Rate (ZCR) in [0.0f, 1.0f] over a window of [pcm].
     * Useful for distinguishing voiced speech from high-frequency hiss or ambient clatter.
     */
    fun calculateZeroCrossingRate(
        pcm: ShortArray,
        offset: Int = 0,
        length: Int = pcm.size - offset
    ): Float {
        if (pcm.isEmpty() || length <= 1 || offset < 0 || offset + length > pcm.size) return 0.0f

        var crossings = 0
        var prev = pcm[offset].toInt()
        for (i in (offset + 1) until (offset + length)) {
            val curr = pcm[i].toInt()
            if ((prev >= 0 && curr < 0) || (prev < 0 && curr >= 0)) {
                crossings++
            }
            prev = curr
        }
        return crossings.toFloat() / (length - 1).toFloat()
    }

    /**
     * Chunks a continuous PCM audio buffer exceeding 30 seconds into sequential
     * chunks of at most [maxChunkSamples] (default 480,000 samples = 30s @ 16kHz).
     */
    fun chunkAudio(
        pcm: ShortArray,
        maxChunkSamples: Int = SAMPLES_PER_30S_CHUNK
    ): List<ShortArray> {
        require(maxChunkSamples > 0) { "maxChunkSamples must be positive: $maxChunkSamples" }
        if (pcm.isEmpty()) return emptyList()

        val chunks = mutableListOf<ShortArray>()
        var start = 0
        while (start < pcm.size) {
            val end = minOf(start + maxChunkSamples, pcm.size)
            chunks.add(pcm.copyOfRange(start, end))
            start = end
        }
        return chunks
    }

    /**
     * Converts 16-bit PCM to normalized FloatArray for Whisper.cpp:
     * 1. Removes DC offset (subtracts mean sample value).
     * 2. Applies an 80Hz 2nd-order Butterworth High-Pass filter to attenuate rumble/wind noise.
     * 3. Applies gentle peak normalization when audio is quiet so Whisper's
     *    mel-spectrogram receives a clear signal without clipping.
     */
    fun preprocessForWhisper(pcm: ShortArray): FloatArray {
        if (pcm.isEmpty()) return FloatArray(0)

        var sum = 0.0
        for (s in pcm) {
            sum += s.toDouble()
        }
        val mean = (sum / pcm.size).toFloat()

        val centered = FloatArray(pcm.size) { i ->
            (pcm[i].toFloat() - mean) / 32768.0f
        }

        val result = applyHighPassFilter(
            samples = centered,
            cutoffHz = 80.0f,
            sampleRateHz = SAMPLE_RATE_HZ
        )

        var maxAbs = 0f
        for (value in result) {
            val a = abs(value)
            if (a > maxAbs) maxAbs = a
        }

        // Boost quiet recordings toward 0.85 peak (cap gain at 10.0x to avoid amplifying pure silence)
        if (maxAbs in 0.002f..0.60f) {
            val gain = minOf(0.85f / maxAbs, 10.0f)
            for (i in result.indices) {
                result[i] = (result[i] * gain).coerceIn(-0.98f, 0.98f)
            }
        }

        return result
    }
}
