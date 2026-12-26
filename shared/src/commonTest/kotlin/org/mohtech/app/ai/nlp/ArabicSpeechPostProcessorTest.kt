package org.mohtech.app.ai.nlp

import org.mohtech.app.ai.audio.AudioProcessor
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArabicSpeechPostProcessorTest {

    @Test
    fun testCleanRemovesWhisperHallucinationsAndBracketedArtifacts() {
        val raw = "[موسيقى] دفعت خمسين شيقل بانزين (تصفيق) اشتركوا في القناة"
        val cleaned = ArabicSpeechPostProcessor.clean(raw)
        assertEquals("دفعت خمسين شيكل بنزين", cleaned)
    }

    @Test
    fun testCleanNormalizesDiacriticsAndPhoneticVariants() {
        val raw = "قَهْوَة بِعَشْرَهْ شِيكِيلْ وَسُوبَر مَارْكِتْ بِمَائَة"
        val cleaned = ArabicSpeechPostProcessor.clean(raw)
        assertTrue(cleaned.contains("قهوة"))
        assertTrue(cleaned.contains("شيكل"))
        assertTrue(cleaned.contains("سوبرماركت"))
        assertTrue(cleaned.contains("مية"))
    }

    @Test
    fun testPreprocessForWhisperRemovesDcOffsetAndNormalizesQuietAudio() {
        // Quiet signal with a +2000 DC offset and +/-200 amplitude
        val quietPcm = ShortArray(1000) { i ->
            (2000 + if (i % 2 == 0) 200 else -200).toShort()
        }
        val processed = AudioProcessor.preprocessForWhisper(quietPcm)
        assertEquals(quietPcm.size, processed.size)

        // DC offset removed -> mean near 0
        val mean = processed.average()
        assertTrue(abs(mean) < 0.01, "Expected DC offset removed, got mean=$mean")

        // Quiet signal boosted without clipping
        val maxAbs = processed.maxOf { abs(it) }
        assertTrue(maxAbs > 0.02f && maxAbs <= 0.98f, "Expected boosted signal in (0.02, 0.98], got $maxAbs")
    }

    @Test
    fun testFuzzyPhoneticMatchingPositiveCasesAndProcliticPreservation() {
        assertEquals("شيكل", ArabicSpeechPostProcessor.clean("شيكال"))
        assertEquals("شيكل", ArabicSpeechPostProcessor.clean("سيكل"))
        assertEquals("بنزين", ArabicSpeechPostProcessor.clean("بنصين"))
        assertEquals("بنزين", ArabicSpeechPostProcessor.clean("بانزين"))
        assertEquals("سوبرماركت", ArabicSpeechPostProcessor.clean("سوبرمركت"))
        assertEquals("صيدلية", ArabicSpeechPostProcessor.clean("صيدليه"))
        assertEquals("بشاورما", ArabicSpeechPostProcessor.clean("بشاورما"))
        assertEquals("بشاورما", ArabicSpeechPostProcessor.clean("بشاورمة"))
        assertEquals("تكسي", ArabicSpeechPostProcessor.clean("توكسي"))

        // Combined colloquial noisy phrase
        val noisyPhrase = "دفعت خمسين سيكل بنصين في سوبرمركت وصيدليه مع بشاورما وتوكسي"
        val cleaned = ArabicSpeechPostProcessor.clean(noisyPhrase)
        assertEquals("دفعت خمسين شيكل بنزين في سوبرماركت وصيدلية مع بشاورما وتكسي", cleaned)
    }

    @Test
    fun testFalsePositiveProtectionsForShortWordsNamesProcliticsAndDigits() {
        // 3-character words (maxDist=0) and protected words must remain untouched
        assertEquals("إلي", ArabicSpeechPostProcessor.clean("إلي"))
        assertEquals("مرة", ArabicSpeechPostProcessor.clean("مرة"))
        assertEquals("حلب", ArabicSpeechPostProcessor.clean("حلب"))
        assertEquals("شكل", ArabicSpeechPostProcessor.clean("شكل"))
        assertEquals("مياه", ArabicSpeechPostProcessor.clean("مياه"))

        // Name-context protection after split/payer triggers
        assertEquals("بيني وبين سعد وأحمد", ArabicSpeechPostProcessor.clean("بيني وبين سعد وأحمد"))
        assertEquals("دفعها بقال", ArabicSpeechPostProcessor.clean("دفعها بقال"))

        // Verb proclitic protection: 'ل' and 'ب' must not be fuzzily converted into VERB_TRIGGERS
        assertEquals("لدفعة", ArabicSpeechPostProcessor.clean("لدفعة"))
        assertEquals("بسددة", ArabicSpeechPostProcessor.clean("بسددة"))
        assertEquals("دفعت", ArabicSpeechPostProcessor.clean("دفعت"))
        assertEquals("سددت", ArabicSpeechPostProcessor.clean("سددت"))

        // Digit tokens (Latin & Arabic-Indic) must never be modified by fuzzy matching
        assertEquals("دفعت 50 شيكل و ١٢٠ ريال ب15", ArabicSpeechPostProcessor.clean("دفعت 50 سيكل و ١٢٠ ريال ب15"))
    }

    @Test
    fun testCleanIsStrictlyIdempotentAcrossNoisyTranscripts() {
        val samples = listOf(
            "",
            "   ",
            "[موسيقى] دفعت خمسين سيكل بنصين في سوبرمركت (تصفيق)",
            "توكسي بعشرة شيكال من صيدليه مع بشاورما",
            "بيني وبين سعد وأحمد 50 شكل ومياه مرة إلي",
            "قَهْوَة وَشَايْ بِعَشْرَهْ جُنَيْهَاً اشتركوا في القناة"
        )

        for (sample in samples) {
            val once = ArabicSpeechPostProcessor.clean(sample)
            val twice = ArabicSpeechPostProcessor.clean(once)
            assertEquals(once, twice, "clean() must be idempotent for input: '$sample'")
        }
    }

    @Test
    fun testLevantineAndJordanianColloquialNormalization() {
        // Monetary context variants for شيكل (شيك / شكل)
        assertEquals("دفعت خمسين شيكل بنزين", ArabicSpeechPostProcessor.clean("دفعت خمسين شيك بنزين"))
        assertEquals("قهوة بعشرة شيكل", ArabicSpeechPostProcessor.clean("قهوة بعشرة شكل"))
        assertEquals("غداء ب 30 شيكل", ArabicSpeechPostProcessor.clean("غداء ب 30 شيك"))

        // Jordanian/Levantine currencies (دينار / ليرة) and بريزة preserved cleanly
        assertEquals("تكسي بعشرة دينار", ArabicSpeechPostProcessor.clean("تكسي بعشرة دينار"))
        assertEquals("فطور بخمسين ليرة بيني وبين رامي", ArabicSpeechPostProcessor.clean("فطور بخمسين ليرة بيني وبين رامي"))
        assertEquals("علكة ببريزة", ArabicSpeechPostProcessor.clean("علكة ببريزة"))

        // خمسين vs خمسة must remain distinct
        assertEquals(
            "قهوة بخمسة شيكل وشاورما بخمسين شيكل",
            ArabicSpeechPostProcessor.clean("قهوة بخمسة شكل وشاورما بخمسين شيك")
        )
    }

    @Test
    fun testFastConformerArabicCtcConfusions() {
        assertEquals(
            "اشتريت بمية شيكل عشرين شيكل لمحمد و ثلاثين لمحسن و خمسين للبيت",
            ArabicSpeechPostProcessor.clean("اشتريت بمية اكل عشرين شاكل لمحمد و ثلاثين لمحسن و خمسين للبيت")
        )
        assertEquals(
            "اشتريت أغراض ب ثلاثين شيكل عشرين على محمد و عشرة على أحمد",
            ArabicSpeechPostProcessor.clean("اشتريت أغراض ب ثلاثلاثون شاكل عشرين على محمد و عشرة على أحمد")
        )
        assertEquals(
            "اشتريت أغراض بأربعين شيكل عشرين على محمد و عشرين على أحمد",
            ArabicSpeechPostProcessor.clean("اشتريت أغراض بأربعين شاكل عشرين على محمد وع عشرين على أحمد")
        )
        assertEquals("خمسين شيكل", ArabicSpeechPostProcessor.clean("خمسمسين كل"))
    }

    @Test
    fun testCorrectKnownContactNamesRecyclesLedgerNames() {
        val contacts = setOf("أحمد", "مهند", "محسن")
        assertEquals(
            "عشرين على أحمد وعشرة لمهند",
            ArabicSpeechPostProcessor.correctKnownContactNames("عشرين على أحما وعشرة لمهنا", contacts)
        )
        // Must not alter words unrelated to contacts
        assertEquals(
            "خمسين على البيت",
            ArabicSpeechPostProcessor.correctKnownContactNames("خمسين على البيت", contacts)
        )
    }
}


