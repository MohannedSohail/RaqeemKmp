package org.mohtech.app.ai.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioProcessingTest {

    @Test
    fun testRmsSilenceYieldsZero() {
        val silence = ShortArray(16000) { 0 }
        val rms = AudioProcessor.calculateRmsAmplitude(silence)
        assertEquals(0.0f, rms, 0.0001f)
    }

    @Test
    fun testRmsFullScaleNormalizedToOne() {
        val maxWave = ShortArray(16000) { Short.MAX_VALUE }
        val rms = AudioProcessor.calculateRmsAmplitude(maxWave)
        assertTrue(rms in 0.99f..1.0f, "Full-scale PCM buffer must yield normalized RMS close to 1.0f: was $rms")
    }

    @Test
    fun testRmsNegativeFullScaleNormalizedToOne() {
        val minWave = ShortArray(16000) { Short.MIN_VALUE }
        val rms = AudioProcessor.calculateRmsAmplitude(minWave)
        assertTrue(rms in 0.99f..1.0f, "Negative full-scale PCM buffer must yield normalized RMS close to 1.0f without integer overflow: was $rms")
    }

    @Test
    fun testRmsEmptyBufferYieldsZeroSafely() {
        val empty = ShortArray(0)
        val rms = AudioProcessor.calculateRmsAmplitude(empty)
        assertEquals(0.0f, rms, "Empty buffer must safely return 0.0f without divide-by-zero")
    }

    @Test
    fun testRmsIntermediateWaveformNormalizedBetweenZeroAndOne() {
        // Generate a 440Hz sine wave PCM signal
        val sineWave = ShortArray(16000) { i ->
            val angle = 2.0 * kotlin.math.PI * 440.0 * i / 16000.0
            (sin(angle) * 16384).toInt().toShort()
        }
        val rms = AudioProcessor.calculateRmsAmplitude(sineWave)
        assertTrue(rms > 0.0f, "Non-silent audio must have positive RMS")
        assertTrue(rms < 1.0f, "Half-scale audio must have RMS strictly below 1.0f")
        assertTrue(rms in 0.0f..1.0f, "Normalized RMS must be strictly within [0.0f, 1.0f]")
    }

    @Test
    fun testAudioChunkingUnder30SecondsReturnsSingleChunk() {
        // 10 seconds @ 16kHz = 160,000 samples
        val tenSecondsAudio = ShortArray(160000) { (it % 1000).toShort() }
        val chunks = AudioProcessor.chunkAudio(tenSecondsAudio)

        assertEquals(1, chunks.size, "Audio under 30 seconds should remain in a single chunk")
        assertEquals(160000, chunks.first().size)
    }

    @Test
    fun testAudioChunkingExceeding30SecondsSplitsProperly() {
        // 35 seconds @ 16kHz = 560,000 samples (> 480,000 samples)
        val sampleCount = 560000
        val thirtyFiveSecondsAudio = ShortArray(sampleCount) { (it % 500).toShort() }

        val chunks = AudioProcessor.chunkAudio(thirtyFiveSecondsAudio)

        assertTrue(chunks.size >= 2, "Audio exceeding 30 seconds must be split into multiple chunks")
        // Maximum chunk size must not exceed 480,000 samples (30s @ 16kHz)
        for (chunk in chunks) {
            assertTrue(
                chunk.size <= AudioProcessor.SAMPLES_PER_30S_CHUNK,
                "Each chunk must not exceed 30 seconds (480,000 samples)"
            )
        }
        val totalPreservedSamples = chunks.sumOf { it.size }
        assertEquals(sampleCount, totalPreservedSamples, "All samples must be preserved across chunks without data loss")

        // Strictly verify sample-level content fidelity across concatenated chunks
        var sampleIndex = 0
        for (chunk in chunks) {
            for (sample in chunk) {
                assertEquals(
                    thirtyFiveSecondsAudio[sampleIndex],
                    sample,
                    "Sample at index $sampleIndex across chunks must match original audio without distortion"
                )
                sampleIndex++
            }
        }
        assertEquals(sampleCount, sampleIndex)
    }

    @Test
    fun testAudioChunkingExact30SecondsBoundary() {
        // Exactly 30 seconds @ 16kHz = 480,000 samples
        val exact30Seconds = ShortArray(AudioProcessor.SAMPLES_PER_30S_CHUNK) { 100 }
        val chunks = AudioProcessor.chunkAudio(exact30Seconds)

        assertEquals(1, chunks.size, "Audio of exactly 30 seconds should produce a single chunk")
        assertEquals(AudioProcessor.SAMPLES_PER_30S_CHUNK, chunks.first().size)
    }

    @Test
    fun testAudioChunkingEmptyBufferSafelyReturnsEmpty() {
        val emptyAudio = ShortArray(0)
        val chunks = AudioProcessor.chunkAudio(emptyAudio)
        assertTrue(chunks.isEmpty() || (chunks.size == 1 && chunks[0].isEmpty()), "Empty audio buffer should safely produce empty result")
    }

    @Test
    fun testAudioChunkingMultiMinuteAudioSplitsProperly() {
        // 65 seconds @ 16kHz = 1,040,000 samples
        val sampleCount = 1040000
        val longAudio = ShortArray(sampleCount) { (it % 256).toShort() }
        val chunks = AudioProcessor.chunkAudio(longAudio)

        assertEquals(3, chunks.size, "65 seconds of audio must be split into 3 chunks (30s + 30s + 5s)")
        assertEquals(AudioProcessor.SAMPLES_PER_30S_CHUNK, chunks[0].size)
        assertEquals(AudioProcessor.SAMPLES_PER_30S_CHUNK, chunks[1].size)
        assertEquals(sampleCount - 2 * AudioProcessor.SAMPLES_PER_30S_CHUNK, chunks[2].size)
        assertEquals(sampleCount, chunks.sumOf { it.size })
    }

    @Test
    fun testAudioChunkingExactMultipleOf30SecondsProducesExactChunksWithoutEmptyTrailingChunk() {
        // Exactly 60 seconds @ 16kHz = 960,000 samples (2 exact chunks of 480,000)
        val sixtySecondsAudio = ShortArray(2 * AudioProcessor.SAMPLES_PER_30S_CHUNK) { 100 }
        val chunks = AudioProcessor.chunkAudio(sixtySecondsAudio)

        assertEquals(2, chunks.size, "Audio of exactly 60 seconds must produce exactly 2 chunks without a trailing empty chunk")
        assertEquals(AudioProcessor.SAMPLES_PER_30S_CHUNK, chunks[0].size)
        assertEquals(AudioProcessor.SAMPLES_PER_30S_CHUNK, chunks[1].size)
        assertEquals(sixtySecondsAudio.size, chunks.sumOf { it.size })
    }

    @Test
    fun testAudioChunkingCustomChunkSize() {
        // 35,000 samples with custom maxChunkSamples = 16,000 (1 second chunks)
        val customAudio = ShortArray(35000) { 120 }
        val chunks = AudioProcessor.chunkAudio(customAudio, maxChunkSamples = 16000)

        assertEquals(3, chunks.size, "35,000 samples with 16k chunk size must split into 3 chunks (16k + 16k + 3k)")
        assertEquals(16000, chunks[0].size)
        assertEquals(16000, chunks[1].size)
        assertEquals(3000, chunks[2].size)
        assertEquals(35000, chunks.sumOf { it.size })
    }

    @Test
    fun testRmsSingleSampleBuffer() {
        val singleSample = ShortArray(1) { 16384 }
        val rms = AudioProcessor.calculateRmsAmplitude(singleSample)
        assertTrue(rms in 0.49f..0.51f, "Single sample at half-scale must return ~0.5f: was $rms")
    }

    @Test
    fun testRmsConstantDcSignalNormalizedCorrectly() {
        val dcSignal = ShortArray(16000) { 16384 }
        val rms = AudioProcessor.calculateRmsAmplitude(dcSignal)
        assertTrue(rms in 0.49f..0.51f, "Constant DC signal at half-scale must return ~0.5f: was $rms")
        assertFalse(rms.isNaN(), "RMS must never be NaN")
        assertFalse(rms.isInfinite(), "RMS must never be infinite")
    }

    @Test
    fun testRmsFullScaleSquareWaveNormalizedToOne() {
        // High-energy alternating full-scale square wave (+32767 / -32768)
        val squareWave = ShortArray(16000) { if (it % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE }
        val rms = AudioProcessor.calculateRmsAmplitude(squareWave)
        assertTrue(rms in 0.99f..1.0f, "Alternating full-scale square wave must yield normalized RMS close to 1.0f without overflow: was $rms")
    }

    @Test
    fun testAudioChunkingExact30SecondsPlusOneSample() {
        // Exactly 30 seconds + 1 sample @ 16kHz = 480,001 samples
        val boundaryAudio = ShortArray(AudioProcessor.SAMPLES_PER_30S_CHUNK + 1) { 50 }
        val chunks = AudioProcessor.chunkAudio(boundaryAudio)

        assertEquals(2, chunks.size, "Audio of 30 seconds + 1 sample must produce exactly 2 chunks")
        assertEquals(AudioProcessor.SAMPLES_PER_30S_CHUNK, chunks[0].size)
        assertEquals(1, chunks[1].size)
        assertEquals(boundaryAudio.size, chunks.sumOf { it.size })
    }

    @Test
    fun testAudioChunkingInvalidChunkSizeThrowsException() {
        val pcm = ShortArray(16000) { 100 }
        assertFailsWith<IllegalArgumentException>("maxChunkSamples of 0 must throw IllegalArgumentException") {
            AudioProcessor.chunkAudio(pcm, maxChunkSamples = 0)
        }
        assertFailsWith<IllegalArgumentException>("negative maxChunkSamples must throw IllegalArgumentException") {
            AudioProcessor.chunkAudio(pcm, maxChunkSamples = -100)
        }
    }

    @Test
    fun testRmsSingleSampleMinScaleAndZero() {
        val minSample = ShortArray(1) { Short.MIN_VALUE }
        val rmsMin = AudioProcessor.calculateRmsAmplitude(minSample)
        assertTrue(rmsMin in 0.99f..1.0f, "Single sample at Short.MIN_VALUE must return ~1.0f: was $rmsMin")

        val zeroSample = ShortArray(1) { 0 }
        val rmsZero = AudioProcessor.calculateRmsAmplitude(zeroSample)
        assertEquals(0.0f, rmsZero, "Single sample at 0 must return 0.0f")
    }

    private fun generateFloatSineWave(freqHz: Double, amplitude: Float = 0.5f, length: Int = 16000): FloatArray =
        FloatArray(length) { i ->
            (sin(2.0 * PI * freqHz * i / AudioProcessor.SAMPLE_RATE_HZ) * amplitude).toFloat()
        }

    private fun steadyStateRms(samples: FloatArray, skipInitial: Int = 1600): Double {
        var sumSq = 0.0
        var count = 0
        for (i in skipInitial until samples.size) {
            val v = samples[i].toDouble()
            sumSq += v * v
            count++
        }
        return if (count == 0) 0.0 else sqrt(sumSq / count)
    }

    @Test
    fun testHighPassFilterEliminatesConstantDcSignal() {
        val dc = FloatArray(16000) { 0.5f }
        val filtered = AudioProcessor.applyHighPassFilter(dc)
        assertEquals(dc.size, filtered.size)
        for (sample in filtered) {
            assertTrue(abs(sample) < 1e-4f, "DC sample must be attenuated to ~0, got $sample")
        }
    }

    @Test
    fun testHighPassFilterAttenuatesLowFrequencyHum() {
        val wave20 = generateFloatSineWave(20.0)
        val wave40 = generateFloatSineWave(40.0)
        val wave50 = generateFloatSineWave(50.0)

        val rmsIn = steadyStateRms(wave20)
        val rms20 = steadyStateRms(AudioProcessor.applyHighPassFilter(wave20))
        val rms40 = steadyStateRms(AudioProcessor.applyHighPassFilter(wave40))
        val rms50 = steadyStateRms(AudioProcessor.applyHighPassFilter(wave50))

        assertTrue(rms20 / rmsIn < 0.10, "20Hz hum must be strongly attenuated (<0.10x), ratio=${rms20 / rmsIn}")
        assertTrue(rms40 / rmsIn < 0.30, "40Hz hum must be attenuated (<0.30x), ratio=${rms40 / rmsIn}")
        assertTrue(rms50 / rmsIn < 0.45, "50Hz hum must be attenuated (<0.45x), ratio=${rms50 / rmsIn}")
        assertTrue(rms20 < rms40 && rms40 < rms50, "2nd-order Butterworth HPF attenuation must decrease monotonically with frequency")
    }

    @Test
    fun testHighPassFilterPreservesPassbandFrequencies() {
        val wave300 = generateFloatSineWave(300.0)
        val wave1000 = generateFloatSineWave(1000.0)

        val ratio300 = steadyStateRms(AudioProcessor.applyHighPassFilter(wave300)) / steadyStateRms(wave300)
        val ratio1000 = steadyStateRms(AudioProcessor.applyHighPassFilter(wave1000)) / steadyStateRms(wave1000)

        assertTrue(ratio300 in 0.95..1.05, "300Hz speech passband must be preserved (~1.0x), got $ratio300")
        assertTrue(ratio1000 in 0.97..1.03, "1000Hz speech passband must be preserved (~1.0x), got $ratio1000")
    }

    @Test
    fun testHighPassFilterShortArrayOverloadMatchesFloatFiltering() {
        val lowHumPcm = ShortArray(16000) { i ->
            (sin(2.0 * PI * 30.0 * i / AudioProcessor.SAMPLE_RATE_HZ) * 16000.0).toInt().toShort()
        }
        val speechTonePcm = ShortArray(16000) { i ->
            (sin(2.0 * PI * 1000.0 * i / AudioProcessor.SAMPLE_RATE_HZ) * 16000.0).toInt().toShort()
        }

        val filteredHum = AudioProcessor.applyHighPassFilter(lowHumPcm)
        val filteredSpeech = AudioProcessor.applyHighPassFilter(speechTonePcm)

        assertEquals(lowHumPcm.size, filteredHum.size)
        assertEquals(speechTonePcm.size, filteredSpeech.size)

        val humInRms = steadyStateRms(FloatArray(lowHumPcm.size) { lowHumPcm[it] / 32768f })
        val humOutRms = steadyStateRms(FloatArray(filteredHum.size) { filteredHum[it] / 32768f })
        val speechInRms = steadyStateRms(FloatArray(speechTonePcm.size) { speechTonePcm[it] / 32768f })
        val speechOutRms = steadyStateRms(FloatArray(filteredSpeech.size) { filteredSpeech[it] / 32768f })

        assertTrue(humOutRms / humInRms < 0.20, "ShortArray overload must attenuate 30Hz hum, ratio=${humOutRms / humInRms}")
        assertTrue((speechOutRms / speechInRms) in 0.95..1.05, "ShortArray overload must preserve 1000Hz tone, ratio=${speechOutRms / speechInRms}")
    }

    @Test
    fun testHighPassFilterEdgeCasesEmptySingleSampleAndInvalidCutoffs() {
        assertEquals(0, AudioProcessor.applyHighPassFilter(FloatArray(0)).size)
        assertEquals(0, AudioProcessor.applyHighPassFilter(ShortArray(0)).size)

        val singleFloat = AudioProcessor.applyHighPassFilter(FloatArray(1) { 0.5f })
        assertEquals(1, singleFloat.size)
        assertTrue(singleFloat[0].isFinite())
        assertEquals(0.0f, singleFloat[0], 1e-5f)

        val singleShort = AudioProcessor.applyHighPassFilter(ShortArray(1) { 1000 })
        assertEquals(1, singleShort.size)
        assertEquals(0.toShort(), singleShort[0])

        val sampleFloats = floatArrayOf(0.1f, -0.2f, 0.3f, -0.4f)
        val sampleShorts = shortArrayOf(100, -200, 300, -400)
        val invalidCutoffs = listOf(Float.NaN, Float.POSITIVE_INFINITY, 0.0f, -50.0f, 8000.0f, 9500.0f)

        for (badCutoff in invalidCutoffs) {
            val outF = AudioProcessor.applyHighPassFilter(sampleFloats, cutoffHz = badCutoff)
            assertContentEquals(sampleFloats, outF, "Invalid cutoff $badCutoff must return unchanged FloatArray copy")
            val outS = AudioProcessor.applyHighPassFilter(sampleShorts, cutoffHz = badCutoff)
            assertContentEquals(sampleShorts, outS, "Invalid cutoff $badCutoff must return unchanged ShortArray copy")
        }

        assertContentEquals(
            sampleFloats,
            AudioProcessor.applyHighPassFilter(sampleFloats, cutoffHz = 80.0f, sampleRateHz = 0)
        )
    }

    @Test
    fun testPreprocessForWhisperRemovesDcAndLowFrequencyRumbleWhilePreservingQuietSpeech() {
        assertEquals(0, AudioProcessor.preprocessForWhisper(ShortArray(0)).size)

        // Pure DC + quiet 25Hz rumble must be attenuated below boost floor and not amplified into noise
        val rumbleOnlyPcm = ShortArray(16000) { i ->
            (2500.0 + sin(2.0 * PI * 25.0 * i / AudioProcessor.SAMPLE_RATE_HZ) * 300.0).toInt().toShort()
        }
        val rumbleOut = AudioProcessor.preprocessForWhisper(rumbleOnlyPcm)
        val rumblePeak = rumbleOut.maxOf { abs(it) }
        assertTrue(rumblePeak < 0.05f, "25Hz rumble + DC must remain low amplitude, got peak=$rumblePeak")

        // Mixed DC (+2000) + 25Hz rumble (400) + quiet 600Hz speech (400) -> DC & rumble removed, 600Hz boosted cleanly
        val mixedPcm = ShortArray(16000) { i ->
            val rumble = sin(2.0 * PI * 25.0 * i / AudioProcessor.SAMPLE_RATE_HZ) * 400.0
            val speech = sin(2.0 * PI * 600.0 * i / AudioProcessor.SAMPLE_RATE_HZ) * 400.0
            (2000.0 + rumble + speech).toInt().toShort()
        }
        val processed = AudioProcessor.preprocessForWhisper(mixedPcm)
        assertEquals(mixedPcm.size, processed.size)
        val mean = processed.average()
        assertTrue(abs(mean) < 0.01, "DC offset must be removed, got mean=$mean")
        val maxAbs = processed.maxOf { abs(it) }
        assertTrue(maxAbs in 0.05f..0.98f, "Quiet speech component must be cleanly boosted without clipping, got maxAbs=$maxAbs")
    }
}
