package org.mohtech.app.ai.nlp

import kotlin.time.Clock
import org.mohtech.app.data.accounting.Money
import org.mohtech.app.data.model.Allocation
import org.mohtech.app.data.model.BankSmsProof
import org.mohtech.app.data.model.ExpenseBatch
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.data.model.ExpenseSplit
import org.mohtech.app.data.model.Payer
import org.mohtech.app.data.model.ProofType

/**
 * LocalDialectExpenseParser:
 * 100% Offline, Rule-based Arabic computational linguistics engine for colloquial dialects.
 */
class LocalDialectExpenseParser {

    companion object {
        private var idCounter: Long = 1000L
        fun nextSequence(): Long = ++idCounter

        private val quantityUnits = setOf(
            "كيلو", "كيلوغرام", "كيلو غرام", "كغ", "غرام", "جرام", "لتر", "علبة", "علب",
            "حبة", "حبات", "كرتونة", "باكيت", "ربطة", "قرص"
        )
    }

    private val numberWordTokens = setOf(
        "نص", "نصف", "ربع", "واحد", "واحدة", "اثنين", "اتنين", "تنين", "اثنان", "اثني", "اثنا", "إثنان", "إثني", "إثنا", "اتنان",
        "ثلاث", "تلات", "ثلاثة", "تلاتة", "تلاته", "ثلاثه",
        "أربع", "اربع", "أربعة", "اربعة", "اربعه", "خمس", "خمسة", "خمسه",
        "ست", "ستة", "سته", "سبع", "سبعة", "سبعه", "ثمان", "تمان", "ثمانية", "تمانية", "تمانيه", "تسع", "تسعة", "تسعه",
        "عشر", "عشرة", "عشره",
        "احدعش", "حدعش", "حداعش", "حداشر", "اتناعش", "اتناشر", "تلطعش", "تلاتاشر", "اربعتعش", "اربعتاشر",
        "خمستعش", "خمستاشر", "ستعش", "ستاشر", "سبعتعش", "سبعتاشر", "تمنتعش", "تمنتاشر", "تسعتعش", "تسعتاشر",
        "عشرين", "عشرون", "ثلاثين", "ثلاثون", "تلاتين", "أربعين", "أربعون", "اربعين", "اربعون",
        "خمسين", "خمسون", "ستين", "ستون", "سبعين", "سبعون", "ثمانين", "ثمانون", "تمانين", "تمانون", "تسعين", "تسعون",
        "مية", "مائة", "مئة", "ميه", "ميت", "ميتين", "مائتين", "مئتين",
        "ثلاثمية", "ثلاثميت", "تلاتمية", "تلاتميت", "تلاتميه", "أربعمية", "أربعميت", "اربعمية", "اربعميت", "اربعميه",
        "خمسمية", "خمسميت", "خمسميه", "خمسمائة", "خمسمئة", "ستمية", "ستميت", "ستميه",
        "سبعمية", "سبعميت", "سبعميه", "ثمانمية", "ثمانميت", "تمانمية", "تمانميت", "تمانميه", "تسعمية", "تسعميت", "تسعميه",
        "ألف", "الف", "ألفين", "الفين", "آلاف", "الاف", "تلاف", "تآلاف",
        "بريزة", "بريزه"
    )

    private val singularCurrencyUnits = setOf("دينار", "ليرة", "شيكل", "ريال", "جنيه", "دولار")
    private val fractionalCurrencyUnits = setOf("بريزة", "بريزه", "نص", "نصف", "ربع")

    private val currencyTokens = setOf(
        "شيكل", "شواكل", "شيكلين", "ريال", "ريالات", "ريالين", "جنيه", "جنيهات", "جنيهين", "جنهين",
        "دولار", "دولارين", "دينار", "دينارين", "ليرة", "ليرات", "ليرتين", "ILS", "SAR", "EGP", "USD", "JOD"
    )

    fun parseBankSms(smsBody: String, currentTimestamp: Long = 0L): BankSmsProof? {
        return BankSmsParser.parse(smsBody, currentTimestamp)
    }

    fun parseSpokenText(
        spokenText: String,
        defaultCurrency: String = "₪",
        currentTimestamp: Long = 0L
    ): ExpenseBatch {
        val trimmed = spokenText.trim()
        val normalizedText = ArabicNumberNormalizer.convertIndicDigitsToAscii(trimmed)
        val ts = if (currentTimestamp > 0L) currentTimestamp else Clock.System.now().toEpochMilliseconds()

        // 1. Detect Currency
        val currency = detectCurrency(normalizedText, defaultCurrency)

        // 2. Check for Allocation / Debt Distribution format
        val allocationBatch = tryParseAllocations(spokenText, normalizedText, currency, ts)
        if (allocationBatch != null) {
            return allocationBatch
        }

        // 3. Check for Multi-Item Spoken Phrase (e.g. "دفعت 30 بنزين و15 قهوة و100 سوبرماركت")
        val multiItemBatch = tryParseMultiItems(spokenText, normalizedText, currency, ts)
        if (multiItemBatch != null) {
            return multiItemBatch
        }

        // 4. Single-Item Fallback Parsing
        val amount = extractAmount(normalizedText)
        val category = detectCategory(normalizedText)
        val payer = detectPayer(normalizedText)
        val seq = nextSequence()
        val (split, calculatedMyShare) = detectSplit(normalizedText, amount, currency, payer, ts, seq)
        val title = extractTitle(spokenText, category)

        val item = ExpenseItem(
            id = "exp_${ts}_$seq",
            title = title,
            amount = amount,
            currency = currency,
            category = category,
            timestamp = ts,
            payer = payer,
            split = split,
            proofType = ProofType.NONE,
            rawSpokenText = spokenText,
            myShare = calculatedMyShare
        )

        return ExpenseBatch(
            batchId = "batch_$ts",
            items = listOf(item),
            totalBatchAmount = amount,
            createdAt = ts
        )
    }

    private fun tryParseAllocations(
        spokenText: String,
        normalizedText: String,
        currency: String,
        ts: Long
    ): ExpenseBatch? {
        val wordsForKeywordCheck = normalizedText.split(Regex("[\\s,.:;!؟،]+")).toSet()
        val hasMyShareKeyword = wordsForKeywordCheck.contains("إلي") || wordsForKeywordCheck.contains("لي") ||
            wordsForKeywordCheck.contains("نصيبي") || wordsForKeywordCheck.contains("حصتي")
        val hasRemainderKeyword = normalizedText.contains("الباقي على") || normalizedText.contains("والباقي على") ||
            normalizedText.contains("الباقي ل") || normalizedText.contains("والباقي ل")
        val hasPartyKeyword = Regex("""(?:^|\s)(?:و)?(?:[0-9]+|[^\s,]+)(?:\s+(?:شيكل|شواكل|ريال|جنيه|دينار|دولار|ليرة))?\s+ل(?!يرة|يرات|يرتين)[^\s,]+""").containsMatchIn(normalizedText)
        val hasAlaPartyKeyword = Regex("""(?:^|\s)(?:و)?(?:[0-9]+|[^\s,]+)(?:\s+(?:شيكل|شواكل|ريال|جنيه|دينار|دولار|ليرة))?\s+على\s+(?!حساب(?:\s|$))[^\s,]+""").containsMatchIn(normalizedText)

        if (!hasMyShareKeyword && !hasRemainderKeyword && !hasPartyKeyword && !hasAlaPartyKeyword) {
            return null
        }

        // Try extracting total amount from the first clause before allocation markers
        val splitPointRegex = Regex(
            """(?=(?:نصيبي|حصتي|إلي|لي|منهم|[0-9]+(?:\.[0-9]+)?\s+(?:إلي|لي|نصيبي|حصتي|على\s+(?!حساب)|ل(?!يرة|يرات|يرتين))|[^\s,]+\s+(?:(?:شيكل|شواكل|ريال|جنيه|دينار|دولار|ليرة)\s+)?(?:إلي|لي|على\s+(?!حساب)|ل(?!يرة|يرات|يرتين)[^\s,]+)))"""
        )
        val firstClause = normalizedText.split(splitPointRegex, limit = 2).firstOrNull()?.trim() ?: normalizedText
        var totalAmount = extractAmount(firstClause)
        if (totalAmount <= 0.0) {
            totalAmount = extractAmount(normalizedText)
        }
        if (totalAmount <= 0.0) return null

        var myShare: Double? = null
        val allocations = mutableListOf<Allocation>()
        val seq = nextSequence()

        // 1. My Share: "ثلاثين إلي", "30 إلي", "نصيبي ثلاثين", "نصيبي 30", "حصتي 30", "30 لي"
        val mySharePatterns = listOf(
            Regex("""(?:نصيبي|حصتي)\s+([0-9]+(?:\.[0-9]+)?|[^\s,]+)(?=\s|$|[،,])"""),
            Regex("""([0-9]+(?:\.[0-9]+)?|[^\s,]+)\s+(?:إلي|لي|نصيبي|حصتي)(?=\s|$|[،,])""")
        )
        for (p in mySharePatterns) {
            val m = p.find(normalizedText)
            if (m != null) {
                val token = m.groupValues[1].trim()
                val parsedAmt = parseAmountToken(token)
                if (parsedAmt != null && parsedAmt > 0.0) {
                    myShare = parsedAmt
                    break
                }
            }
        }

        // 2. Explicitly allocated parties: e.g. "أربعين للبيت", "30 لمحمد", "عشرين شيكل لمحمد", "عشرين على محمد"
        val allocRegex = Regex("""(?:^|\s)(?:و)?([0-9]+(?:\.[0-9]+)?|[^\s,]+)(?:\s+(?:شيكل|شواكل|ريال|جنيه|دينار|دولار|ليرة))?\s+ل([^\s,]+)""")
        allocRegex.findAll(normalizedText).forEach { match ->
            val amtToken = match.groupValues[1].trim()
            val rawParty = match.groupValues[2].trim()

            if (rawParty != "ي" && rawParty != "نا" && rawParty != "ي_" && rawParty != "كم" &&
                rawParty != "يرة" && rawParty != "يرات" && rawParty != "يرتين"
            ) {
                val parsedAmt = parseAmountToken(amtToken)
                if (parsedAmt != null && parsedAmt > 0.0) {
                    val partyName = when {
                        rawParty.startsWith("ل") && !rawParty.startsWith("لا") -> "ا" + rawParty
                        else -> rawParty
                    }
                    if (allocations.none { it.party.name == partyName }) {
                        val payer = Payer(id = partyName, name = partyName, isCurrentUser = false)
                        allocations.add(
                            Allocation(
                                id = "alloc_${ts}_${seq}_${partyName}",
                                party = payer,
                                amount = parsedAmt,
                                note = "مخصص لـ $partyName"
                            )
                        )
                    }
                }
            }
        }

        val alaAllocRegex = Regex("""(?:^|\s)(?:و)?([0-9]+(?:\.[0-9]+)?|[^\s,]+)(?:\s+(?:شيكل|شواكل|ريال|جنيه|دينار|دولار|ليرة))?\s+على\s+([^\s,]+)""")
        alaAllocRegex.findAll(normalizedText).forEach { match ->
            val amtToken = match.groupValues[1].trim()
            val partyName = match.groupValues[2].trim()
            if (partyName != "حساب" && partyName != "الباقي" && partyName != "حسابي") {
                val parsedAmt = parseAmountToken(amtToken)
                if (parsedAmt != null && parsedAmt > 0.0 && allocations.none { it.party.name == partyName }) {
                    val payer = Payer(id = partyName, name = partyName, isCurrentUser = false)
                    allocations.add(
                        Allocation(
                            id = "alloc_${ts}_${seq}_${partyName}",
                            party = payer,
                            amount = parsedAmt,
                            note = "على $partyName"
                        )
                    )
                }
            }
        }

        // 3. Remainder: e.g. "والباقي على محمد", "الباقي على البيت"
        val remainderRegex = Regex("""(?:والباقي|الباقي)\s+(?:على|ل)\s+([^\s,]+)""")
        val remainderMatch = remainderRegex.find(normalizedText)
        if (remainderMatch != null) {
            val partyName = remainderMatch.groupValues[1].trim()
            val currentSum = (myShare ?: 0.0) + allocations.sumOf { it.amount }
            val remainderAmt = (totalAmount - currentSum).coerceAtLeast(0.0)
            if (remainderAmt > 0.0 && allocations.none { it.party.name == partyName }) {
                val payer = Payer(id = partyName, name = partyName, isCurrentUser = false)
                allocations.add(
                    Allocation(
                        id = "alloc_${ts}_${seq}_${partyName}",
                        party = payer,
                        amount = remainderAmt,
                        note = "الباقي على $partyName"
                    )
                )
            }
        }

        if (allocations.isEmpty() && myShare == null) {
            return null
        }

        if (myShare == null && allocations.isNotEmpty()) {
            myShare = (totalAmount - allocations.sumOf { it.amount }).coerceAtLeast(0.0)
        }

        val category = detectCategory(normalizedText)
        val payer = detectPayer(normalizedText)
        val title = extractTitle(spokenText, category)

        val split = ExpenseSplit(
            totalAmount = totalAmount,
            payer = payer,
            participants = listOf(Payer("self", "أنا", true)) + allocations.map { it.party },
            amountPerPerson = myShare ?: totalAmount,
            note = "توزيع مستحقات",
            allocations = allocations
        )

        val item = ExpenseItem(
            id = "exp_${ts}_$seq",
            title = title,
            amount = totalAmount,
            currency = currency,
            category = category,
            timestamp = ts,
            payer = payer,
            split = split,
            proofType = ProofType.NONE,
            rawSpokenText = spokenText,
            myShare = myShare
        )

        return ExpenseBatch(
            batchId = "batch_$ts",
            items = listOf(item),
            totalBatchAmount = totalAmount,
            createdAt = ts
        )
    }

    private fun isNumberToken(token: String): Boolean {
        val clean = token.removePrefix("ب").removePrefix("و").trim()
        return clean.all { it.isDigit() } || numberWordTokens.contains(clean)
    }

    private fun splitMultiItemSegments(normalizedText: String): List<String> {
        // 1. First split by explicit punctuation delimiters (Arabic comma، standard comma, semicolon, newline)
        val commaParts = normalizedText.split(Regex("""[،,;\n]+"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (commaParts.size >= 2 && commaParts.all { extractAmount(it) > 0.0 }) {
            return commaParts
        }

        val tokens = normalizedText.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.size < 4) return emptyList()

        val splitIndices = mutableListOf<Int>()
        for (i in 1 until tokens.size) {
            val token = tokens[i]
            val prevToken = tokens[i - 1]

            val isAndWord = token == "و" && i + 1 < tokens.size
            val isAndPrefix = token.startsWith("و") && token.length > 1

            if (isAndWord) {
                val nextToken = tokens[i + 1]
                val cleanPrev = prevToken.removePrefix("ب").removePrefix("و").trim()
                val isCompoundNumber = isNumberToken(prevToken) && isNumberToken(nextToken) &&
                    ArabicNumberNormalizer.isValidCompoundJoin(prevToken, nextToken)
                val isCompoundFraction = cleanPrev in singularCurrencyUnits && nextToken in fractionalCurrencyUnits
                if (!isCompoundNumber && !isCompoundFraction) {
                    val remaining = tokens.subList(i + 1, tokens.size).joinToString(" ")
                    if (extractAmount(remaining) > 0.0) {
                        splitIndices.add(i)
                    }
                }
            } else if (isAndPrefix) {
                val afterW = token.substring(1)
                val cleanPrev = prevToken.removePrefix("ب").removePrefix("و").trim()
                val isCompoundNumber = isNumberToken(prevToken) && isNumberToken(afterW) &&
                    ArabicNumberNormalizer.isValidCompoundJoin(prevToken, afterW)
                val isCompoundFraction = cleanPrev in singularCurrencyUnits && afterW in fractionalCurrencyUnits
                if (!isCompoundNumber && !isCompoundFraction) {
                    val remaining = tokens.subList(i, tokens.size).joinToString(" ").replaceFirst(Regex("^و"), "")
                    if (extractAmount(remaining) > 0.0) {
                        splitIndices.add(i)
                    }
                }
            }
        }

        if (splitIndices.isEmpty()) return emptyList()

        val segments = mutableListOf<String>()
        var start = 0
        for (splitIdx in splitIndices) {
            val seg = tokens.subList(start, splitIdx).joinToString(" ").trim()
                .replaceFirst(Regex("^و(?=[0-9\\u0621-\\u064A])"), "").trim()
            if (seg.isNotBlank() && extractAmount(seg) > 0.0) {
                segments.add(seg)
                start = if (tokens[splitIdx] == "و") splitIdx + 1 else splitIdx
            }
        }
        val lastSeg = tokens.subList(start, tokens.size).joinToString(" ")
            .replaceFirst(Regex("^و"), "").trim()
        if (lastSeg.isNotBlank() && extractAmount(lastSeg) > 0.0) {
            segments.add(lastSeg)
        }

        return if (segments.size >= 2) segments else emptyList()
    }

    private fun tryParseMultiItems(
        spokenText: String,
        normalizedText: String,
        currency: String,
        ts: Long
    ): ExpenseBatch? {
        if (normalizedText.contains("بيني وبين") || normalizedText.contains("قسمة علينا") ||
            normalizedText.contains("النص بالنص") || normalizedText.contains("سددت عن") ||
            normalizedText.contains("دفعت عن") || normalizedText.contains("دفع عني") ||
            normalizedText.contains("سدد عني") || normalizedText.contains("على حساب")
        ) {
            return null
        }

        val rawSegments = splitMultiItemSegments(normalizedText)
        if (rawSegments.size < 2) {
            return null
        }

        val items = mutableListOf<ExpenseItem>()
        for (seg in rawSegments) {
            val trimmedSeg = seg.trim().replaceFirst(Regex("^و(?=\\S)"), "").trim()
            val segAmt = extractAmount(trimmedSeg)
            if (segAmt <= 0.0) {
                return null
            }
            val segCurrency = detectCurrency(trimmedSeg, currency)
            val segCategory = detectCategory(trimmedSeg)
            val segTitle = extractTitle(trimmedSeg, segCategory)
            val segSeq = nextSequence()
            items.add(
                ExpenseItem(
                    id = "exp_${ts}_$segSeq",
                    title = segTitle,
                    amount = segAmt,
                    currency = segCurrency,
                    category = segCategory,
                    timestamp = ts,
                    payer = Payer("self", "أنا", true),
                    proofType = ProofType.NONE,
                    rawSpokenText = trimmedSeg
                )
            )
        }

        if (items.size < 2) return null

        return ExpenseBatch(
            batchId = "batch_$ts",
            items = items,
            totalBatchAmount = items.sumOf { it.amount },
            createdAt = ts
        )
    }

    private fun parseAmountToken(token: String): Double? {
        val clean = token.removePrefix("و").removePrefix("ب").trim()
        clean.toDoubleOrNull()?.let { return it }
        return ArabicNumberNormalizer.parseArabicNumberWords(clean)
    }

    private fun detectCurrency(text: String, defaultCurrency: String): String {
        return when {
            text.contains("شيكل") || text.contains("شواكل") || text.contains("شيكلين") || text.contains("ILS") -> "₪"
            text.contains("ريال") || text.contains("ريالات") || text.contains("ريالين") || text.contains("SAR") -> "ر.س"
            text.contains("جنيه") || text.contains("جنيهات") || text.contains("جنيهين") || text.contains("جنهين") || text.contains("EGP") -> "ج.م"
            text.contains("دولار") || text.contains("دولارين") || text.contains("USD") -> "$"
            text.contains("دينار") || text.contains("دينارين") || text.contains("JOD") -> "د.أ"
            else -> defaultCurrency
        }
    }

    private fun extractAmount(text: String): Double {
        // First check explicit digit preceded by 'ب' or adjacent to currency:
        // e.g., "ب 50 شيكل", "ب 15 شيكل", "ب 120 جنيه", "١٢٠ ريال" (120 ريال)
        val prepDigitRegex = Regex("""(?:^|\s)ب\s*([0-9]+(?:\.[0-9]+)?)""")
        prepDigitRegex.find(text)?.let {
            it.groupValues[1].toDoubleOrNull()?.let { amt -> return amt }
        }

        val currencyDigitRegex = Regex("""([0-9]+(?:\.[0-9]+)?)\s*(?:شيكل|شواكل|ريال|ريالات|جنيه|جنيهات|دولار|دينار|ليرة|ليرات|ILS|SAR|EGP|USD|JOD)""")
        currencyDigitRegex.find(text)?.let {
            it.groupValues[1].toDoubleOrNull()?.let { amt -> return amt }
        }

        // Generic standalone digit (make sure it's not a quantity like "2 كيلو")
        val standaloneDigitRegex = Regex("""\b([0-9]+(?:\.[0-9]+)?)\b""")
        for (match in standaloneDigitRegex.findAll(text)) {
            val amt = match.groupValues[1].toDoubleOrNull()
            if (amt != null) {
                val afterIndex = match.range.last + 1
                val afterText = if (afterIndex < text.length) text.substring(afterIndex).trimStart() else ""
                val firstWordAfter = afterText.split(Regex("\\s+")).firstOrNull() ?: ""
                if (!quantityUnits.contains(firstWordAfter)) {
                    return amt
                }
            }
        }

        // Check Arabic Number Words (e.g. "بعشرة", "مية وخمسين", "خمسمية", "بستين", "بثلاثين", "ألفين وميتين", "عشرين")
        val words = text.split(Regex("\\s+"))
        var i = 0
        while (i < words.size) {
            val w = words[i].trim()
            val cleanW = w.removePrefix("ب").removePrefix("و")

            val isFollowedByQuantity = (i + 1 < words.size && quantityUnits.contains(words[i + 1].trim()))

            // Check dual currency forms e.g. "شيكلين", "بشيكلين", "بريالين"
            ArabicNumberNormalizer.parseDualCurrencyAmount(w)?.let { dualAmt ->
                if (!isFollowedByQuantity) return dualAmt
            }

            // Check singular currency + fractional coin/unit e.g. "بدينار وبريزة" -> 1.1
            if (cleanW in singularCurrencyUnits && i + 1 < words.size) {
                val nextClean = words[i + 1].trim().removePrefix("و")
                val fractionVal = when (nextClean) {
                    "بريزة", "بريزه" -> 0.1
                    "نص", "نصف" -> 0.5
                    "ربع" -> 0.25
                    else -> null
                }
                if (fractionVal != null) {
                    return 1.0 + fractionVal
                }
            }

            // Check standalone Levantine/Jordanian coin "بريزة" / "ببريزة" (0.10)
            if ((cleanW == "بريزة" || cleanW == "بريزه") && !isFollowedByQuantity) {
                return 0.1
            }

            // Check if this token starts an Arabic number word sequence
            if (numberWordTokens.contains(cleanW) && !isFollowedByQuantity && cleanW != "نص" && cleanW != "نصف" && cleanW != "ربع") {
                val candidateTokens = mutableListOf<String>()
                candidateTokens.add(w)
                var j = i + 1
                while (j < words.size) {
                    val nextW = words[j].trim()
                    val cleanNext = nextW.removePrefix("و").removePrefix("ب")
                    if (numberWordTokens.contains(cleanNext)) {
                        candidateTokens.add(nextW)
                        j++
                    } else {
                        break
                    }
                }
                val phrase = candidateTokens.joinToString(" ")
                val parsed = ArabicNumberNormalizer.parseArabicNumberWords(phrase)
                if (parsed != null && parsed > 0.0) {
                    return parsed
                }
                i = j
            } else if ((cleanW == "نص" || cleanW == "نصف" || cleanW == "ربع") && !isFollowedByQuantity) {
                val nextW = if (i + 1 < words.size) words[i + 1].trim() else ""
                if (currencyTokens.contains(nextW)) {
                    return if (cleanW == "ربع") 0.25 else 0.5
                }
                i++
            } else {
                i++
            }
        }

        return 0.0
    }

    private fun detectCategory(text: String): ExpenseCategory {
        val lower = text.lowercase()
        val wordTokens = lower.split(Regex("[\\s,.:;!؟،]+")).map { it.trim() }.toSet()

        return when {
            // Transport
            lower.contains("بنزين") || lower.contains("سولار") || lower.contains("ديزل") ||
            lower.contains("وقود") || lower.contains("تكسي") || lower.contains("تاكسي") ||
            lower.contains("أوبر") || lower.contains("اوبر") || lower.contains("كريم") ||
            lower.contains("إندرايف") || lower.contains("اندرايف") || lower.contains("ديدي") ||
            lower.contains("مواصلات") || lower.contains("باص") || lower.contains("ميكروباص") ||
            lower.contains("سرفيس") || lower.contains("مترو") || lower.contains("قطار") ||
            lower.contains("توكتوك") || lower.contains("كارت باص") || lower.contains("كوشوك") ||
            lower.contains("إطارات") || lower.contains("بنشر") || lower.contains("غسيل") ||
            lower.contains("تغيير زيت") || lower.contains("ميكانيكي") || lower.contains("تصليح") ||
            lower.contains("موقف") || lower.contains("باركنج") || lower.contains("ركنة") -> ExpenseCategory.TRANSPORT

            // Dining
            lower.contains("قهوة") || lower.contains("قهوه") || lower.contains("شاي") ||
            lower.contains("كابتشينو") || lower.contains("لاتيه") || lower.contains("اسبرسو") ||
            lower.contains("إسبرسو") || lower.contains("نسكافيه") || lower.contains("عصير") ||
            lower.contains("عشاء") || lower.contains("عشا") || lower.contains("غداء") ||
            lower.contains("غدا") || lower.contains("فطور") || lower.contains("إفطار") || lower.contains("افطار") ||
            lower.contains("مطعم") || lower.contains("كافيه") || lower.contains("كوفي") ||
            lower.contains("ستاربكس") || lower.contains("دانكن") || lower.contains("ماكدونالدز") ||
            lower.contains("شاورما") || lower.contains("فلافل") || lower.contains("حمص") ||
            lower.contains("فول") || lower.contains("مناقيش") || lower.contains("برجر") ||
            lower.contains("بيتزا") || lower.contains("حلا") || lower.contains("حلويات") ||
            lower.contains("كنافة") || lower.contains("بوظة") || lower.contains("سناك") ||
            lower.contains("دليفري") || lower.contains("طلبات") || lower.contains("جاهز") ||
            lower.contains("مرسول") || lower.contains("هنقرستيشن") || lower.contains("توصيل أكل") ||
            wordTokens.contains("بن") || wordTokens.contains("كولا") -> ExpenseCategory.DINING

            // Groceries
            lower.contains("سوبرماركت") || lower.contains("سوبر ماركت") || lower.contains("ماركت") ||
            lower.contains("هايبر") || lower.contains("كارفور") || lower.contains("برافو") ||
            lower.contains("بنده") || lower.contains("العثيم") || lower.contains("التميمي") ||
            lower.contains("بقالة") || lower.contains("بقاله") || lower.contains("تموينات") ||
            lower.contains("دكان") || lower.contains("خضار") || lower.contains("فواكه") ||
            lower.contains("بندورة") || lower.contains("طماطم") || lower.contains("بطاطا") ||
            lower.contains("حليب") || lower.contains("لبن") || lower.contains("زبادي") ||
            lower.contains("بيض") || lower.contains("جبنة") || lower.contains("جبنه") ||
            lower.contains("خبز") || lower.contains("عيش") || lower.contains("تفاح") ||
            lower.contains("لحمة") || lower.contains("لحمه") || lower.contains("دجاج") ||
            lower.contains("فراخ") || lower.contains("سمك") || lower.contains("مكرونة") ||
            lower.contains("منظفات") || lower.contains("بامبرز") || wordTokens.contains("رز") -> ExpenseCategory.GROCERIES

            // Bills
            lower.contains("فاتورة") || lower.contains("فاتوره") || lower.contains("كهرباء") || lower.contains("كهربا") ||
            lower.contains("مياه") || lower.contains("إنترنت") || lower.contains("انترنت") ||
            lower.contains("واي فاي") || lower.contains("فايبر") || lower.contains("راوتر") ||
            lower.contains("رصيد") || lower.contains("شحن") || lower.contains("باقة") ||
            lower.contains("إيجار") || lower.contains("ايجار") || lower.contains("قسط") ||
            lower.contains("أقساط") || lower.contains("اشتراك") || lower.contains("نتفلكس") ||
            lower.contains("سبوتيفاي") || lower.contains("بلدية") || wordTokens.contains("نت") -> ExpenseCategory.BILLS

            // Health
            lower.contains("صيدلية") || lower.contains("صيدليه") || lower.contains("دواء") ||
            lower.contains("علاج") || lower.contains("مسكن") || lower.contains("مضاد") ||
            lower.contains("فيتامينات") || lower.contains("دكتور") || lower.contains("طبيب") ||
            lower.contains("مستشفى") || lower.contains("مستوصف") || lower.contains("عيادة") ||
            lower.contains("عياده") || lower.contains("تحليل") || lower.contains("أسنان") ||
            lower.contains("نظارة") || lower.contains("كشفية") || lower.contains("النهدي") ||
            wordTokens.contains("دوا") -> ExpenseCategory.HEALTH

            else -> ExpenseCategory.GENERAL
        }
    }

    private fun detectPayer(text: String): Payer {
        // Pattern 0: "دفع عني [الاسم]" / "سدد عني [الاسم]" / "دفعها لي [الاسم]"
        val paidForMeRegex = Regex("""(?:دفع\s+عني|سدد\s+عني|دفعها\s+لي|سددها\s+لي)\s+([^\s,]+)""")
        paidForMeRegex.find(text)?.let {
            val name = it.groupValues[1].trim()
            if (name != "أنا") {
                return Payer(id = name, name = name, isCurrentUser = false)
            }
        }

        // Pattern 1: "على حساب [الاسم]"
        val onAccountRegex = Regex("""على\s+حساب\s+([^\s,]+)""")
        onAccountRegex.find(text)?.let {
            val name = it.groupValues[1].trim()
            if (name != "أنا" && name != "حسابي") {
                return Payer(id = name, name = name, isCurrentUser = false)
            }
        }

        // Pattern 2: "دفعها [الاسم]" / "دفعه [الاسم]" / "دفع [الاسم]" / "سددها [الاسم]"
        val paidByRegex = Regex("""(?:دفعها|دفعه|دفع|سددها|سدد)\s+([^\s,]+)""")
        paidByRegex.find(text)?.let {
            val name = it.groupValues[1].trim()
            if (name != "أنا" && !name.startsWith("ت") && name != "عني" && name != "لي") { // avoid "دفعت"
                return Payer(id = name, name = name, isCurrentUser = false)
            }
        }

        return Payer(id = "self", name = "أنا", isCurrentUser = true)
    }

    private fun detectSplit(
        text: String,
        totalAmount: Double,
        currency: String,
        currentPayer: Payer,
        ts: Long,
        seq: Long
    ): Pair<ExpenseSplit?, Double?> {
        // Pattern A: "سددت عن [الاسم]" / "دفعت عن [الاسم]" (payer is self, beneficiary is other)
        val paidOnBehalfRegex = Regex("""(?:دفعت\s+عن|سددت\s+عن)\s+([^\s,]+)""")
        val onBehalfMatch = paidOnBehalfRegex.find(text)
        if (onBehalfMatch != null) {
            val beneficiary = onBehalfMatch.groupValues[1].trim()
            val party = Payer(id = beneficiary, name = beneficiary, isCurrentUser = false)
            val participants = listOf(party)
            val note = "سددت نيابة عن $beneficiary"
            val alloc = Allocation(
                id = "alloc_${ts}_${seq}_$beneficiary",
                party = party,
                amount = totalAmount,
                note = note
            )
            return Pair(
                ExpenseSplit(
                    totalAmount = totalAmount,
                    payer = currentPayer,
                    participants = participants,
                    amountPerPerson = totalAmount,
                    note = note,
                    allocations = listOf(alloc)
                ),
                0.0 // User paid on behalf of someone else; user's own share is 0
            )
        }

        // Pattern B: "دفع عني [الاسم]" / "سدد عني [الاسم]"
        val paidForMeRegex = Regex("""(?:دفع\s+عني|سدد\s+عني)\s+([^\s,]+)""")
        val forMeMatch = paidForMeRegex.find(text)
        if (forMeMatch != null) {
            val payerName = forMeMatch.groupValues[1].trim()
            val selfParty = Payer(id = "self", name = "أنا", isCurrentUser = true)
            val participants = listOf(selfParty)
            val note = "دفع $payerName عني"
            val alloc = Allocation(
                id = "alloc_${ts}_${seq}_self",
                party = selfParty,
                amount = totalAmount,
                note = note
            )
            return Pair(
                ExpenseSplit(
                    totalAmount = totalAmount,
                    payer = currentPayer,
                    participants = participants,
                    amountPerPerson = totalAmount,
                    note = note,
                    allocations = listOf(alloc)
                ),
                totalAmount // User owes payer the full amount
            )
        }

        // Pattern C: "بيني وبين [الاسم]"
        val betweenRegex = Regex("""بيني\s+وبين\s+([^\s,]+)""")
        val match = betweenRegex.find(text)
        if (match != null) {
            val otherPerson = match.groupValues[1].trim()
            val otherParty = Payer(otherPerson, otherPerson, false)
            val participants = listOf(
                Payer("self", "أنا", true),
                otherParty
            )
            val splitResult = Money.distributeSplitEvenly(totalAmount, currency, 2)
            val note = "قسمة بيني وبين $otherPerson"
            val alloc = Allocation(
                id = "alloc_${ts}_${seq}_$otherPerson",
                party = otherParty,
                amount = splitResult.sharePerOther,
                note = note
            )
            return Pair(
                ExpenseSplit(
                    totalAmount = totalAmount,
                    payer = currentPayer,
                    participants = participants,
                    amountPerPerson = splitResult.sharePerOther,
                    note = note,
                    allocations = listOf(alloc)
                ),
                splitResult.myShare
            )
        }

        if (text.contains("قسمة علينا") || text.contains("النص بالنص")) {
            val otherParty = Payer("other", "الشريك", false)
            val participants = listOf(
                Payer("self", "أنا", true),
                otherParty
            )
            val splitResult = Money.distributeSplitEvenly(totalAmount, currency, 2)
            val note = "قسمة بالنصف"
            val alloc = Allocation(
                id = "alloc_${ts}_${seq}_partner",
                party = otherParty,
                amount = splitResult.sharePerOther,
                note = note
            )
            return Pair(
                ExpenseSplit(
                    totalAmount = totalAmount,
                    payer = currentPayer,
                    participants = participants,
                    amountPerPerson = splitResult.sharePerOther,
                    note = note,
                    allocations = listOf(alloc)
                ),
                splitResult.myShare
            )
        }

        return Pair(null, null)
    }

    private fun extractTitle(spokenText: String, category: ExpenseCategory): String {
        val trimmed = spokenText.trim()

        // 1. Check known specific multi-word merchant / item patterns first (helper list)
        val knownPhrases = listOf(
            "تصليح كوشوك السيارة", "سوبرماركت برافو", "صيدلية النهدي", "كارفور", "برافو",
            "غسيل السيارة", "تغيير زيت", "شحن رصيد", "توصيل طلبات", "كارت باص",
            "نص كيلو جبنة", "ربع كيلو بن", "قهوة وحلا", "إيجار البيت", "ايجار البيت",
            "فاتورة الكهرباء", "فاتورة المياه", "فاتورة الإنترنت", "دواء من الصيدلية", "السوبرماركت", "سوبرماركت"
        )
        for (phrase in knownPhrases) {
            if (trimmed.contains(phrase)) {
                return phrase
            }
        }

        // 2. Dynamically derive from remaining words after removing amounts, currency, prepositions, payment triggers
        var text = ArabicNumberNormalizer.convertIndicDigitsToAscii(trimmed)

        // Remove numbers and digits
        text = text.replace(Regex("""[0-9]+(?:\.[0-9]+)?"""), " ")

        val currencies = currencyTokens + setOf("₪", "$")
        val paymentTriggers = setOf(
            "دفعت", "دفع", "دفعه", "دفعها", "اشتريت", "شريت", "سددت", "سدد", "سددها",
            "حاسبت", "جبت", "اخذت", "أخذت", "طلبت", "عبيت", "فولت", "شربت", "اكلت", "أكلت", "ركبت", "صرفت",
            "حساب", "بيني", "وبين", "قسمة", "علينا", "النص", "بالنص", "لكل", "واحد",
            "نصيبي", "حصتي", "والباقي", "الباقي"
        )
        val prepositions = setOf("في", "من", "عن", "على", "إلى", "الي", "لي", "إلي", "مع", "ب", "و", "ل")

        // Token-based filtering: perfectly handles Arabic Unicode characters
        val tokens = text.replace(Regex("""[«»"'\.,:;!؟،]"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.isNotBlank() }

        val cleanTokens = tokens.filter { token ->
            val clean = token.removePrefix("ب").removePrefix("و").removePrefix("ل")
            !currencies.contains(token) &&
            !currencies.contains(clean) &&
            !paymentTriggers.contains(token) &&
            !prepositions.contains(token) &&
            !numberWordTokens.contains(token) &&
            !numberWordTokens.contains(clean) &&
            ArabicNumberNormalizer.parseDualCurrencyAmount(token) == null
        }

        val cleanCandidate = cleanTokens.joinToString(" ").trim()

        if (cleanCandidate.isNotBlank() && cleanCandidate.length >= 2) {
            return cleanCandidate
        }

        // 3. Category Fallback Default
        return when (category) {
            ExpenseCategory.GROCERIES -> "سوبرماركت"
            ExpenseCategory.DINING -> "مطعم ومقهى"
            ExpenseCategory.TRANSPORT -> "بنزين"
            ExpenseCategory.BILLS -> "فواتير والتزامات"
            ExpenseCategory.HEALTH -> "صحة وعلاج"
            ExpenseCategory.GENERAL -> "مصروف عام"
        }
    }
}
