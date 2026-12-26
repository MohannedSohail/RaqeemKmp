package org.mohtech.app.ai.whisper

import org.mohtech.app.data.accounting.ReceivablesLedger
import org.mohtech.app.data.model.ExpenseItem

/**
 * WhisperPromptBuilder:
 * Pure-Kotlin helper that builds a compact, bounded Arabic `initial_prompt`
 * conditioning Whisper (`ggml-small-q5_1.bin`) on the user's active currency,
 * natural Levantine/Palestinian-Jordanian expense sentences (with numbers & fractions),
 * and recent/frequent ReceivablesLedger contact names.
 */
object WhisperPromptBuilder {

    private val EXCLUDED_NAMES = setOf("أنا", "الشريك")

    private data class NameStats(
        var latestTimestamp: Long,
        var frequency: Int,
        val firstSeenOrder: Int
    )

    fun buildInitialPrompt(
        activeCurrency: String,
        expenses: List<ExpenseItem>,
        maxNames: Int = 15,
        maxChars: Int = 360
    ): String {
        if (maxChars <= 0) return ""

        val currencyWord = mapCurrencyToArabicWord(activeCurrency)
        val basePrompt =
            "دفعت خمسين $currencyWord بنزين وعشرة $currencyWord قهوة ونص في السوبرماركت. " +
                "سددت فاتورة الكهرباء مية وخمسين $currencyWord بيني وبين صاحبي."

        val extractedNames = if (maxNames > 0) {
            extractContactNames(expenses, maxNames)
        } else {
            emptyList()
        }

        val candidateNames = if (extractedNames.isNotEmpty()) {
            extractedNames
        } else if (maxNames > 0) {
            listOf("أحمد", "محمد")
        } else {
            emptyList()
        }

        if (basePrompt.length >= maxChars) {
            return trimOnBoundary(basePrompt, maxChars)
        }

        if (candidateNames.isEmpty()) {
            return basePrompt
        }

        val namesPrefix = " الحساب بيني وبين "
        val sb = StringBuilder(basePrompt)
        var addedAnyName = false

        for (name in candidateNames) {
            val addition = if (!addedAnyName) "$namesPrefix$name" else "، $name"
            // Reserve 1 char for the closing period '.'
            if (sb.length + addition.length + 1 <= maxChars) {
                sb.append(addition)
                addedAnyName = true
            } else {
                break
            }
        }

        if (addedAnyName) {
            sb.append('.')
        }

        return sb.toString()
    }

    private fun mapCurrencyToArabicWord(activeCurrency: String): String {
        val trimmed = activeCurrency.trim()
        return when (trimmed.uppercase()) {
            "₪", "ILS" -> "شيكل"
            "ر.س", "SAR" -> "ريال"
            "ج.م", "EGP" -> "جنيه"
            "$", "USD" -> "دولار"
            "د.أ", "JOD" -> "دينار"
            else -> trimmed.ifBlank { "شيكل" }
        }
    }

    private fun extractContactNames(expenses: List<ExpenseItem>, maxNames: Int): List<String> {
        val activeExpenses = expenses.filter { it.deletedAt == null }
        val statsByName = LinkedHashMap<String, NameStats>()
        var orderCounter = 0

        fun recordName(rawName: String, timestamp: Long, incrementFreq: Boolean = true) {
            val normalized = rawName.trim()
            if (normalized.isBlank() || normalized in EXCLUDED_NAMES) return
            val existing = statsByName[normalized]
            if (existing == null) {
                statsByName[normalized] = NameStats(
                    latestTimestamp = timestamp,
                    frequency = if (incrementFreq) 1 else 0,
                    firstSeenOrder = orderCounter++
                )
            } else {
                if (timestamp > existing.latestTimestamp) {
                    existing.latestTimestamp = timestamp
                }
                if (incrementFreq) {
                    existing.frequency += 1
                }
            }
        }

        // Seed from ReceivablesLedger summaries (covers both receivables and payables)
        val partySummaries = ReceivablesLedger.getPartySummaries(activeExpenses)
        for (summary in partySummaries) {
            if (!summary.party.isCurrentUser) {
                recordName(summary.party.name, timestamp = Long.MIN_VALUE, incrementFreq = false)
            }
        }

        // Scan non-deleted expenses for recency & frequency across payer, participants, and allocations
        for (expense in activeExpenses) {
            val ts = expense.timestamp
            if (!expense.payer.isCurrentUser) {
                recordName(expense.payer.name, ts)
            }
            val split = expense.split
            if (split != null) {
                for (participant in split.participants) {
                    if (!participant.isCurrentUser) {
                        recordName(participant.name, ts)
                    }
                }
                for (allocation in split.allocations) {
                    if (!allocation.party.isCurrentUser) {
                        recordName(allocation.party.name, ts)
                    }
                }
            }
        }

        return statsByName.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, NameStats>> { it.value.latestTimestamp }
                    .thenByDescending { it.value.frequency }
                    .thenBy { it.value.firstSeenOrder }
            )
            .take(maxNames)
            .map { it.key }
    }

    private fun trimOnBoundary(text: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text

        val slice = text.substring(0, maxChars)
        val lastComma = slice.lastIndexOf("، ")
        val lastSpace = slice.lastIndexOf(' ')
        val cutIndex = maxOf(lastComma, lastSpace)

        val trimmed = if (cutIndex > 0) {
            slice.substring(0, cutIndex)
        } else {
            slice
        }
        return trimmed.trimEnd(' ', '،', ':')
    }
}
