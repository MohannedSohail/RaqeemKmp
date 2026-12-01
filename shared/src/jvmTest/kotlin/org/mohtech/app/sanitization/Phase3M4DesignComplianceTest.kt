package org.mohtech.app.sanitization

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Phase3M4DesignComplianceTest:
 * Static compliance tests enforcing Phase 3 R5 & R6 invariants across all UI/theme sources.
 */
class Phase3M4DesignComplianceTest {

    private fun commonMainSources(): Map<String, String> =
        ProjectSourceInspector.getSourceFileContents()
            .filterKeys { it.startsWith("shared/src/commonMain/") }

    private fun uiSourceFiles(): Map<String, String> =
        commonMainSources().filterKeys { path ->
            path.contains("/core/ui/") || path.contains("/feature/")
        }

    @Test
    fun testRaqeemColorsDefinesAllR6TokensAndHairlineBorder() {
        val colorKt = commonMainSources().entries
            .firstOrNull { it.key.endsWith("/core/theme/Color.kt") }
            ?.value ?: error("Color.kt not found")

        val requiredTokens = listOf(
            "0xFF0E131F",
            "0xFF182032",
            "0xFF00C48C",
            "0xFF22D3EE",
            "0xFFFF5C5C",
            "AmberWarning",
            "val HairlineBorder = Color.White.copy(alpha = 0.08f)"
        )
        for (token in requiredTokens) {
            assertTrue(
                colorKt.contains(token),
                "Color.kt missing required R6 design token: $token"
            )
        }
    }

    @Test
    fun testZeroHexColorLiteralsOutsideColorKtInUiFiles() {
        val violations = mutableListOf<String>()
        for ((path, content) in uiSourceFiles()) {
            if (content.contains("Color(0x")) {
                violations.add(path)
            }
        }
        assertTrue(
            violations.isEmpty(),
            "Found hardcoded Color(0x...) literals outside core/theme/Color.kt: $violations"
        )
    }

    @Test
    fun testZeroRawColorWhiteAndInlineWhiteAlphaBordersInUiFiles() {
        val rawWhiteRegex = Regex("""\bColor\.White\b(?!\.copy)""")
        val inlineBorderRegex = Regex("""Color\.White\.copy\(""")
        val violations = mutableListOf<String>()

        for ((path, content) in uiSourceFiles()) {
            if (rawWhiteRegex.containsMatchIn(content)) {
                violations.add("[$path] contains raw Color.White")
            }
            if (inlineBorderRegex.containsMatchIn(content)) {
                violations.add("[$path] contains inline Color.White.copy(...) instead of RaqeemColors.HairlineBorder")
            }
        }

        assertTrue(
            violations.isEmpty(),
            "Found non-token Color.White usages in UI files:\n" + violations.joinToString("\n")
        )
    }

    @Test
    fun testAll15TypographySlotsInheritCairoFont() {
        val typographyKt = commonMainSources().entries
            .firstOrNull { it.key.endsWith("/core/theme/Typography.kt") }
            ?.value ?: error("Typography.kt not found")

        val all15Slots = listOf(
            "displayLarge", "displayMedium", "displaySmall",
            "headlineLarge", "headlineMedium", "headlineSmall",
            "titleLarge", "titleMedium", "titleSmall",
            "bodyLarge", "bodyMedium", "bodySmall",
            "labelLarge", "labelMedium", "labelSmall"
        )
        for (slot in all15Slots) {
            assertTrue(
                typographyKt.contains("$slot = TextStyle("),
                "Typography.kt missing M3 slot: $slot"
            )
        }
        val cairoCount = Regex("""fontFamily\s*=\s*cairoFont""").findAll(typographyKt).count()
        assertTrue(
            cairoCount >= 15,
            "Expected all 15 Typography slots to use fontFamily = cairoFont, found $cairoCount"
        )
    }

    @Test
    fun testBasicTextFieldSitesMergeLocalTextStyleForCairoFont() {
        val allCommon = commonMainSources()
        val basicTextFieldFiles = allCommon.filterValues { it.contains("BasicTextField(") }
        assertTrue(basicTextFieldFiles.isNotEmpty(), "Expected BasicTextField call sites to inspect")

        for ((path, content) in basicTextFieldFiles) {
            assertTrue(
                content.contains("LocalTextStyle.current.merge("),
                "[$path] uses BasicTextField without LocalTextStyle.current.merge(...) to preserve Cairo fontFamily"
            )
        }
    }

    @Test
    fun testRollingNumberTickerCompliance() {
        val tickerKt = commonMainSources().entries
            .firstOrNull { it.key.endsWith("/core/ui/RollingNumberTicker.kt") }
            ?.value ?: error("RollingNumberTicker.kt not found")

        assertTrue(tickerKt.contains("LayoutDirection.Ltr"), "RollingNumberTicker must render digits LTR")
        assertTrue(tickerKt.contains("clipToBounds()"), "RollingNumberTicker must clip sliding digit slots")
        assertTrue(tickerKt.contains("FastOutSlowInEasing"), "RollingNumberTicker must use FastOutSlowInEasing")
        assertTrue(tickerKt.contains("LocalTextStyle.current"), "RollingNumberTicker must merge LocalTextStyle")
        assertTrue(tickerKt.contains("formatTickerAmount") || tickerKt.contains("formatCurrencyAmount"))
        assertFalse(tickerKt.contains(".toInt()"), "RollingNumberTicker must not use Double.toInt()")
    }

    @Test
    fun testVoiceRecordButtonHydraulicAndDrawPhaseCompliance() {
        val buttonKt = commonMainSources().entries
            .firstOrNull { it.key.endsWith("/feature/dashboard/ui/VoiceRecordButton.kt") }
            ?.value ?: error("VoiceRecordButton.kt not found")

        assertTrue(buttonKt.contains(".size(64.dp)"), "Core mic button must stay fixed at 64.dp")
        assertFalse(buttonKt.contains("64.dp *"), "Mic button must never mutate layout size during animation")
        assertTrue(buttonKt.contains("graphicsLayer"), "Mic button must scale in Draw Phase via graphicsLayer")
        assertTrue(buttonKt.contains("collectIsPressedAsState()"), "Mic button must observe press compression state")
        assertTrue(buttonKt.contains("drawBehind"), "Mic button rings must draw in Draw Phase via drawBehind")
        assertTrue(buttonKt.contains("if (isRecording)"), "MicGlyph must differentiate active recording state")
        assertTrue(buttonKt.contains("RaqeemColors.HairlineBorder"), "Mic button must use HairlineBorder")
        assertTrue(buttonKt.contains("Role.Button"), "Mic button must declare Role.Button semantics")
    }

    @Test
    fun testWeeklySpendingChartDragOnlyCompliance() {
        val chartKt = commonMainSources().entries
            .firstOrNull { it.key.endsWith("/feature/dashboard/ui/WeeklySpendingChart.kt") }
            ?.value ?: error("WeeklySpendingChart.kt not found")

        assertTrue(chartKt.contains("mutableStateOf<Int?>(null)"), "draggedIndex must initialize to null")
        assertTrue(chartKt.contains("onDragEnd"), "Chart must reset draggedIndex onDragEnd")
        assertTrue(chartKt.contains("onDragCancel"), "Chart must reset draggedIndex onDragCancel")
        assertFalse(chartKt.contains(".clickable"), "Chart bars must not support tap-to-pin .clickable")
        assertFalse(chartKt.contains("FilterByCategory"), "Chart drag must not filter expenses")
        assertFalse(chartKt.contains("SearchExpenses"), "Chart drag must not mutate search query")
        assertTrue(chartKt.contains("private val ARABIC_DAY_NAMES"), "Day names map must be hoisted top-level")
    }

    @Test
    fun testZeroEmojisAndRtlRootPreserved() {
        val emojiViolations = mutableListOf<String>()
        for ((path, content) in uiSourceFiles()) {
            val hasEmoji = content.codePoints().anyMatch { cp ->
                cp in 0x1F300..0x1FAFF ||
                    cp in 0x1F1E6..0x1F1FF ||
                    cp in 0x2600..0x27BF
            }
            if (hasEmoji) {
                emojiViolations.add(path)
            }
        }
        assertTrue(
            emojiViolations.isEmpty(),
            "Found emojis in UI source files: $emojiViolations"
        )

        val themeKt = commonMainSources().entries
            .firstOrNull { it.key.endsWith("/core/theme/Theme.kt") }
            ?.value ?: error("Theme.kt not found")
        assertTrue(
            themeKt.contains("LocalLayoutDirection provides LayoutDirection.Rtl"),
            "Theme.kt must enforce RTL root layout direction"
        )
    }
}

