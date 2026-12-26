package org.mohtech.app.ai.nlp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Targeted regression tests for reproducible bugs uncovered during Gate 2 challenge
 * in [ArabicSpeechPostProcessor].
 */
class ArabicSpeechPostProcessorRegressionTest {

    @Test
    fun testThirdPersonPayerTriggersDafaaHuAndSaddadaHuAreNotCorruptedToFirstPerson() {
        val cleanedDafaa = ArabicSpeechPostProcessor.clean("دفعه خالد 50 شيكل")
        assertEquals("دفعه خالد 50 شيكل", cleanedDafaa)

        val cleanedSaddada = ArabicSpeechPostProcessor.clean("سدده طارق 40 شيكل")
        assertEquals("سدده طارق 40 شيكل", cleanedSaddada)

        assertEquals("دفعها بقال 30 شيكل", ArabicSpeechPostProcessor.clean("دفعها بقال 30 شيكل"))
        assertEquals("سددها سعيد 25 شيكل", ArabicSpeechPostProcessor.clean("سددها سعيد 25 شيكل"))
        assertEquals("دفعه بقال 30 شيكل", ArabicSpeechPostProcessor.clean("دفعه بقال 30 شيكل"))

        // End-to-end semantic check: payer must remain خالد, not flip to أنا
        val parsed = LocalDialectExpenseParser().parseSpokenText(cleanedDafaa, defaultCurrency = "₪")
        assertEquals("خالد", parsed.items.single().payer.name)
        assertFalse(parsed.items.single().payer.isCurrentUser)
    }

    @Test
    fun testNetPhraseCorrectionDoesNotCorruptCommonWordsKuntAndBint() {
        assertEquals(
            "كنت في مطعم دفعت 50 شيكل",
            ArabicSpeechPostProcessor.clean("كنت في مطعم دفعت 50 شيكل")
        )
        assertEquals(
            "بنت دفعت 20 شيكل",
            ArabicSpeechPostProcessor.clean("بنت دفعت 20 شيكل")
        )
        assertEquals("إنترنت", ArabicSpeechPostProcessor.clean("نت"))
        assertEquals("النت", ArabicSpeechPostProcessor.clean("النت"))
        assertEquals("إنترنت", ArabicSpeechPostProcessor.clean("انترنت"))
        assertEquals("وإنترنت", ArabicSpeechPostProcessor.clean("وانترنت"))
    }

    @Test
    fun testPostFixIdempotencyAcrossAllTriggerAndNetVariants() {
        val inputs = listOf(
            "دفعه خالد 50 شيكل",
            "سدده طارق 40 شيكل",
            "دفعها بقال 30 شيكل",
            "سددها سعيد 25 شيكل",
            "كنت في مطعم دفعت 50 شيكل",
            "بنت دفعت 20 شيكل",
            "نت",
            "النت",
            "انترنت",
            "وانترنت"
        )
        for (input in inputs) {
            val once = ArabicSpeechPostProcessor.clean(input)
            val twice = ArabicSpeechPostProcessor.clean(once)
            assertEquals(once, twice, "clean() must be idempotent for '$input'")
        }
    }
}
