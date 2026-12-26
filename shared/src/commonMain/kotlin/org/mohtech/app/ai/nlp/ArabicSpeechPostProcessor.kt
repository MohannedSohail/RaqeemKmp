package org.mohtech.app.ai.nlp

import kotlin.math.abs
import kotlin.math.min

/**
 * ArabicSpeechPostProcessor:
 * 100% offline post-processing pipeline for raw Whisper Arabic transcription output.
 * Eliminates common ggml-tiny hallucinations, strips diacritics/noise tokens,
 * and corrects phonetic/spelling variants for currencies, numbers, and common expense terms
 * via exact phrase corrections and guarded Levenshtein fuzzy phonetic matching
 * before passing text to [LocalDialectExpenseParser].
 */
object ArabicSpeechPostProcessor {

    private val BRACKETED_ARTIFACT_REGEX = Regex("""\[[^\]]*\]|\([^)]*\)""")
    private val DIACRITICS_AND_TATWEEL_REGEX = Regex("""[\u064B-\u065F\u0670\u0640]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private val HALLUCINATION_PHRASES = listOf(
        "اشتركوا في القناة",
        "اشترك في القناة",
        "لا تنسوا الاشتراك",
        "شكراً للمشاهدة",
        "شكرا للمشاهدة",
        "ترجمة نانسي",
        "Subtitle",
        "BLANK_AUDIO"
    )

    private fun wordRegex(pattern: String): Regex =
        Regex("""(?<!\p{L})([وبفك]?)(?:$pattern)(?!\p{L})""")

    private val MONETARY_SHEKEL_VARIANT_REGEX = Regex(
        """((?<!\p{L})(?:[0-9٠-٩]+(?:[.,][0-9٠-٩]+)?|[وب]?(?:واحد|اثنين|اتنين|تنين|ثلاثة|تلاتة|أربعة|اربعة|خمسة|ستة|سبعة|ثمانية|تمانية|تسعة|عشرة|عشرين|ثلاثين|تلاتين|أربعين|اربعين|خمسين|ستين|سبعين|ثمانين|تمانين|تسعين|مية|ميتين|ثلاثمية|تلاتمية|أربعمية|اربعمية|خمسمية|ستمية|سبعمية|ثمانمية|تمانمية|تسعمية|ألف|الف|ألفين|الفين|آلاف|الاف|نص|نصف|ربع|احدعش|حدعش|حداعش|حداشر|اتناعش|اتناشر|تلطعش|تلاتاشر|اربعتعش|اربعتاشر|خمستعش|خمستاشر|ستعش|ستاشر|سبعتعش|سبعتاشر|تمنتعش|تمنتاشر|تسعتعش|تسعتاشر)))\s+(?:شيك|شكل|شاكل|شاكة|شاكه|اشكل|اكل|أكل|كل|يكل|يكلة|يكله|شيكلة)(?!\p{L})"""
    )

    private val PHRASE_CORRECTIONS: List<Pair<Regex, String>> = listOf(
        // FastConformer Arabic CTC number-word & prefix cleanups (run before currency regex)
        wordRegex("خمسمسين|خمسينين|خمسون") to "$1خمسين",
        wordRegex("ثلاثلاثون|ثلاثون|تلاتون") to "$1ثلاثين",
        wordRegex("اربعون|أربعون") to "$1أربعين",
        wordRegex("عشرون") to "$1عشرين",
        wordRegex("ستون") to "$1ستين",
        wordRegex("سبعون") to "$1سبعين",
        wordRegex("ثمانون|تمانون") to "$1ثمانين",
        wordRegex("تسعون") to "$1تسعين",
        wordRegex("مائة|مئة|مئه|ميه") to "$1مية",
        wordRegex("مئتان|مائتان|مئتين|مائتين") to "$1ميتين",
        Regex("""(?<!\p{L})بئتان(?!\p{L})""") to "بميتين",
        Regex("""(?<!\p{L})([وب]?)(?:ثلاث|تلات)\s+مية(?!\p{L})""") to "$1ثلاثمية",
        Regex("""(?<!\p{L})([وب]?)(?:أربع|اربع)\s+مية(?!\p{L})""") to "$1أربعمية",
        Regex("""(?<!\p{L})([وب]?)خمس\s+مية(?!\p{L})""") to "$1خمسمية",
        Regex("""(?<!\p{L})([وب]?)ست\s+مية(?!\p{L})""") to "$1ستمية",
        Regex("""(?<!\p{L})([وب]?)سبع\s+مية(?!\p{L})""") to "$1سبعمية",
        Regex("""(?<!\p{L})([وب]?)(?:ثمان|تمان)\s+مية(?!\p{L})""") to "$1ثمانمية",
        Regex("""(?<!\p{L})([وب]?)تسع\s+مية(?!\p{L})""") to "$1تسعمية",
        Regex("""(?<!\p{L})وع\s+(?=[0-9٠-٩]|واحد|اثنين|اتنين|ثلاثة|أربعة|خمسة|ستة|سبعة|ثمانية|تسعة|عشرة|عشرين|ثلاثين|أربعين|خمسين|ستين|سبعين|ثمانين|تسعين|مية|ميتين|ألف)""") to "و ",
        Regex("""(?<!\p{L})اب\s+(?=[0-9٠-٩]|واحد|اثنين|اتنين|ثلاثة|أربعة|خمسة|ستة|سبعة|ثمانية|تسعة|عشرة|عشرين|ثلاثين|أربعين|خمسين|ستين|سبعين|ثمانين|تسعين|مية|ميتين|ألف)""") to "ب ",

        // Currencies (exact and monetary-context Levantine variants)
        MONETARY_SHEKEL_VARIANT_REGEX to "$1 شيكل",
        wordRegex("شيقل|شقل|شيكيل|شيكال|شيكول|شاكل|شاكيل|شاكال|شايكل|اشكل") to "$1شيكل",
        wordRegex("ريال|ريالاً") to "$1ريال",
        wordRegex("دولاراً") to "$1دولار",
        wordRegex("جنيه|جنيهاً") to "$1جنيه",
        wordRegex("ديناراً") to "$1دينار",
        wordRegex("بريزه") to "$1بريزة",

        // Common expense items & categories
        wordRegex("بانزين|بينزين|بنزن|بنجين") to "$1بنزين",
        wordRegex("قهوه|أهوة|اهوة") to "$1قهوة",
        wordRegex("سوبر ماركت|سوبرماركيت|سبورماركت") to "$1سوبرماركت",
        wordRegex("بقاله") to "$1بقالة",
        wordRegex("صيدليه|سيدلية|سيدليه") to "$1صيدلية",
        wordRegex("شاورمة") to "$1شاورما",
        wordRegex("تكسي|تاكسي") to "$1تكسي",
        wordRegex("اوبر") to "$1أوبر",
        wordRegex("كهربا") to "$1كهرباء",
        wordRegex("انترنت") to "$1إنترنت",
        Regex("""(?<!\p{L})نت(?!\p{L})""") to "إنترنت",
        wordRegex("عشا") to "$1عشاء",
        wordRegex("غدا") to "$1غداء",

        // Number & split phrasing normalization
        wordRegex("مائة|مئة|مئه|ميه") to "$1مية",
        wordRegex("الف|ألف") to "$1ألف",
        wordRegex("عشره") to "$1عشرة",
        wordRegex("خمسه") to "$1خمسة",
        Regex("""بيني\s+و\s+بين""") to "بيني وبين",
        Regex("""النص\s+ب\s*النص""") to "النص بالنص"
    )

    val FUZZY_DOMAIN_VOCABULARY: Set<String> = linkedSetOf(
        // Currencies & Levantine coins
        "شيكل", "شواكل", "شيكلين", "ريال", "ريالات", "جنيه", "جنيهات", "دولار", "دينار", "ليرة", "بريزة",
        // Categories & Items (note: "تكسي" is canonical; do not add "تاكسي" separately)
        "بنزين", "سولار", "ديزل", "تكسي", "أوبر", "مواصلات",
        "قهوة", "كابتشينو", "شاورما", "فلافل", "مطعم", "كافيه", "فطور", "غداء", "عشاء",
        "سوبرماركت", "بقالة", "تموينات", "خضار", "فواكه", "بندورة", "حليب", "خبز",
        "كهرباء", "مياه", "إنترنت", "فاتورة", "إيجار", "رصيد",
        "صيدلية", "دواء", "دكتور", "مستشفى",
        // Numbers & Triggers
        "خمسة", "عشرة", "عشرين", "ثلاثين", "أربعين", "خمسين", "ستين", "سبعين", "ثمانين", "تسعين",
        "مية", "ميتين", "خمسمية", "ألف", "ألفين",
        "دفعت", "سددت", "اشتريت", "حاسبت"
    )

    private val VOCAB_WITH_KEYS: List<Pair<String, String>> =
        FUZZY_DOMAIN_VOCABULARY.map { it to phoneticNormalize(it) }

    private val VERB_TRIGGERS: Set<String> = setOf("دفعت", "سددت", "اشتريت", "حاسبت")
    private val PROCLITICS: Set<Char> = setOf('ب', 'و', 'ف', 'ك', 'ل')
    private val RESTRICTED_VERB_PROCLITICS: Set<String> = setOf("ل", "ب")

    private val ONE_WORD_NAME_TRIGGERS: Set<String> = setOf(
        "بين", "دفع", "دفعها", "دفعه", "سدد", "سددها", "سدده"
    )
    private val TWO_WORD_NAME_TRIGGERS: Set<String> = setOf(
        "بيني وبين", "على حساب", "دفعت عن", "سددت عن",
        "دفع عني", "سدد عني", "دفعها لي", "سددها لي"
    )

    private val PROTECTED_WORDS: Set<String> = setOf(
        "إلي", "إلى", "الي", "لي", "نصيبي", "حصتي", "الباقي",
        "مرة", "مره", "عني", "علي", "على", "مع", "من", "عن",
        "شكل", "مياه",
        "بيني", "وبين", "حساب"
    ) + ONE_WORD_NAME_TRIGGERS
    private val PROTECTED_PHONETIC_KEYS: Set<String> =
        PROTECTED_WORDS.map { phoneticNormalize(it) }.toSet()

    private data class FuzzyCandidateMatch(
        val candidate: String,
        val distance: Int
    )

    fun phoneticNormalize(token: String): String {
        if (token.isEmpty()) return ""
        val sb = StringBuilder(token.length)
        for (ch in token) {
            when (ch) {
                in '\u064B'..'\u065F', '\u0670', '\u0640' -> {
                    // Strip Arabic diacritics and tatweel
                }
                'أ', 'إ', 'آ', 'ٱ' -> sb.append('ا')
                'ة' -> sb.append('ه')
                'ى' -> sb.append('ي')
                'ؤ' -> sb.append('و')
                'ئ' -> sb.append('ي')
                'ء' -> {
                    // Strip standalone hamza
                }
                'ط' -> sb.append('ت')
                'ص' -> sb.append('س')
                'ض' -> sb.append('د')
                'ث' -> sb.append('س')
                'ذ' -> sb.append('ز')
                'ظ' -> sb.append('ز')
                'ق' -> sb.append('ك')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun clean(rawText: String): String {
        if (rawText.isBlank()) return ""

        var text = rawText
            .replace(BRACKETED_ARTIFACT_REGEX, " ")
            .replace(DIACRITICS_AND_TATWEEL_REGEX, "")

        for (hallucination in HALLUCINATION_PHRASES) {
            text = text.replace(hallucination, " ", ignoreCase = true)
        }

        // Normalize Arabic-Indic punctuation and stray leading/trailing punctuation
        text = text
            .replace('،', ' ')
            .replace('؛', ' ')
            .replace('؟', ' ')
            .replace('.', ' ')

        for ((pattern, replacement) in PHRASE_CORRECTIONS) {
            text = text.replace(pattern, replacement)
        }

        val normalizedSpacing = text.replace(MULTI_SPACE_REGEX, " ").trim()
        if (normalizedSpacing.isEmpty()) return ""

        val tokens = normalizedSpacing.split(MULTI_SPACE_REGEX)
        val fuzzyCleaned = applyFuzzyPhoneticMatching(tokens)
        return fuzzyCleaned.joinToString(" ").trim()
    }

    private fun applyFuzzyPhoneticMatching(tokens: List<String>): List<String> {
        val output = tokens.toMutableList()
        var inNameList = false

        for (i in output.indices) {
            val token = output[i]
            val prev1 = if (i >= 1) output[i - 1] else ""
            val prev2 = if (i >= 2) "${output[i - 2]} ${output[i - 1]}" else ""

            val triggeredDirectly = prev2 in TWO_WORD_NAME_TRIGGERS || prev1 in ONE_WORD_NAME_TRIGGERS
            if (triggeredDirectly) {
                inNameList = !containsDigit(token)
                continue
            }

            if (inNameList) {
                if (token == "و") {
                    continue
                }
                if (prev1 == "و" && !containsDigit(token)) {
                    continue
                }
                if (token.startsWith("و") && token.length > 1 && !containsDigit(token)) {
                    continue
                }
                inNameList = false
            }

            output[i] = fuzzyMatchToken(token)
        }

        return output
    }

    private fun fuzzyMatchToken(token: String): String {
        if (token.length < 3 || containsDigit(token)) return token
        if (isProtectedToken(token)) return token
        if (token in FUZZY_DOMAIN_VOCABULARY) return token

        val hasProclitic = token.length >= 4 && token[0] in PROCLITICS
        if (hasProclitic) {
            val prefix = token.substring(0, 1)
            val core = token.substring(1)
            if (isProtectedToken(core)) return token
            if (core in FUZZY_DOMAIN_VOCABULARY) {
                if (prefix in RESTRICTED_VERB_PROCLITICS && core in VERB_TRIGGERS) {
                    return token
                }
                return token
            }
        }

        val fullMatch = findBestCandidate(core = token, prefix = "")
        val strippedMatch = if (hasProclitic) {
            val prefix = token.substring(0, 1)
            val core = token.substring(1)
            findBestCandidate(core = core, prefix = prefix)?.let { prefix to it }
        } else {
            null
        }

        return when {
            fullMatch != null && strippedMatch != null -> {
                val (prefix, match) = strippedMatch
                if (match.distance < fullMatch.distance) {
                    prefix + match.candidate
                } else {
                    fullMatch.candidate
                }
            }
            strippedMatch != null -> strippedMatch.first + strippedMatch.second.candidate
            fullMatch != null -> fullMatch.candidate
            else -> token
        }
    }

    private fun findBestCandidate(core: String, prefix: String): FuzzyCandidateMatch? {
        if (core.length < 3 || isProtectedToken(core)) return null

        val maxDist = when {
            core.length == 3 -> 0
            core.length in 4..5 -> 1
            else -> 2
        }

        val coreKey = phoneticNormalize(core)
        if (coreKey.length < 2) return null

        var bestCandidate: String? = null
        var bestDist = Int.MAX_VALUE
        var isTie = false

        for ((candidate, candidateKey) in VOCAB_WITH_KEYS) {
            if (candidate in VERB_TRIGGERS) {
                if (prefix in RESTRICTED_VERB_PROCLITICS) continue
                if (prefix.isEmpty() && core.length >= 4 && (core[0] == 'ل' || core[0] == 'ب') &&
                    phoneticNormalize(core.substring(1)) == candidateKey
                ) {
                    continue
                }
            }

            if (abs(coreKey.length - candidateKey.length) > 2) continue

            val dist = levenshteinDistance(coreKey, candidateKey)
            if (dist <= maxDist) {
                if (dist < bestDist) {
                    bestDist = dist
                    bestCandidate = candidate
                    isTie = false
                } else if (dist == bestDist && candidate != bestCandidate) {
                    isTie = true
                }
            }
        }

        return if (!isTie && bestCandidate != null) {
            FuzzyCandidateMatch(candidate = bestCandidate, distance = bestDist)
        } else {
            null
        }
    }

    private fun isProtectedToken(token: String): Boolean {
        if (token in PROTECTED_WORDS) return true
        return phoneticNormalize(token) in PROTECTED_PHONETIC_KEYS
    }

    private fun containsDigit(token: String): Boolean =
        token.any { it in '0'..'9' || it in '٠'..'٩' }

    private fun levenshteinDistance(s1: String, s2: String): Int {
        val m = s1.length
        val n = s2.length
        val dp = Array(m + 1) { IntArray(n + 1) }

        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j

        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (s1[i - 1] == s2[j - 1]) 0 else 1
                dp[i][j] = min(
                    dp[i - 1][j] + 1,
                    min(dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
                )
            }
        }
        return dp[m][n]
    }

    /**
     * Recycles known contact names from ReceivablesLedger / recent expenses to snap
     * slightly misspelled ASR party names (e.g. after "على " or "ل") to exact contacts.
     */
    fun correctKnownContactNames(text: String, knownNames: Collection<String>): String {
        if (text.isBlank() || knownNames.isEmpty()) return text
        val cleanNames = knownNames.map { it.trim() }.filter { it.length >= 3 && it !in PROTECTED_WORDS }.distinct()
        if (cleanNames.isEmpty()) return text

        val nameByKey = cleanNames.map { it to phoneticNormalize(it) }
        val tokens = text.split(MULTI_SPACE_REGEX).toMutableList()
        for (i in 1 until tokens.size) {
            val prev = tokens[i - 1]
            val current = tokens[i]
            val isAfterAla = prev == "على" || prev == "بين" || prev == "وبين" || prev == "حساب"
            val isLamPrefixed = current.startsWith("ل") && current.length >= 4 && !current.startsWith("لل")
            val candidateRaw = if (isLamPrefixed) current.substring(1) else current
            if (!isAfterAla && !isLamPrefixed) continue
            if (candidateRaw in cleanNames || isProtectedToken(candidateRaw) || containsDigit(candidateRaw)) continue

            val key = phoneticNormalize(candidateRaw)
            if (key.length < 3) continue
            var bestMatch: String? = null
            var bestDist = Int.MAX_VALUE
            var isTie = false
            for ((name, nameKey) in nameByKey) {
                if (abs(key.length - nameKey.length) > 1) continue
                val d = levenshteinDistance(key, nameKey)
                if (d <= 1) {
                    if (d < bestDist) {
                        bestDist = d
                        bestMatch = name
                        isTie = false
                    } else if (d == bestDist && name != bestMatch) {
                        isTie = true
                    }
                }
            }
            if (!isTie && bestMatch != null) {
                tokens[i] = if (isLamPrefixed) "ل$bestMatch" else bestMatch
            }
        }
        return tokens.joinToString(" ")
    }
}

