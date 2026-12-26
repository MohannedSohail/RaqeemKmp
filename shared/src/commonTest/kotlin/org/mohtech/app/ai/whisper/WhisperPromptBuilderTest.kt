package org.mohtech.app.ai.whisper

import org.mohtech.app.data.model.Allocation
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.data.model.ExpenseRecordType
import org.mohtech.app.data.model.ExpenseSplit
import org.mohtech.app.data.model.Payer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WhisperPromptBuilderTest {

    private fun makeExpense(
        id: String,
        timestamp: Long,
        payer: Payer = Payer("self", "أنا", isCurrentUser = true),
        split: ExpenseSplit? = null,
        deletedAt: Long? = null,
        recordType: ExpenseRecordType = ExpenseRecordType.PERSONAL
    ): ExpenseItem = ExpenseItem(
        id = id,
        title = "مصروف",
        amount = 50.0,
        currency = "₪",
        category = ExpenseCategory.GENERAL,
        timestamp = timestamp,
        payer = payer,
        split = split,
        deletedAt = deletedAt,
        recordType = recordType
    )

    @Test
    fun testCurrencyMappingCoversAllSupportedCurrenciesAndFallback() {
        val cases = listOf(
            "₪" to "شيكل",
            "ILS" to "شيكل",
            "ر.س" to "ريال",
            "SAR" to "ريال",
            "ج.م" to "جنيه",
            "EGP" to "جنيه",
            "$" to "دولار",
            "USD" to "دولار",
            "د.أ" to "دينار",
            "JOD" to "دينار",
            "EUR" to "EUR",
            "   " to "شيكل"
        )

        for ((currency, expectedPhrase) in cases) {
            val prompt = WhisperPromptBuilder.buildInitialPrompt(
                activeCurrency = currency,
                expenses = emptyList()
            )
            assertTrue(
                prompt.contains(expectedPhrase),
                "Prompt for currency '$currency' must contain '$expectedPhrase', got: $prompt"
            )
        }
    }

    @Test
    fun testExtractsNonDeletedContactsAcrossPayersParticipantsAndAllocationsExcludingGenericAndSelf() {
        val self = Payer("self", "أنا", isCurrentUser = true)
        val selfAlias = Payer("self2", "أنا", isCurrentUser = false)
        val genericPartner = Payer("partner", "الشريك", isCurrentUser = false)
        val tariq = Payer("p_tariq", "طارق", isCurrentUser = false)
        val salma = Payer("p_salma", "سلمى", isCurrentUser = false)
        val khaled = Payer("p_khaled", "خالد", isCurrentUser = false)
        val deletedGhost = Payer("p_ghost", "شبح محذوف", isCurrentUser = false)

        val expenses = listOf(
            // External payer
            makeExpense(
                id = "e1",
                timestamp = 1000L,
                payer = tariq
            ),
            // Split participants + allocations
            makeExpense(
                id = "e2",
                timestamp = 2000L,
                payer = self,
                recordType = ExpenseRecordType.RECEIVABLE,
                split = ExpenseSplit(
                    totalAmount = 100.0,
                    payer = self,
                    participants = listOf(self, salma, genericPartner),
                    amountPerPerson = 50.0,
                    allocations = listOf(
                        Allocation(id = "a1", party = khaled, amount = 50.0)
                    )
                )
            ),
            // Self alias with isCurrentUser=false must still be excluded
            makeExpense(
                id = "e3",
                timestamp = 3000L,
                payer = selfAlias
            ),
            // Deleted expense must be excluded
            makeExpense(
                id = "e4",
                timestamp = 4000L,
                payer = deletedGhost,
                deletedAt = 5000L,
                split = ExpenseSplit(
                    totalAmount = 40.0,
                    payer = deletedGhost,
                    participants = listOf(deletedGhost),
                    amountPerPerson = 40.0,
                    allocations = listOf(Allocation(id = "a2", party = Payer("g2", "محذوفة", false), amount = 40.0))
                )
            )
        )

        val prompt = WhisperPromptBuilder.buildInitialPrompt(
            activeCurrency = "₪",
            expenses = expenses
        )

        assertTrue(prompt.contains("طارق"), "External payer name must be included")
        assertTrue(prompt.contains("سلمى"), "Split participant name must be included")
        assertTrue(prompt.contains("خالد"), "Allocation party name must be included")
        assertFalse(prompt.contains("الشريك"), "Generic placeholder 'الشريك' must be excluded")
        assertFalse(prompt.contains("شبح محذوف"), "Deleted expense payer must be excluded")
        assertFalse(prompt.contains("محذوفة"), "Deleted allocation party must be excluded")
        assertFalse(prompt.contains("، أنا"), "Self name 'أنا' must not be appended as a contact")
    }

    @Test
    fun testEmptyOrAllExcludedExpensesUseFallbackNames() {
        val prompt = WhisperPromptBuilder.buildInitialPrompt(
            activeCurrency = "₪",
            expenses = emptyList()
        )
        assertTrue(prompt.contains("أحمد"))
        assertTrue(prompt.contains("محمد"))
    }

    @Test
    fun testMaxNamesCapPrioritizesMostRecentContacts() {
        val expenses = (1..20).map { idx ->
            makeExpense(
                id = "exp_$idx",
                timestamp = idx * 1000L,
                payer = Payer("u_$idx", "شخص_$idx", isCurrentUser = false)
            )
        }

        val prompt = WhisperPromptBuilder.buildInitialPrompt(
            activeCurrency = "₪",
            expenses = expenses,
            maxNames = 5,
            maxChars = 1000
        )

        // Most recent 5 are 20, 19, 18, 17, 16
        for (idx in 16..20) {
            assertTrue(prompt.contains("شخص_$idx"), "Expected recent contact شخص_$idx in prompt")
        }
        // Older contacts must be capped out
        for (idx in 1..15) {
            assertFalse(prompt.contains("شخص_$idx،") || prompt.endsWith("شخص_$idx"), "Older contact شخص_$idx must be capped out")
        }
    }

    @Test
    fun testMaxNamesZeroIncludesOnlyBasePrompt() {
        val expenses = listOf(
            makeExpense("e1", 1000L, payer = Payer("u1", "طارق", isCurrentUser = false))
        )
        val prompt = WhisperPromptBuilder.buildInitialPrompt(
            activeCurrency = "₪",
            expenses = expenses,
            maxNames = 0
        )
        assertFalse(prompt.contains("طارق"))
        assertFalse(prompt.contains("أحمد"))
        assertTrue(prompt.isNotBlank())
        assertTrue(prompt.contains("شيكل"))
        assertFalse(prompt.contains("دفعت، سددت، بنزين"))
    }

    @Test
    fun testPromptUsesNaturalLevantineSentencesWithoutKeywordList() {
        val prompt = WhisperPromptBuilder.buildInitialPrompt(
            activeCurrency = "₪",
            expenses = emptyList()
        )
        assertFalse(
            prompt.contains("دفعت، سددت، بنزين، قهوة"),
            "Prompt must use natural Levantine/Palestinian-Jordanian sentences rather than a comma-separated keyword list: $prompt"
        )
        assertFalse(
            prompt.contains("مصروف يومي بـ"),
            "Prompt must not use the old template prefix 'مصروف يومي بـ': $prompt"
        )
        assertTrue(
            prompt.contains("."),
            "Prompt should be formatted as natural sentence(s) ending with a period: $prompt"
        )
        assertTrue(
            prompt.contains("بيني وبين") || prompt.contains("دفعت"),
            "Prompt should include natural Levantine expense phrasing: $prompt"
        )
    }

    @Test
    fun testMaxCharsBoundaryTruncationAndZeroLimit() {
        val expenses = (1..15).map { idx ->
            makeExpense(
                id = "exp_long_$idx",
                timestamp = idx * 1000L,
                payer = Payer("ul_$idx", "صديق_طويل_الاسم_رقم_$idx", isCurrentUser = false)
            )
        }

        // Default maxChars = 360 must never be exceeded and must not leave dangling separator
        val defaultBounded = WhisperPromptBuilder.buildInitialPrompt(
            activeCurrency = "₪",
            expenses = expenses
        )
        assertTrue(defaultBounded.length <= 360, "Prompt length ${defaultBounded.length} exceeded default maxChars=360")
        assertFalse(defaultBounded.endsWith("،"))
        assertFalse(defaultBounded.endsWith(":"))

        // Tight maxChars shorter than basePrompt trims cleanly on boundary
        val tightMax = 45
        val tightBounded = WhisperPromptBuilder.buildInitialPrompt(
            activeCurrency = "₪",
            expenses = expenses,
            maxChars = tightMax
        )
        assertTrue(tightBounded.length <= tightMax, "Prompt length ${tightBounded.length} exceeded $tightMax")
        assertTrue(tightBounded.isNotEmpty())
        assertFalse(tightBounded.endsWith("،"))
        assertFalse(tightBounded.endsWith(":"))
        assertFalse(tightBounded.endsWith(" "))

        // Zero/negative maxChars yields empty string
        assertEquals("", WhisperPromptBuilder.buildInitialPrompt("₪", expenses, maxChars = 0))
        assertEquals("", WhisperPromptBuilder.buildInitialPrompt("₪", expenses, maxChars = -10))
    }
}
