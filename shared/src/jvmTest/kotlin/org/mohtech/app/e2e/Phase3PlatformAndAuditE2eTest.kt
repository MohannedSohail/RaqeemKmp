package org.mohtech.app.e2e

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.mohtech.app.ai.nlp.LocalDialectExpenseParser
import org.mohtech.app.ai.whisper.FakeAudioRecorder
import org.mohtech.app.ai.whisper.FakeTranscriber
import org.mohtech.app.ai.whisper.SpeechError
import org.mohtech.app.core.ui.formatCurrencyAmount
import org.mohtech.app.core.ui.formatTickerAmount
import org.mohtech.app.data.accounting.LedgerIntegrityChecker
import org.mohtech.app.data.accounting.ReceivablesLedger
import org.mohtech.app.data.accounting.SplitCalculator
import org.mohtech.app.data.model.Allocation
import org.mohtech.app.data.model.DebtStatus
import org.mohtech.app.data.model.ExpenseBatch
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.data.model.ExpenseRecordType
import org.mohtech.app.data.model.ExpenseSplit
import org.mohtech.app.data.model.Payer
import org.mohtech.app.data.model.ProofType
import org.mohtech.app.data.repository.LocalExpenseRepository
import org.mohtech.app.data.storage.AppPreferences
import org.mohtech.app.data.storage.JvmPlatformExpenseStorage
import org.mohtech.app.feature.dashboard.ExpenseIntent
import org.mohtech.app.feature.dashboard.ExpenseViewModel
import org.mohtech.app.feature.dashboard.ui.mapDragXToDayIndex
import org.mohtech.app.feature.dashboard.ui.shouldShowRawTextSection
import org.mohtech.app.feature.receipts.PlatformReceiptStorage
import org.mohtech.app.feature.reports.XlsxWriter
import org.mohtech.app.sanitization.ProjectSourceInspector
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

/**
 * Isolated in-memory preferences for JVM E2E disk & MVI integration tests.
 */
private class JvmE2ePreferences : AppPreferences {
    private var onboardingDone = true
    private var currency = "₪"
    private var weeklyBudget = 500.0
    private var weekStartDay = 6

    override fun isOnboardingCompleted(): Boolean = onboardingDone
    override fun setOnboardingCompleted(completed: Boolean) { onboardingDone = completed }
    override fun getPreferredCurrency(): String = currency
    override fun setPreferredCurrency(currency: String) { this.currency = currency }
    override fun getWeeklyBudget(): Double = weeklyBudget
    override fun setWeeklyBudget(budget: Double) { weeklyBudget = budget }
    override fun getWeekStartDay(): Int = weekStartDay
    override fun setWeekStartDay(day: Int) { weekStartDay = day }
}

/**
 * Phase3PlatformAndAuditE2eTest:
 * Requirement-driven, opaque-box Tiers 1–4 JVM disk I/O (JT-IO) and static compliance audit (JT-AUDIT) suite.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Phase3PlatformAndAuditE2eTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var originalUserHome: String
    private lateinit var tempRoot: File
    private lateinit var tempHome: File
    private lateinit var tempReceiptSandbox: File
    private val createdExportPaths = mutableListOf<String>()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        originalUserHome = System.getProperty("user.home")
        tempRoot = Files.createTempDirectory("raqeem_e2e_platform_").toFile()
        tempHome = File(tempRoot, "home").apply { mkdirs() }
        tempReceiptSandbox = File(tempRoot, "receipts").apply { mkdirs() }
        System.setProperty("user.home", tempHome.absolutePath)
        PlatformReceiptStorage.testSandboxDirOverride = tempReceiptSandbox
        createdExportPaths.clear()
    }

    @AfterTest
    fun tearDown() {
        try {
            PlatformReceiptStorage.testSandboxDirOverride = null
            System.setProperty("user.home", originalUserHome)
            for (path in createdExportPaths) {
                runCatching { File(path).delete() }
            }
            tempRoot.deleteRecursively()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun repoRoot(): File {
        var current: File? = File(".").canonicalFile
        while (current != null && !File(current, "settings.gradle.kts").exists()) {
            current = current.parentFile
        }
        return current ?: File(".").canonicalFile
    }

    private fun allSourceFiles(): Map<String, String> =
        ProjectSourceInspector.getSourceFileContents()

    private fun sourceText(suffix: String): String =
        allSourceFiles().entries.firstOrNull { it.key.endsWith(suffix) }?.value
            ?: error("Source file not found for suffix: $suffix")

    private fun createTestImageBytes(width: Int, height: Int, format: String): ByteArray {
        val imageType = if (format.equals("png", ignoreCase = true)) {
            BufferedImage.TYPE_INT_ARGB
        } else {
            BufferedImage.TYPE_INT_RGB
        }
        val image = BufferedImage(width, height, imageType)
        // Populate realistic per-pixel gradients & deterministic micro-texture so lossless PNGs
        // reflect real camera/receipt entropy rather than flat RLE-compressed stripes.
        val alpha = 0xFF shl 24
        for (y in 0 until height) {
            val gy = (y * 255) / height.coerceAtLeast(1)
            for (x in 0 until width) {
                val gx = (x * 255) / width.coerceAtLeast(1)
                val grain = ((x * 73856093) xor (y * 19349663)) and 0x1F
                val r = (gx + grain).coerceIn(0, 255)
                val g = (gy + (grain shr 1)).coerceIn(0, 255)
                val b = (((gx + gy) shr 1) + grain).coerceIn(0, 255)
                image.setRGB(x, y, alpha or (r shl 16) or (g shl 8) or b)
            }
        }
        val out = ByteArrayOutputStream()
        ImageIO.write(image, format, out)
        return out.toByteArray()
    }

    private fun assertJpegMagic(bytes: ByteArray) {
        assertTrue(bytes.size >= 4, "JPEG file too small")
        assertEquals(0xFF.toByte(), bytes[0], "Missing JPEG SOI byte 0")
        assertEquals(0xD8.toByte(), bytes[1], "Missing JPEG SOI byte 1")
    }

    private fun extractZipEntries(zipBytes: ByteArray): Map<String, String> {
        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entries[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
            }
        }
        return entries
    }

    private fun stripKotlinComments(source: String): String {
        val noBlock = Regex("""/\*[\s\S]*?\*/""").replace(source, "")
        return Regex("""//[^\n]*""").replace(noBlock, "")
    }

    private fun containsBannedEmojiCodepoint(text: String): Boolean =
        text.codePoints().anyMatch { cp ->
            cp in 0x1F300..0x1FAFF ||
                cp in 0x1F1E6..0x1F1FF ||
                cp in 0x2600..0x27BF ||
                cp == 0xFE0F
        }

    // =========================================================================
    // TIER 1 — Isolated Feature Coverage (JT-IO & JT-AUDIT)
    // =========================================================================

    // ── F2: Editable Voice-Parsed Text (UI Audit) ────────────────────────────

    @Test
    fun t1_f02_01_spokenTextSectionRemainsRenderedWhenClearedDuringEditing() {
        val reviewSheet = sourceText("/feature/dashboard/ui/ExpenseReviewSheet.kt")
        val draftLogic = sourceText("/feature/dashboard/ui/ReviewSheetDraftLogic.kt")

        assertTrue(
            reviewSheet.contains("shouldShowRawTextSection(hasInitialRawText, rawSpokenText, isEditingRawText)"),
            "ExpenseReviewSheet must delegate visibility to shouldShowRawTextSection"
        )
        assertTrue(
            draftLogic.contains("hasInitialRawText || currentRawText.isNotBlank() || isEditing"),
            "shouldShowRawTextSection must remain visible when cleared during editing or when voice-initialized"
        )
    }

    @Test
    fun t1_f02_02_explicitEditDoneToggleBindsToUpdatePendingRawTextWithoutAutoReparse() {
        val reviewSheet = sourceText("/feature/dashboard/ui/ExpenseReviewSheet.kt")
        val mainShell = sourceText("/feature/dashboard/ui/MainShell.kt")

        assertTrue(reviewSheet.contains("\"تعديل\"") && reviewSheet.contains("\"تم\""))
        assertTrue(reviewSheet.contains("isEditingRawText = !isEditingRawText"))
        assertTrue(reviewSheet.contains("onRawTextChange(updated)"))
        assertFalse(
            Regex("""onValueChange\s*=\s*\{[^}]*LocalDialectExpenseParser""").containsMatchIn(reviewSheet),
            "onValueChange must never invoke LocalDialectExpenseParser"
        )
        assertTrue(
            mainShell.contains("ExpenseIntent.UpdatePendingRawText"),
            "MainShell must wire onRawTextChange to UpdatePendingRawText"
        )
    }

    @Test
    fun t1_f02_03_explicitReparseButtonInvokesReparseOnlyOnClick() {
        val reviewSheet = sourceText("/feature/dashboard/ui/ExpenseReviewSheet.kt")
        val mainShell = sourceText("/feature/dashboard/ui/MainShell.kt")

        assertTrue(reviewSheet.contains("\"إعادة التحليل\""))
        assertTrue(reviewSheet.contains("externalReparse(rawSpokenText)") || reviewSheet.contains("onReparseText"))
        assertFalse(
            Regex("""LaunchedEffect\s*\(\s*rawSpokenText\s*\)""").containsMatchIn(reviewSheet),
            "Must never auto-reparse inside LaunchedEffect(rawSpokenText)"
        )
        assertTrue(mainShell.contains("ExpenseIntent.ReparsePendingText"))
    }

    // ── F3: All-Target Receipt Picker, Compression & Sandbox Storage ─────────

    @Test
    fun t1_f03_01_oversizedJpegDownscaledToMax1280BeforeSandboxWrite() = runTest {
        val rawJpeg = createTestImageBytes(width = 2560, height = 1920, format = "jpg")
        val storedPath = PlatformReceiptStorage.compressAndStoreReceiptBytes("rec_01", rawJpeg)
        assertNotNull(storedPath)

        val storedFile = File(storedPath)
        assertTrue(storedFile.exists())
        assertEquals(tempReceiptSandbox.canonicalFile, storedFile.canonicalFile.parentFile)
        assertJpegMagic(storedFile.readBytes())

        val decoded = ImageIO.read(storedFile)
        assertNotNull(decoded)
        assertEquals(1280, decoded.width)
        assertEquals(960, decoded.height)
    }

    @Test
    fun t1_f03_02_pngInputConvertedToCompressedJpegQuality75WithoutTmpLeftover() = runTest {
        val rawPng = createTestImageBytes(width = 2000, height = 1500, format = "png")
        val storedPath = PlatformReceiptStorage.compressAndStoreReceiptBytes("rec_02", rawPng)
        assertNotNull(storedPath)

        val storedFile = File(storedPath)
        assertTrue(storedFile.exists())
        assertJpegMagic(storedFile.readBytes())
        assertTrue(
            storedFile.length() < rawPng.size,
            "Expected compressed JPEG (${storedFile.length()}) < PNG (${rawPng.size})"
        )
        val decoded = ImageIO.read(storedFile)
        assertNotNull(decoded)
        assertTrue(maxOf(decoded.width, decoded.height) <= 1280)
        assertFalse(tempReceiptSandbox.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
    }

    @Test
    fun t1_f03_03_smallReceiptImageIsNotUpscaled() = runTest {
        val smallPng = createTestImageBytes(width = 800, height = 600, format = "png")
        val storedPath = PlatformReceiptStorage.compressAndStoreReceiptBytes("rec_03", smallPng)
        assertNotNull(storedPath)

        assertTrue(PlatformReceiptStorage.receiptExists(storedPath))
        val decoded = ImageIO.read(File(storedPath))
        assertNotNull(decoded)
        assertEquals(800, decoded.width)
        assertEquals(600, decoded.height)
    }

    @Test
    fun t1_f03_04_thumbnailLoaderAndDeletionLifecycle() = runTest {
        val rawPng = createTestImageBytes(width = 1200, height = 900, format = "png")
        val storedPath = PlatformReceiptStorage.compressAndStoreReceiptBytes("rec_04", rawPng)
        assertNotNull(storedPath)

        val thumb = PlatformReceiptStorage.loadReceiptThumbnail(storedPath, maxDimensionPx = 512)
        assertNotNull(thumb)
        assertTrue(maxOf(thumb.width, thumb.height) <= 512)
        assertEquals(512, thumb.width)
        assertEquals(384, thumb.height)

        assertTrue(PlatformReceiptStorage.deleteReceipt(storedPath))
        assertFalse(PlatformReceiptStorage.receiptExists(storedPath))
    }

    @Test
    fun t1_f03_05_allTargetExpectActualAndAndroidFileProviderCompleteness() {
        val androidActual = sourceText("shared/src/androidMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.android.kt")
        val jvmActual = sourceText("shared/src/jvmMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.jvm.kt")
        val iosActual = sourceText("shared/src/iosMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.ios.kt")
        val mainActivity = sourceText("androidApp/src/main/kotlin/org/mohtech/app/MainActivity.kt")

        for (impl in listOf(androidActual, jvmActual, iosActual)) {
            assertTrue(impl.contains("actual object PlatformReceiptStorage"))
            assertFalse(impl.contains("TODO("), "Target implementation must not contain TODO()")
            assertFalse(impl.contains("NotImplementedError"), "Target implementation must not throw NotImplementedError")
        }
        assertTrue(androidActual.contains("BitmapFactory") && androidActual.contains("CompressFormat.JPEG"))
        assertTrue(jvmActual.contains("ImageIO") && jvmActual.contains("BufferedImage"))
        assertTrue(iosActual.contains("UIImageJPEGRepresentation") && iosActual.contains("PHPickerViewController"))

        assertTrue(
            mainActivity.contains("PlatformReceiptStorage.compressAndStoreReceiptBytes"),
            "MainActivity must route picked receipt images through PlatformReceiptStorage compression"
        )

        val filePathsXml = File(repoRoot(), "androidApp/src/main/res/xml/file_paths.xml")
        assertTrue(filePathsXml.exists(), "file_paths.xml must exist")
        val xmlContent = filePathsXml.readText()
        assertTrue(
            xmlContent.contains("path=\"receipts/\""),
            "file_paths.xml must declare receipts/ path for FileProvider"
        )
    }

    // ── F4: Single-File Receipt URI Linking & Review Preview ─────────────────

    @Test
    fun t1_f04_02_onlyOnePhysicalFileCreatedOnDiskForMultiPartySplit() = runTest(testDispatcher) {
        val rawPng = createTestImageBytes(width = 1600, height = 1200, format = "png")
        val storedUri = PlatformReceiptStorage.compressAndStoreReceiptBytes("split_rec_single", rawPng)
        assertNotNull(storedUri)

        val diskStorage = JvmPlatformExpenseStorage()
        val prefs = JvmE2ePreferences()
        val repo = LocalExpenseRepository(diskStorage, prefs)
        val vm = ExpenseViewModel(repo, prefs, LocalDialectExpenseParser())
        advanceUntilIdle()

        val now = Clock.System.now().toEpochMilliseconds()
        val allocs = listOf(
            Allocation("a1", Payer("ط1", "البيت", false), 25.0),
            Allocation("a2", Payer("ط2", "أخيك", false), 25.0),
            Allocation("a3", Payer("ط3", "خالد", false), 25.0)
        )
        val batch = ExpenseBatch(
            batchId = "b_single_file",
            items = listOf(
                ExpenseItem(
                    id = "exp_sf",
                    title = "مقاضي",
                    amount = 100.0,
                    currency = "₪",
                    category = ExpenseCategory.GROCERIES,
                    timestamp = now,
                    payer = Payer("self", "أنا", true),
                    split = ExpenseSplit(100.0, Payer("self", "أنا", true), listOf(Payer("self", "أنا", true)) + allocs.map { it.party }, 25.0, allocations = allocs),
                    proofType = ProofType.RECEIPT_PHOTO,
                    myShare = 25.0,
                    receiptPhotoPath = storedUri
                )
            ),
            totalBatchAmount = 100.0,
            createdAt = now
        )
        vm.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val receiptFiles = tempReceiptSandbox.listFiles().orEmpty()
        assertEquals(1, receiptFiles.size, "Exactly 1 physical receipt file must exist on disk")

        val raqeemDir = File(tempHome, ".raqeem")
        assertTrue(File(raqeemDir, "raqeem.db").exists(), "SQLDelight raqeem.db must exist on disk")
        assertFalse(File(raqeemDir, "expenses.json").exists(), "Legacy unencrypted expenses.json must not be written")

        val persisted = diskStorage.getAllExpenses()
        assertEquals(4, persisted.size)
        assertTrue(persisted.all { it.receiptPhotoPath == storedUri })

        val exportedJson = repo.exportJson(persisted)
        assertFalse(exportedJson.contains("data:image"))
        assertFalse(exportedJson.contains("iVBORw0KGgo")) // no PNG Base64
        assertFalse(exportedJson.contains("/9j/4AAQ")) // no JPEG Base64
    }

    @Test
    fun t1_f04_04_reviewSheetDisplaysThumbnailFullscreenPreviewAndRemoveAction() {
        val reviewSheet = sourceText("/feature/dashboard/ui/ExpenseReviewSheet.kt")
        val previewDialog = sourceText("/feature/dashboard/ui/ReceiptPreviewDialog.kt")

        assertTrue(reviewSheet.contains("ReceiptThumbnailBox"))
        assertTrue(reviewSheet.contains("previewReceiptUri = activeReceipt"))
        assertTrue(reviewSheet.contains("handleRemoveReceipt"))
        assertTrue(reviewSheet.contains("ReceiptPreviewDialog"))
        assertTrue(previewDialog.contains("PlatformReceiptStorage.loadReceiptThumbnail"))
    }

    @Test
    fun t1_f04_05_expenseItemCardRendersReceiptAttachmentIndicatorBadge() {
        val itemCard = sourceText("/feature/dashboard/ui/ExpenseItemCard.kt")
        assertTrue(itemCard.contains("item.receiptPhotoPath"))
        assertTrue(itemCard.contains("RaqeemIcons.Receipt"))
        assertTrue(itemCard.contains("\"إيصال\""))
        assertTrue(itemCard.contains("\"عرض الإيصال\""))
    }

    // ── F7: Auto-Balancing Split Bar UX & Wiring (JT-AUDIT) ──────────────────

    @Test
    fun t1_f07_01_autoBalancingSplitBarRendersColorCodedSegments() {
        val splitBar = sourceText("/feature/dashboard/ui/AutoBalancingSplitBar.kt")
        assertTrue(splitBar.contains("RaqeemColors.EmeraldGreen"))
        assertTrue(splitBar.contains("RaqeemColors.ElectricCyan"))
        assertTrue(splitBar.contains("RaqeemColors.AmberWarning"))
        assertTrue(splitBar.contains("RaqeemColors.CatHealth"))
        assertTrue(splitBar.contains("AutoSplitSummary"))
        assertFalse(containsBannedEmojiCodepoint(splitBar))
    }

    @Test
    fun t1_f07_02_liveInputClampingWiredIntoAllocationOnValueChange() {
        val reviewSheet = sourceText("/feature/dashboard/ui/ExpenseReviewSheet.kt")
        assertTrue(reviewSheet.contains("applyPartyShareInput("))
        assertTrue(reviewSheet.contains("applyBillTotalInput("))
        assertTrue(reviewSheet.contains("SplitCalculator.computeAutoBalancedSplit("))
    }

    @Test
    fun t1_f07_03_mainShellDispatchesConfirmSplitBatchOnReviewConfirm() {
        val mainShell = sourceText("/feature/dashboard/ui/MainShell.kt")
        assertTrue(mainShell.contains("ExpenseIntent.ConfirmSplitBatch(confirmedBatch)"))
    }

    @Test
    fun t1_f07_04_receivablesScreenReadsStateReceivableExpenses() {
        val receivablesScreen = sourceText("/feature/dashboard/ui/receivables/ReceivablesScreen.kt")
        assertTrue(receivablesScreen.contains("expenses = state.receivableExpenses"))
        assertTrue(receivablesScreen.contains("filterOpenSettleAllComputations(state.receivableExpenses"))
    }

    // ── F8: Rolling Counters (JT-AUDIT) ──────────────────────────────────────

    @Test
    fun t1_f08_01_rollingNumberTickerUsesClippedPerDigitVerticalRollingAndFastOutSlowIn() {
        val ticker = sourceText("/core/ui/RollingNumberTicker.kt")
        val codeOnly = stripKotlinComments(ticker)
        assertTrue(codeOnly.contains("clipToBounds()"))
        assertTrue(codeOnly.contains("FastOutSlowInEasing"))
        assertTrue(codeOnly.contains("key(slot.reverseIndex)"))
        assertTrue(codeOnly.contains("slideInVertically"))
        assertFalse(codeOnly.contains("EaseOutBack"))
    }

    @Test
    fun t1_f08_02_rollingNumberTickerCurrencyAwareDecimalFormatting() {
        val ticker = sourceText("/core/ui/RollingNumberTicker.kt")
        val formatter = sourceText("/core/ui/AmountFormatter.kt")
        assertTrue(ticker.contains("formatTickerAmount"))
        assertTrue(formatter.contains("Money.getCurrencyDecimals"))
        assertEquals("3.334", formatTickerAmount(3.334, "د.أ"))
        assertEquals("30", formatTickerAmount(30.000000004, "₪"))
    }

    @Test
    fun t1_f08_03_rollingCountersAppliedOnBudgetRadarCardAndHomeTab() {
        val radarCard = sourceText("/feature/dashboard/ui/BudgetRadarCard.kt")
        val homeTab = sourceText("/feature/dashboard/ui/tabs/HomeTab.kt")
        assertTrue(radarCard.contains("RollingNumberTicker("))
        assertTrue(radarCard.contains("value = todayTotal"))
        assertTrue(radarCard.contains("value = weeklyTotal"))
        assertTrue(homeTab.contains("RollingNumberTicker("))
        assertTrue(homeTab.contains("value = totalRemaining"))
    }

    @Test
    fun t1_f08_04_rollingCountersAppliedOnReportsTabAndReceivablesScreen() {
        val reportsTab = sourceText("/feature/dashboard/ui/tabs/ReportsTab.kt")
        val receivablesScreen = sourceText("/feature/dashboard/ui/receivables/ReceivablesScreen.kt")
        assertTrue(reportsTab.contains("RollingNumberTicker("))
        assertTrue(receivablesScreen.contains("RollingNumberTicker("))
        assertTrue(receivablesScreen.contains("value = totalRemaining"))
    }

    // ── F9: Hydraulic Microphone Button (JT-AUDIT) ───────────────────────────

    @Test
    fun t1_f09_01_fixed64DpMicButtonUsesGraphicsLayerScaleNotLayoutMutation() {
        val mic = sourceText("/feature/dashboard/ui/VoiceRecordButton.kt")
        assertTrue(mic.contains(".size(64.dp)"))
        assertFalse(mic.contains("64.dp *"))
        assertTrue(mic.contains(".graphicsLayer"))
        assertTrue(mic.contains("scaleX ="))
        assertTrue(mic.contains("scaleY ="))
    }

    @Test
    fun t1_f09_02_hydraulicPressDownCompressionViaCollectIsPressedAsState() {
        val mic = sourceText("/feature/dashboard/ui/VoiceRecordButton.kt")
        assertTrue(mic.contains("MutableInteractionSource()"))
        assertTrue(mic.contains("collectIsPressedAsState()"))
        assertTrue(mic.contains("0.90f"))
    }

    @Test
    fun t1_f09_03_dampedAmplitudeRingsRenderStrictlyInDrawBehind() {
        val mic = sourceText("/feature/dashboard/ui/VoiceRecordButton.kt")
        assertTrue(mic.contains(".drawBehind {"))
        assertTrue(mic.contains("dampedAmplitudeState.value"))
        assertTrue(mic.contains("RaqeemColors.EmeraldGreen"))
    }

    @Test
    fun t1_f09_04_micGlyphReflectsActiveRecordingStateWithoutEmojis() {
        val mic = sourceText("/feature/dashboard/ui/VoiceRecordButton.kt")
        assertTrue(mic.contains("private fun MicGlyph"))
        assertTrue(mic.contains("if (isRecording)"))
        assertFalse(containsBannedEmojiCodepoint(mic))
    }

    // ── F10: Chart Drag-Only Point Inspection (JT-AUDIT) ─────────────────────

    @Test
    fun t1_f10_01_nullableDraggedIndexDefaultsNullAndTooltipDisplaysOnlyWhileDragging() {
        val chart = sourceText("/feature/dashboard/ui/WeeklySpendingChart.kt")
        assertTrue(chart.contains("mutableStateOf<Int?>(null)"))
        assertTrue(chart.contains("if (activeModel != null)"))
    }

    @Test
    fun t1_f10_02_onDragEndAndOnDragCancelClearDraggedIndexToNull() {
        val chart = sourceText("/feature/dashboard/ui/WeeklySpendingChart.kt")
        assertTrue(chart.contains("onDragEnd = {"))
        assertTrue(chart.contains("onDragCancel = {"))
        val clearCount = Regex("""draggedIndex\s*=\s*null""").findAll(chart).count()
        assertTrue(clearCount >= 2, "Both onDragEnd and onDragCancel must reset draggedIndex = null")
    }

    @Test
    fun t1_f10_03_chartDragNeverFiltersOrMutatesExpenseList() {
        val chart = sourceText("/feature/dashboard/ui/WeeklySpendingChart.kt")
        assertFalse(chart.contains("FilterByCategory"))
        assertFalse(chart.contains("SearchExpenses"))
        assertFalse(chart.contains(".clickable"))
    }

    @Test
    fun t1_f10_04_precomputedLabelsAndZeroPerFrameAllocationsDuringDrag() {
        val chart = sourceText("/feature/dashboard/ui/WeeklySpendingChart.kt")
        assertTrue(chart.contains("remember(expenses, weeklyBudget, weekStartDayIso, currency)"))
        assertTrue(chart.contains("buildWeeklyChartDisplayModels("))
        assertTrue(chart.contains("private val ARABIC_DAY_NAMES"))
    }

    // ── F11: Design System & Offline Compliance (JT-AUDIT) ───────────────────

    @Test
    fun t1_f11_01_exactColorAndHairlineBorderTokensWithoutStrayLiterals() {
        val colorKt = sourceText("/core/theme/Color.kt")
        for (hex in listOf("0xFF0E131F", "0xFF182032", "0xFF00C48C", "0xFF22D3EE", "0xFFFF5C5C")) {
            assertTrue(colorKt.contains(hex), "Missing R6 color token: $hex")
        }
        assertTrue(colorKt.contains("val HairlineBorder = Color.White.copy(alpha = 0.08f)"))

        val uiFiles = allSourceFiles().filterKeys {
            it.startsWith("shared/src/commonMain/") && (it.contains("/core/ui/") || it.contains("/feature/"))
        }
        val offenders = uiFiles.filterValues { it.contains("Color(0x") }.keys
        assertTrue(offenders.isEmpty(), "Stray Color(0x...) literals found in: $offenders")
    }

    @Test
    fun t1_f11_02_cairoFontInheritanceAcrossTypographyAndBasicTextFields() {
        val typographyKt = sourceText("/core/theme/Typography.kt")
        val cairoCount = Regex("""fontFamily\s*=\s*cairoFont""").findAll(typographyKt).count()
        assertTrue(cairoCount >= 15, "All 15 Typography slots must use fontFamily = cairoFont")

        val basicTextFieldSites = allSourceFiles()
            .filterKeys { it.startsWith("shared/src/commonMain/") }
            .filterValues { it.contains("BasicTextField(") }
        assertTrue(basicTextFieldSites.isNotEmpty())
        for ((path, content) in basicTextFieldSites) {
            assertTrue(
                content.contains("LocalTextStyle.current.merge("),
                "[$path] BasicTextField must merge LocalTextStyle.current to preserve Cairo font"
            )
        }
    }

    @Test
    fun t1_f11_03_globalRtlEnforcementInThemeAndManifest() {
        val themeKt = sourceText("/core/theme/Theme.kt")
        val manifest = sourceText("AndroidManifest.xml")
        assertTrue(themeKt.contains("LocalLayoutDirection provides LayoutDirection.Rtl"))
        assertTrue(manifest.contains("android:supportsRtl=\"true\""))
    }

    @Test
    fun t1_f11_04_zeroEmojisInUiChromeAcrossAllTargets() {
        val uiAndAppSources = allSourceFiles().filterKeys { path ->
            path.endsWith(".kt") && (
                path.contains("/core/ui/") ||
                    path.contains("/core/theme/") ||
                    path.contains("/feature/") ||
                    path.startsWith("androidApp/") ||
                    path.startsWith("desktopApp/")
                )
        }
        val offenders = uiAndAppSources.filterValues { containsBannedEmojiCodepoint(it) }.keys
        assertTrue(offenders.isEmpty(), "Found Unicode emoji codepoints in UI/app files: $offenders")
    }

    @Test
    fun t1_f11_05_zeroNetworkDependenciesAndPermissionsAcrossCodeManifestAndGradle() {
        val manifest = sourceText("AndroidManifest.xml")
        assertFalse(manifest.contains("android.permission.INTERNET"))
        assertFalse(manifest.contains("android.permission.ACCESS_NETWORK_STATE"))

        val bannedCodeTokens = listOf(
            "io.ktor", "okhttp3", "retrofit2", "java.net.URL", "HttpURLConnection",
            "NSURLSession", "ConnectivityManager", "com.google.firebase"
        )
        for ((path, content) in allSourceFiles()) {
            for (token in bannedCodeTokens) {
                assertFalse(content.contains(token), "[$path] contains banned network token: $token")
            }
        }

        val root = repoRoot()
        val gradleFiles = listOf(
            File(root, "gradle/libs.versions.toml"),
            File(root, "build.gradle.kts"),
            File(root, "shared/build.gradle.kts"),
            File(root, "androidApp/build.gradle.kts"),
            File(root, "desktopApp/build.gradle.kts")
        ).filter { it.exists() }
        assertTrue(gradleFiles.size >= 4)

        val bannedGradleDeps = listOf("ktor", "okhttp", "retrofit", "firebase", "crashlytics", "analytics", "volley")
        for (file in gradleFiles) {
            val lower = file.readText().lowercase()
            for (dep in bannedGradleDeps) {
                assertFalse(lower.contains(dep), "[${file.name}] contains banned network/analytics dep: $dep")
            }
        }
    }

    // ── F12: Sanitization, Cleanup & Multi-Target Readiness (JT-AUDIT/JT-IO) ─

    @Test
    fun t1_f12_02_sanitizationRequirementsPreservedAcrossAllTargets() {
        val files = allSourceFiles()
        assertTrue(files.keys.any { it.startsWith("shared/src/commonMain/") })
        assertTrue(files.keys.any { it.startsWith("androidApp/") })
        for ((path, content) in files) {
            assertFalse(content.contains("android.speech"), "[$path] references android.speech")
            assertFalse(content.contains("RecognizerIntent"), "[$path] references RecognizerIntent")
        }
    }

    @Test
    fun t1_f12_04_jvmReceiptSandboxCleansUpWithoutPollutingUserHome() = runTest {
        val rawPng = createTestImageBytes(width = 640, height = 480, format = "png")
        val stored = PlatformReceiptStorage.compressAndStoreReceiptBytes("cleanup_probe", rawPng)
        assertNotNull(stored)
        assertTrue(File(stored).canonicalPath.startsWith(tempReceiptSandbox.canonicalPath))
        assertFalse(
            File(stored).canonicalPath.startsWith(File(originalUserHome, ".raqeem").canonicalPath),
            "Test sandbox must never write inside real user.home/.raqeem"
        )
    }

    @Test
    fun t1_f12_05_multiTargetExpectActualSignaturesMatchedWithoutStubs() {
        val commonExpect = sourceText("shared/src/commonMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.kt")
        assertTrue(commonExpect.contains("expect object PlatformReceiptStorage"))

        val targets = listOf(
            "shared/src/androidMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.android.kt",
            "shared/src/jvmMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.jvm.kt",
            "shared/src/iosMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.ios.kt"
        )
        val requiredMethods = listOf(
            "actual fun pickAndStoreCompressedReceipt(",
            "actual suspend fun pickAndStoreCompressedReceipt(",
            "actual suspend fun compressAndStoreReceiptBytes(",
            "actual suspend fun loadReceiptThumbnail(",
            "actual fun receiptExists(",
            "actual fun deleteReceipt("
        )
        for (targetPath in targets) {
            val content = sourceText(targetPath)
            for (method in requiredMethods) {
                assertTrue(content.contains(method), "[$targetPath] missing $method")
            }
        }
    }

    // =========================================================================
    // TIER 2 — Boundary, Edge & Negative Cases (JT-IO & JT-AUDIT)
    // =========================================================================

    // ── F2 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f02_01_clearingTextInEditModeDoesNotHideTextEditorBox() {
        val reviewSheet = sourceText("/feature/dashboard/ui/ExpenseReviewSheet.kt")
        val draftLogic = sourceText("/feature/dashboard/ui/ReviewSheetDraftLogic.kt")
        assertTrue(reviewSheet.contains("shouldShowRawTextSection(hasInitialRawText, rawSpokenText, isEditingRawText)"))
        assertTrue(draftLogic.contains("hasInitialRawText || currentRawText.isNotBlank() || isEditing"))
        assertTrue(shouldShowRawTextSection(hasInitialRawText = false, currentRawText = "", isEditing = true))
        assertTrue(shouldShowRawTextSection(hasInitialRawText = true, currentRawText = "", isEditing = false))
    }

    @Test
    fun t2_f02_03_specialCharsAndBidiTextEscapedCleanlyInXlsxXml() {
        val now = 1_740_300_000_000L
        val trickyText = "قهوة & شاي <\"ممتاز\"> 'تجربة'"
        val item = ExpenseItem(
            id = "exp_xml_escape",
            title = trickyText,
            amount = 25.0,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = now,
            rawSpokenText = trickyText,
            recordType = ExpenseRecordType.RECEIVABLE,
            myShare = 0.0,
            split = ExpenseSplit(
                totalAmount = 25.0,
                payer = Payer("self", "أنا", true),
                participants = listOf(Payer("أحمد", "أحمد & خالد <1>", false)),
                amountPerPerson = 25.0,
                allocations = listOf(Allocation("a_xml", Payer("أحمد", "أحمد & خالد <1>", false), 25.0))
            )
        )
        val xlsxBytes = XlsxWriter.writeReceivablesWorkbook(listOf(item), now)
        val entries = extractZipEntries(xlsxBytes)
        val sheet2 = assertNotNull(entries["xl/worksheets/sheet2.xml"])
        assertTrue(sheet2.contains("&amp;"))
        assertTrue(sheet2.contains("&lt;"))
        assertTrue(sheet2.contains("&gt;"))
        assertFalse(sheet2.contains("<\"ممتاز\">"))
    }

    // ── F3 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f03_01_emptyByteArrayReturnsNullWithoutWritingAnyFiles() = runTest {
        val result = PlatformReceiptStorage.compressAndStoreReceiptBytes("empty_payload", byteArrayOf())
        assertNull(result)
        assertEquals(0, tempReceiptSandbox.listFiles().orEmpty().size)
    }

    @Test
    fun t2_f03_02_corruptNonImageBytesReturnNullWithoutLeftoverTmpFiles() = runTest {
        val result = PlatformReceiptStorage.compressAndStoreReceiptBytes(
            "corrupt_payload",
            "NOT_AN_IMAGE".encodeToByteArray()
        )
        assertNull(result)
        assertEquals(0, tempReceiptSandbox.listFiles().orEmpty().size)
    }

    @Test
    fun t2_f03_03_extremeAspectRatio4000x200ScalesProportionallyTo1280x64() = runTest {
        val widePng = createTestImageBytes(width = 4000, height = 200, format = "png")
        val stored = PlatformReceiptStorage.compressAndStoreReceiptBytes("wide_panoramic", widePng)
        assertNotNull(stored)

        val decoded = ImageIO.read(File(stored))
        assertNotNull(decoded)
        assertEquals(1280, decoded.width)
        assertEquals(64, decoded.height)
    }

    @Test
    fun t2_f03_04_missingDeletedUriHandledSafelyByExistsThumbnailAndDelete() = runTest {
        val missingPath = File(tempReceiptSandbox, "non_existent_path.jpg").absolutePath
        assertFalse(PlatformReceiptStorage.receiptExists(missingPath))
        assertNull(PlatformReceiptStorage.loadReceiptThumbnail(missingPath))
        assertFalse(PlatformReceiptStorage.deleteReceipt(missingPath))
    }

    @Test
    fun t2_f03_05_pathTraversalReceiptKeyStrictlyContainedInsideSandbox() = runTest {
        val png = createTestImageBytes(width = 320, height = 240, format = "png")
        val stored = PlatformReceiptStorage.compressAndStoreReceiptBytes("../../etc/passwd", png)
        assertNotNull(stored)

        val canonical = File(stored).canonicalFile
        assertEquals(tempReceiptSandbox.canonicalFile, canonical.parentFile)
        assertTrue(canonical.exists())
    }

    // ── F4 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f04_04_corruptFileUriPassedToLoadReceiptThumbnailReturnsNullSafely() = runTest {
        val garbageFile = File(tempReceiptSandbox, "corrupt_preview.jpg").apply {
            writeText("not a valid jpeg stream")
        }
        assertNull(PlatformReceiptStorage.loadReceiptThumbnail(garbageFile.absolutePath))
    }

    // ── F8 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f08_01_rollingTickerHandlesZeroAndNegativeValuesCleanly() {
        assertEquals("0", formatTickerAmount(0.0, "₪"))
        assertEquals("0", formatTickerAmount(-0.0, "₪"))
        assertEquals("-45.5", formatTickerAmount(-45.5, "₪"))
        assertEquals("0", formatTickerAmount(Double.NaN, "₪"))
    }

    @Test
    fun t2_f08_02_veryLargeAmountFormatsWithoutScientificNotation() {
        val formatted = formatCurrencyAmount(1234567.89, "₪")
        assertFalse(formatted.contains("E"))
        assertFalse(formatted.contains("e"))
        assertEquals("1234567.89", formatted)

        val huge = formatCurrencyAmount(1e18, "₪")
        assertFalse(huge.contains("E"))
    }

    @Test
    fun t2_f08_03_decimalCountSwitchBetween2DecIlsAnd3DecJod() {
        assertEquals("3.334", formatTickerAmount(3.334, "د.أ"))
        assertEquals("3.33", formatTickerAmount(3.334, "₪"))
    }

    @Test
    fun t2_f08_04_rollingTickerUsesStrictlyNonOvershootingEasing() {
        val codeOnly = stripKotlinComments(sourceText("/core/ui/RollingNumberTicker.kt"))
        assertTrue(codeOnly.contains("FastOutSlowInEasing"))
        assertFalse(codeOnly.contains("EaseOutBack"))
        assertFalse(codeOnly.contains("DampingRatio"))
    }

    @Test
    fun t2_f08_05_emptyOrNullCurrencyGuardedInRollingNumberTicker() {
        val ticker = sourceText("/core/ui/RollingNumberTicker.kt")
        assertTrue(ticker.contains("if (showCurrencySymbol && !currency.isNullOrBlank())"))
        assertEquals("50", formatTickerAmount(50.0, null))
        assertEquals("50", formatTickerAmount(50.0, ""))
    }

    // ── F10 Boundaries ───────────────────────────────────────────────────────

    @Test
    fun t2_f10_01_outOfBoundsHorizontalDragClampedWithoutException() {
        assertEquals(0, mapDragXToDayIndex(dragX = -150f, widthPx = 700f, isRtl = false, dayCount = 7))
        assertEquals(6, mapDragXToDayIndex(dragX = 9999f, widthPx = 700f, isRtl = false, dayCount = 7))
        assertEquals(6, mapDragXToDayIndex(dragX = -150f, widthPx = 700f, isRtl = true, dayCount = 7))
        assertEquals(0, mapDragXToDayIndex(dragX = 9999f, widthPx = 700f, isRtl = true, dayCount = 7))
    }

    @Test
    fun t2_f10_02_rtlVsLtrCoordinateMappingOrderMatchesVisualBars() {
        val chart = sourceText("/feature/dashboard/ui/WeeklySpendingChart.kt")
        assertTrue(chart.contains("if (isRtl) (widthPx.toDouble() - clampedX) else clampedX"))
        // RTL: rightmost edge -> dayIndex 0; leftmost edge -> dayIndex 6
        assertEquals(0, mapDragXToDayIndex(dragX = 699f, widthPx = 700f, isRtl = true, dayCount = 7))
        assertEquals(6, mapDragXToDayIndex(dragX = 1f, widthPx = 700f, isRtl = true, dayCount = 7))
        // LTR: leftmost edge -> dayIndex 0; rightmost edge -> dayIndex 6
        assertEquals(0, mapDragXToDayIndex(dragX = 1f, widthPx = 700f, isRtl = false, dayCount = 7))
        assertEquals(6, mapDragXToDayIndex(dragX = 699f, widthPx = 700f, isRtl = false, dayCount = 7))
    }

    @Test
    fun t2_f10_05_zeroWidthLayoutBeforeFirstMeasureGuardsAgainstNan() {
        val chart = sourceText("/feature/dashboard/ui/WeeklySpendingChart.kt")
        assertTrue(chart.contains(".coerceAtLeast(1f)"))
        assertEquals(0, mapDragXToDayIndex(dragX = 50f, widthPx = 0f, isRtl = true, dayCount = 7))
        assertEquals(0, mapDragXToDayIndex(dragX = Float.NaN, widthPx = 1f, isRtl = true, dayCount = 7))
    }

    // ── F11 Boundaries ───────────────────────────────────────────────────────

    @Test
    fun t2_f11_01_bannedEmojiRangesAbsentAcrossAllPhase3UiFiles() {
        val targetSuffixes = listOf(
            "/feature/dashboard/ui/ExpenseReviewSheet.kt",
            "/feature/dashboard/ui/receivables/ReceivablesScreen.kt",
            "/feature/dashboard/ui/VoiceRecordButton.kt",
            "/feature/dashboard/ui/WeeklySpendingChart.kt",
            "/core/ui/RollingNumberTicker.kt",
            "/feature/dashboard/ui/tabs/HomeTab.kt",
            "/feature/dashboard/ui/tabs/HistoryTab.kt",
            "/feature/dashboard/ui/tabs/ReportsTab.kt"
        )
        for (suffix in targetSuffixes) {
            val content = sourceText(suffix)
            assertFalse(containsBannedEmojiCodepoint(content), "Emoji detected in $suffix")
        }
    }

    @Test
    fun t2_f11_02_bannedNetworkApisAndExternalUrlsAbsent() {
        val urlRegex = Regex("""https?://(?!schemas\.android\.com|www\.w3\.org|schemas\.openxmlformats\.org|purl\.org)[^\s"'>]+""")
        for ((path, content) in allSourceFiles()) {
            val matches = urlRegex.findAll(content).map { it.value }.toList()
            assertTrue(matches.isEmpty(), "[$path] contains external HTTP URLs: $matches")
        }
    }

    @Test
    fun t2_f11_03_amberWarningReferencedViaTokenNotInlineHex() {
        for (suffix in listOf(
            "/feature/dashboard/ui/BudgetRadarCard.kt",
            "/feature/dashboard/ui/receivables/ReceivablesScreen.kt",
            "/feature/dashboard/ui/ExpenseReviewSheet.kt"
        )) {
            val content = sourceText(suffix)
            assertFalse(content.contains("Color(0xFFFFA000)"), "[$suffix] must not hardcode Color(0xFFFFA000)")
            assertTrue(content.contains("RaqeemColors.AmberWarning"), "[$suffix] must reference RaqeemColors.AmberWarning")
        }
    }

    @Test
    fun t2_f11_04_allBasicTextFieldSitesMergeLocalTextStyle() {
        val basicTextFiles = allSourceFiles()
            .filterKeys { it.startsWith("shared/src/commonMain/") }
            .filterValues { it.contains("BasicTextField(") }
        assertTrue(basicTextFiles.isNotEmpty())
        for ((path, content) in basicTextFiles) {
            assertTrue(content.contains("LocalTextStyle.current.merge("), "[$path] missing LocalTextStyle.current.merge")
        }
    }

    @Test
    fun t2_f11_05_zeroThreadSleepOrGlobalScopeInCommonMain() {
        val commonSources = allSourceFiles().filterKeys { it.startsWith("shared/src/commonMain/") }
        for ((path, content) in commonSources) {
            assertFalse(content.contains("Thread.sleep"), "[$path] contains Thread.sleep")
            assertFalse(content.contains("GlobalScope"), "[$path] contains GlobalScope")
        }
    }

    // ── F12 Boundaries ───────────────────────────────────────────────────────

    @Test
    fun t2_f12_02_corruptedExpensesJsonQuarantinedWithoutCrashing() = runTest {
        val raqeemDir = File(tempHome, ".raqeem").apply { mkdirs() }
        val expensesFile = File(raqeemDir, "expenses.json").apply {
            writeText("{corrupt_json_payload")
        }
        val diskStorage = JvmPlatformExpenseStorage()
        val loaded = diskStorage.getAllExpenses()

        assertTrue(loaded.isEmpty())
        assertFalse(expensesFile.exists(), "Corrupt expenses.json must be moved to quarantine")
        val quarantined = raqeemDir.listFiles().orEmpty().filter { it.name.endsWith(".corrupt") }
        assertEquals(1, quarantined.size, "Expected 1 .corrupt quarantine file")
    }

    @Test
    fun t2_f12_04_iosMainHasZeroJavaOrAndroidImports() {
        val iosSources = allSourceFiles().filterKeys { it.startsWith("shared/src/iosMain/") }
        assertTrue(iosSources.isNotEmpty())
        for ((path, content) in iosSources) {
            assertFalse(Regex("""import\s+java\.""").containsMatchIn(content), "[$path] imports java.*")
            assertFalse(Regex("""import\s+android\.""").containsMatchIn(content), "[$path] imports android.*")
        }
    }

    @Test
    fun t2_f12_05_commonMainDoesNotLeakPlatformSpecificImports() {
        val commonSources = allSourceFiles().filterKeys { it.startsWith("shared/src/commonMain/") }
        val forbiddenImportRegex = Regex("""import\s+(?:android|java\.io|java\.awt|platform|UIKit|Foundation)\.""")
        for ((path, content) in commonSources) {
            assertFalse(
                forbiddenImportRegex.containsMatchIn(content),
                "[$path] leaks platform-specific import into commonMain"
            )
        }
    }

    // =========================================================================
    // TIER 3 — Cross-Feature Pairwise Combinations (JT-IO & JT-AUDIT)
    // =========================================================================

    @Test
    fun t3_p03_singleCompressionWriteUriThumbnailLoadAndDelete() = runTest {
        val rawPng = createTestImageBytes(width = 2400, height = 1800, format = "png")
        val uri = PlatformReceiptStorage.compressAndStoreReceiptBytes("bill_77", rawPng)
        assertNotNull(uri)

        assertEquals(1, tempReceiptSandbox.listFiles().orEmpty().size)
        val decoded = ImageIO.read(File(uri))
        assertNotNull(decoded)
        assertTrue(maxOf(decoded.width, decoded.height) <= 1280)

        val thumb = PlatformReceiptStorage.loadReceiptThumbnail(uri, maxDimensionPx = 512)
        assertNotNull(thumb)
        assertTrue(maxOf(thumb.width, thumb.height) <= 512)

        assertTrue(PlatformReceiptStorage.deleteReceipt(uri))
        assertEquals(0, tempReceiptSandbox.listFiles().orEmpty().size)
    }

    @Test
    fun t3_p04_splitBillWithSingleCompressedReceiptUriAcrossPersonalAndReceivablesOnDisk() = runTest(testDispatcher) {
        val rawPng = createTestImageBytes(width = 2000, height = 1500, format = "png")
        val uri = PlatformReceiptStorage.compressAndStoreReceiptBytes("p04_bill", rawPng)
        assertNotNull(uri)

        val diskStorage = JvmPlatformExpenseStorage()
        val prefs = JvmE2ePreferences()
        val repo = LocalExpenseRepository(diskStorage, prefs)
        val vm = ExpenseViewModel(repo, prefs, LocalDialectExpenseParser())
        advanceUntilIdle()

        val now = Clock.System.now().toEpochMilliseconds()
        val aBeit = Allocation("a_beit", Payer("البيت", "البيت", false), 40.0)
        val aBrother = Allocation("a_bro", Payer("أخيك", "أخيك", false), 30.0)
        val batch = ExpenseBatch(
            batchId = "b_p04",
            items = listOf(
                ExpenseItem(
                    id = "exp_p04",
                    title = "عشاء ومقاضي",
                    amount = 100.0,
                    currency = "₪",
                    category = ExpenseCategory.DINING,
                    timestamp = now,
                    payer = Payer("self", "أنا", true),
                    split = ExpenseSplit(100.0, Payer("self", "أنا", true), listOf(Payer("self", "أنا", true), aBeit.party, aBrother.party), 30.0, allocations = listOf(aBeit, aBrother)),
                    proofType = ProofType.RECEIPT_PHOTO,
                    myShare = 30.0,
                    receiptPhotoPath = uri
                )
            ),
            totalBatchAmount = 100.0,
            createdAt = now
        )
        vm.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val stored = diskStorage.getAllExpenses()
        assertEquals(3, stored.size)
        assertTrue(stored.all { it.receiptPhotoPath == uri })
        assertEquals(1, tempReceiptSandbox.listFiles().orEmpty().size)

        val raqeemDir = File(tempHome, ".raqeem")
        assertTrue(File(raqeemDir, "raqeem.db").exists(), "SQLDelight raqeem.db must exist on disk")
        assertFalse(File(raqeemDir, "expenses.json").exists(), "Legacy unencrypted expenses.json must not be written")

        val jsonText = repo.exportJson(stored)
        assertTrue(jsonText.length < 4096)
        assertFalse(jsonText.contains("data:image"))
    }

    @Test
    fun t3_p09_offlineAndPlatformComplianceOfReceiptPipeline() {
        val androidActual = sourceText("shared/src/androidMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.android.kt")
        val jvmActual = sourceText("shared/src/jvmMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.jvm.kt")
        val iosActual = sourceText("shared/src/iosMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.ios.kt")
        val manifest = sourceText("AndroidManifest.xml")
        val filePathsXml = File(repoRoot(), "androidApp/src/main/res/xml/file_paths.xml").readText()

        assertTrue(androidActual.contains("BitmapFactory") && androidActual.contains("Bitmap"))
        assertTrue(jvmActual.contains("ImageIO") && jvmActual.contains("BufferedImage"))
        assertTrue(iosActual.contains("UIImage") && iosActual.contains("UIGraphicsBeginImageContextWithOptions"))

        for (src in listOf(androidActual, jvmActual, iosActual)) {
            assertFalse(src.contains("http://") || src.contains("https://"))
        }
        assertFalse(manifest.contains("INTERNET"))
        assertTrue(filePathsXml.contains("receipts/"))
    }

    @Test
    fun t3_p11_rollingCountersAdhereToDesignTokensCairoFontAndZeroEmojis() {
        val ticker = sourceText("/core/ui/RollingNumberTicker.kt")
        val codeOnly = stripKotlinComments(ticker)
        assertTrue(codeOnly.contains("RaqeemColors.TextPrimary"))
        assertTrue(codeOnly.contains("RaqeemColors.EmeraldGreen"))
        assertTrue(codeOnly.contains("LocalTextStyle.current"))
        assertTrue(codeOnly.contains("FastOutSlowInEasing"))
        assertFalse(codeOnly.contains("EaseOutBack"))
        assertFalse(containsBannedEmojiCodepoint(ticker))
    }

    @Test
    fun t3_p12_hydraulicMicButtonAdheresToDrawPhaseAndFintechPalette() {
        val mic = sourceText("/feature/dashboard/ui/VoiceRecordButton.kt")
        assertTrue(mic.contains("RaqeemColors.EmeraldGreen"))
        assertTrue(mic.contains("RaqeemColors.HairlineBorder"))
        assertTrue(mic.contains(".graphicsLayer"))
        assertTrue(mic.contains(".drawBehind"))
        assertFalse(mic.contains("Brush.linearGradient") || mic.contains("Brush.radialGradient"))
        assertFalse(containsBannedEmojiCodepoint(mic))
    }

    @Test
    fun t3_p13_chartDragTooltipAdheresToSurfaceElevatedHairlineBorderAndRtl() {
        val chart = sourceText("/feature/dashboard/ui/WeeklySpendingChart.kt")
        assertTrue(chart.contains("RaqeemColors.SurfaceElevated"))
        assertTrue(chart.contains("RaqeemColors.HairlineBorder"))
        assertTrue(chart.contains("LocalLayoutDirection.current == LayoutDirection.Rtl"))
        assertFalse(chart.contains("RenderEffect") || chart.contains(".blur("))
        assertFalse(chart.contains("FilterByCategory"))
        assertFalse(containsBannedEmojiCodepoint(chart))
    }

    @Test
    fun t3_p14_splitRecordsAndSettlementsExport5SheetReceivablesXlsxAndValidateLedger() = runTest(testDispatcher) {
        val diskStorage = JvmPlatformExpenseStorage()
        val prefs = JvmE2ePreferences()
        val repo = LocalExpenseRepository(diskStorage, prefs)
        val vm = ExpenseViewModel(repo, prefs, LocalDialectExpenseParser())
        advanceUntilIdle()

        val now = Clock.System.now().toEpochMilliseconds()
        val a1 = Allocation("a1", Payer("البيت", "البيت", false), 40.0)
        val a2 = Allocation("a2", Payer("أخيك", "أخيك", false), 30.0)
        val batch = ExpenseBatch(
            batchId = "b_p14",
            items = listOf(
                ExpenseItem(
                    id = "exp_p14",
                    title = "عشاء",
                    amount = 100.0,
                    currency = "₪",
                    category = ExpenseCategory.DINING,
                    timestamp = now,
                    payer = Payer("self", "أنا", true),
                    split = ExpenseSplit(100.0, Payer("self", "أنا", true), listOf(Payer("self", "أنا", true), a1.party, a2.party), 30.0, allocations = listOf(a1, a2)),
                    myShare = 30.0
                )
            ),
            totalBatchAmount = 100.0,
            createdAt = now
        )
        vm.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val beitRec = vm.uiState.value.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "البيت" }
        vm.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = beitRec.id,
                allocationId = beitRec.split!!.allocations.single().id,
                amount = 15.0,
                settledAt = Clock.System.now().toEpochMilliseconds()
            )
        )
        advanceUntilIdle()

        assertTrue(LedgerIntegrityChecker.verify(repo.getAllExpenses(), Clock.System.now().toEpochMilliseconds()).isValid)

        vm.handleIntent(ExpenseIntent.ExportReceivablesExcel)
        advanceUntilIdle()

        val exportPath = assertNotNull(vm.uiState.value.exportSuccessPath)
        createdExportPaths.add(exportPath)
        val exportBytes = File(exportPath).readBytes()
        assertEquals(0x50.toByte(), exportBytes[0])
        assertEquals(0x4B.toByte(), exportBytes[1])

        val entries = extractZipEntries(exportBytes)
        val workbookXml = assertNotNull(entries["xl/workbook.xml"])
        for (sheetName in listOf("الملخص", "المستحقات", "التسديدات", "كشوف الحساب", "الأعمار")) {
            assertTrue(workbookXml.contains(sheetName), "Missing sheet: $sheetName")
        }
        val summaryXml = assertNotNull(entries["xl/worksheets/sheet1.xml"])
        assertTrue(summaryXml.contains("البيت"))
        assertTrue(summaryXml.contains("أخيك"))
    }

    // =========================================================================
    // TIER 4 — Real-World Arabic Application Workloads (JT-IO & JT-AUDIT)
    // =========================================================================

    @Test
    fun t4_01_levantineSharedDinnerAndHouseholdBillEndToEnd() = runTest(testDispatcher) {
        val diskStorage = JvmPlatformExpenseStorage()
        val prefs = JvmE2ePreferences()
        val repo = LocalExpenseRepository(diskStorage, prefs)
        val vm = ExpenseViewModel(repo, prefs, LocalDialectExpenseParser())
        advanceUntilIdle()

        // 1. Parse Levantine multi-party allocation utterance
        vm.handleIntent(ExpenseIntent.ParseManualSpeechText("مية شيكل ثلاثين إلي وأربعين للبيت وثلاثين لأخوي"))
        advanceUntilIdle()

        val parsedItem = assertNotNull(vm.uiState.value.reviewSheetPendingBatch?.items?.singleOrNull())
        assertEquals(100.0, parsedItem.amount)
        assertEquals(30.0, parsedItem.myShare)

        // 2. Edit rawSpokenText without triggering reparse
        vm.handleIntent(ExpenseIntent.UpdatePendingRawText("عشاء ومقاضي البيت مع أخوي"))
        advanceUntilIdle()
        val editedItem = assertNotNull(vm.uiState.value.reviewSheetPendingBatch?.items?.singleOrNull())
        assertEquals("عشاء ومقاضي البيت مع أخوي", editedItem.rawSpokenText)
        assertEquals(100.0, editedItem.amount)

        // 3. Compress & attach 2048x1536 JPEG receipt
        val rawJpeg = createTestImageBytes(width = 2048, height = 1536, format = "jpg")
        val receiptUri = PlatformReceiptStorage.compressAndStoreReceiptBytes("t4_01_receipt", rawJpeg)
        assertNotNull(receiptUri)

        // 4. Verify SplitCalculator auto-balance
        val autoSplit = SplitCalculator.computeAutoBalancedSplit(100.0, "₪", listOf(40.0, 30.0))
        assertEquals(30.0, autoSplit.personalShare)

        // 5. Confirm via ConfirmSplitBatch
        val batchWithReceipt = vm.uiState.value.reviewSheetPendingBatch!!.copy(
            items = listOf(editedItem.copy(receiptPhotoPath = receiptUri, proofType = ProofType.RECEIPT_PHOTO))
        )
        vm.handleIntent(ExpenseIntent.ConfirmSplitBatch(batchWithReceipt))
        advanceUntilIdle()

        // 6. Settle "أخوي" 30.0 in full while "البيت" stays OPEN
        val brotherRec = vm.uiState.value.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "أخوي" }
        vm.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = brotherRec.id,
                allocationId = brotherRec.split!!.allocations.single().id,
                amount = 30.0,
                settledAt = Clock.System.now().toEpochMilliseconds(),
                note = "سداد كامل"
            )
        )
        advanceUntilIdle()

        // 7. Reload from fresh JvmPlatformExpenseStorage
        val reloadedStorage = JvmPlatformExpenseStorage()
        val reloaded = reloadedStorage.getAllExpenses()
        assertEquals(3, reloaded.size)
        assertEquals(1, reloaded.map { it.splitGroupId }.distinct().size)
        assertTrue(reloaded.all { it.receiptPhotoPath == receiptUri })

        val receiptFiles = tempReceiptSandbox.listFiles().orEmpty()
        assertEquals(1, receiptFiles.size)
        val decodedReceipt = ImageIO.read(receiptFiles.single())
        assertTrue(maxOf(decodedReceipt.width, decodedReceipt.height) <= 1280)

        assertEquals(1, vm.uiState.value.recentExpenses.size)
        assertEquals(30.0, vm.uiState.value.recentExpenses.single().amount)
        assertEquals(30.0, vm.uiState.value.todayTotal)
        assertEquals(2, vm.uiState.value.receivableExpenses.size)

        val comps = ReceivablesLedger.getAllocationComputations(reloaded)
        assertEquals(DebtStatus.SETTLED, comps.single { it.party.name == "أخوي" }.status)
        assertEquals(DebtStatus.OPEN, comps.single { it.party.name == "البيت" }.status)
        assertEquals(40.0, vm.uiState.value.receivablesTotalRemaining)
        assertTrue(LedgerIntegrityChecker.verify(reloaded, Clock.System.now().toEpochMilliseconds()).isValid)
    }

    @Test
    fun t4_03_gulfArabicWhisperFallbackTypoEditOversizedPngReceiptAndXlsxExport() = runTest(testDispatcher) {
        val diskStorage = JvmPlatformExpenseStorage()
        val prefs = JvmE2ePreferences()
        val repo = LocalExpenseRepository(diskStorage, prefs)
        val fakeTranscriber = FakeTranscriber(shouldFailWith = SpeechError.ModelMissing, isModelReadyState = false)
        val fakeRecorder = FakeAudioRecorder()
        val vm = ExpenseViewModel(
            repository = repo,
            preferences = prefs,
            parser = LocalDialectExpenseParser(),
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        advanceUntilIdle()

        vm.handleIntent(ExpenseIntent.SetPreferredCurrency("ر.س"))
        advanceUntilIdle()

        // Whisper ModelMissing opens fallback sheet
        vm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.showFallbackManualSheet)

        // Submit Gulf Arabic split phrase
        vm.handleIntent(ExpenseIntent.ParseManualSpeechText("فطور وكوفي 240 ريال 90 لسارة"))
        advanceUntilIdle()

        // Fix typo without reparse
        vm.handleIntent(ExpenseIntent.UpdatePendingRawText("فطور اجتماع الصباح مع سارة"))
        advanceUntilIdle()
        val pending = assertNotNull(vm.uiState.value.reviewSheetPendingBatch)
        val pendingItem = pending.items.single()
        assertEquals(240.0, pendingItem.amount)
        assertEquals("ر.س", pendingItem.currency)
        assertEquals(150.0, pendingItem.myShare)

        // Compress 3000x2000 PNG receipt
        val oversizedPng = createTestImageBytes(width = 3000, height = 2000, format = "png")
        val receiptUri = PlatformReceiptStorage.compressAndStoreReceiptBytes("t4_03_png", oversizedPng)
        assertNotNull(receiptUri)
        val decoded = ImageIO.read(File(receiptUri))
        assertEquals(1280, decoded.width)
        assertTrue(maxOf(decoded.width, decoded.height) <= 1280)

        vm.handleIntent(
            ExpenseIntent.ConfirmSplitBatch(
                pending.copy(items = listOf(pendingItem.copy(receiptPhotoPath = receiptUri, proofType = ProofType.RECEIPT_PHOTO)))
            )
        )
        advanceUntilIdle()

        val saved = diskStorage.getAllExpenses()
        assertEquals(2, saved.size)
        assertTrue(saved.all { it.receiptPhotoPath == receiptUri })
        assertEquals(150.0, vm.uiState.value.todayTotal)
        assertEquals(90.0, vm.uiState.value.receivablesTotalRemaining)

        // Export 5-sheet XLSX
        vm.handleIntent(ExpenseIntent.ExportReceivablesExcel)
        advanceUntilIdle()
        val exportPath = assertNotNull(vm.uiState.value.exportSuccessPath)
        createdExportPaths.add(exportPath)

        val xlsxBytes = File(exportPath).readBytes()
        assertEquals(0x50.toByte(), xlsxBytes[0])
        assertEquals(0x4B.toByte(), xlsxBytes[1])
        val workbookXml = assertNotNull(extractZipEntries(xlsxBytes)["xl/workbook.xml"])
        for (sheetName in listOf("الملخص", "المستحقات", "التسديدات", "كشوف الحساب", "الأعمار")) {
            assertTrue(workbookXml.contains(sheetName), "Missing sheet $sheetName")
        }
    }

    @Test
    fun t4_05_multiCurrencyIsolatedHouseholdAndLegacyPhase2Coexistence() = runTest(testDispatcher) {
        val now = Clock.System.now().toEpochMilliseconds()
        // 1. Seed storage with legacy Phase 2 JSON lacking recordType and splitGroupId
        val raqeemDir = File(tempHome, ".raqeem").apply { mkdirs() }
        File(raqeemDir, "expenses.json").writeText(
            """
            [
              {
                "id": "legacy_ils_1",
                "title": "غداء قديم",
                "amount": 100.0,
                "currency": "₪",
                "category": "DINING",
                "timestamp": $now,
                "payer": {"id": "self", "name": "أنا", "isCurrentUser": true},
                "split": {
                  "totalAmount": 100.0,
                  "payer": {"id": "self", "name": "أنا", "isCurrentUser": true},
                  "participants": [
                    {"id": "self", "name": "أنا", "isCurrentUser": true},
                    {"id": "أحمد", "name": "أحمد", "isCurrentUser": false}
                  ],
                  "amountPerPerson": 50.0,
                  "note": "قسمة قديمة",
                  "allocations": [
                    {
                      "id": "alloc_legacy_1",
                      "party": {"id": "أحمد", "name": "أحمد", "isCurrentUser": false},
                      "amount": 50.0,
                      "refNo": 1,
                      "settlements": [],
                      "note": "قديم"
                    }
                  ]
                },
                "proofType": "NONE",
                "rawSpokenText": "غداء قديم ب 100 شيكل",
                "myShare": 50.0
              }
            ]
            """.trimIndent()
        )

        val diskStorage = JvmPlatformExpenseStorage()
        val prefs = JvmE2ePreferences()
        val repo = LocalExpenseRepository(diskStorage, prefs)
        val vm = ExpenseViewModel(repo, prefs, LocalDialectExpenseParser())
        advanceUntilIdle()

        val initialAll = repo.getAllExpenses()
        assertEquals(1, initialAll.size)
        assertEquals(ExpenseRecordType.PERSONAL, initialAll.single().recordType)
        assertNull(initialAll.single().splitGroupId)

        // 2. Add Phase 3 JOD split (30.000 JOD: 10 personal, 20 خالد)
        val jodAlloc = Allocation("a_khaled", Payer("خالد", "خالد", false), 20.000)
        vm.handleIntent(
            ExpenseIntent.ConfirmSplitBatch(
                ExpenseBatch(
                    batchId = "b_jod",
                    items = listOf(
                        ExpenseItem(
                            id = "exp_jod",
                            title = "فطور عمان",
                            amount = 30.000,
                            currency = "د.أ",
                            category = ExpenseCategory.DINING,
                            timestamp = now,
                            payer = Payer("self", "أنا", true),
                            split = ExpenseSplit(30.000, Payer("self", "أنا", true), listOf(Payer("self", "أنا", true), jodAlloc.party), 10.000, allocations = listOf(jodAlloc)),
                            myShare = 10.000
                        )
                    ),
                    totalBatchAmount = 30.000,
                    createdAt = now
                )
            )
        )
        advanceUntilIdle()

        // 3. Add Phase 3 ILS split (80.0 ILS: 30 personal, 50 رامي)
        val ilsAlloc = Allocation("a_rami", Payer("رامي", "رامي", false), 50.0)
        vm.handleIntent(
            ExpenseIntent.ConfirmSplitBatch(
                ExpenseBatch(
                    batchId = "b_ils",
                    items = listOf(
                        ExpenseItem(
                            id = "exp_ils",
                            title = "مواصلات",
                            amount = 80.0,
                            currency = "₪",
                            category = ExpenseCategory.TRANSPORT,
                            timestamp = now,
                            payer = Payer("self", "أنا", true),
                            split = ExpenseSplit(80.0, Payer("self", "أنا", true), listOf(Payer("self", "أنا", true), ilsAlloc.party), 30.0, allocations = listOf(ilsAlloc)),
                            myShare = 30.0
                        )
                    ),
                    totalBatchAmount = 80.0,
                    createdAt = now
                )
            )
        )
        advanceUntilIdle()

        // Active currency is ₪ -> todayTotal = 50.0 (legacy) + 30.0 (new) = 80.0
        assertEquals(80.0, vm.uiState.value.todayTotal)
        val all = repo.getAllExpenses()
        assertEquals(100.0, ReceivablesLedger.getTotalRemaining(all, "₪"))
        assertEquals(20.000, ReceivablesLedger.getTotalRemaining(all, "د.أ"))
        assertTrue(LedgerIntegrityChecker.verify(all, Clock.System.now().toEpochMilliseconds()).isValid)
    }

    @Test
    fun t4_06_fullUiUxPolishDesignSystemAndOfflineComplianceWorkload() {
        // Aggregate end-to-end rubric verification across all R5 & R6 surfaces
        t1_f09_01_fixed64DpMicButtonUsesGraphicsLayerScaleNotLayoutMutation()
        t1_f09_02_hydraulicPressDownCompressionViaCollectIsPressedAsState()
        t1_f09_03_dampedAmplitudeRingsRenderStrictlyInDrawBehind()
        t1_f10_01_nullableDraggedIndexDefaultsNullAndTooltipDisplaysOnlyWhileDragging()
        t1_f10_02_onDragEndAndOnDragCancelClearDraggedIndexToNull()
        t1_f10_03_chartDragNeverFiltersOrMutatesExpenseList()
        t1_f11_01_exactColorAndHairlineBorderTokensWithoutStrayLiterals()
        t1_f11_02_cairoFontInheritanceAcrossTypographyAndBasicTextFields()
        t1_f11_03_globalRtlEnforcementInThemeAndManifest()
        t1_f11_04_zeroEmojisInUiChromeAcrossAllTargets()
        t1_f11_05_zeroNetworkDependenciesAndPermissionsAcrossCodeManifestAndGradle()
        t1_f12_05_multiTargetExpectActualSignaturesMatchedWithoutStubs()

        // Verify MainShell R5 mic guards (T2-F09-03 / T2-F09-04 UI side)
        val mainShell = sourceText("/feature/dashboard/ui/MainShell.kt")
        assertTrue(mainShell.contains("if (!state.isProcessing)"))
        assertTrue(mainShell.contains("val showRecordFab = (state.currentTab == MainTab.HOME || state.currentTab == MainTab.HISTORY) || state.isRecording"))
    }

    @Test
    fun t4_07_corruptReceiptRecoveryAtomicPersistenceAndColdRestartDurability() = runTest(testDispatcher) {
        // 1. Corrupt bytes rejected cleanly with 0 files written
        assertNull(PlatformReceiptStorage.compressAndStoreReceiptBytes("bad_rec", "CORRUPT".encodeToByteArray()))
        assertEquals(0, tempReceiptSandbox.listFiles().orEmpty().size)

        // 2. Retry with valid 1600x1200 JPEG
        val validJpeg = createTestImageBytes(width = 1600, height = 1200, format = "jpg")
        val uri = PlatformReceiptStorage.compressAndStoreReceiptBytes("valid_rec", validJpeg)
        assertNotNull(uri)
        assertTrue(PlatformReceiptStorage.receiptExists(uri))

        // 3. Split 200.0 ILS (80 personal, 70 سلمى, 50 نور) linking identical URI & persist atomically
        val storage1 = JvmPlatformExpenseStorage()
        val prefs1 = JvmE2ePreferences()
        val repo1 = LocalExpenseRepository(storage1, prefs1)
        val vm1 = ExpenseViewModel(repo1, prefs1, LocalDialectExpenseParser())
        advanceUntilIdle()

        val now = Clock.System.now().toEpochMilliseconds()
        val aSalma = Allocation("a_salma", Payer("سلمى", "سلمى", false), 70.0)
        val aNour = Allocation("a_nour", Payer("نور", "نور", false), 50.0)
        val batch = ExpenseBatch(
            batchId = "b_restart",
            items = listOf(
                ExpenseItem(
                    id = "exp_restart",
                    title = "تسوق مشترك",
                    amount = 200.0,
                    currency = "₪",
                    category = ExpenseCategory.GROCERIES,
                    timestamp = now,
                    payer = Payer("self", "أنا", true),
                    split = ExpenseSplit(200.0, Payer("self", "أنا", true), listOf(Payer("self", "أنا", true), aSalma.party, aNour.party), 80.0, allocations = listOf(aSalma, aNour)),
                    proofType = ProofType.RECEIPT_PHOTO,
                    myShare = 80.0,
                    receiptPhotoPath = uri
                )
            ),
            totalBatchAmount = 200.0,
            createdAt = now
        )
        vm1.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val raqeemDir = File(tempHome, ".raqeem")
        assertFalse(raqeemDir.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
        assertEquals(1, tempReceiptSandbox.listFiles().orEmpty().size)

        // 4. Simulate cold restart with fresh JvmPlatformExpenseStorage, Repository & ViewModel
        val storage2 = JvmPlatformExpenseStorage()
        val prefs2 = JvmE2ePreferences()
        val repo2 = LocalExpenseRepository(storage2, prefs2)
        val vm2 = ExpenseViewModel(repo2, prefs2, LocalDialectExpenseParser())
        advanceUntilIdle()

        assertEquals(1, vm2.uiState.value.recentExpenses.size)
        assertEquals(80.0, vm2.uiState.value.recentExpenses.single().amount)
        assertEquals(2, vm2.uiState.value.receivableExpenses.size)
        assertEquals(120.0, vm2.uiState.value.receivablesTotalRemaining)
        assertTrue(
            (vm2.uiState.value.recentExpenses + vm2.uiState.value.receivableExpenses)
                .all { it.receiptPhotoPath == uri }
        )

        // 5. Thumbnail load & clean receipt deletion
        val thumb = PlatformReceiptStorage.loadReceiptThumbnail(uri, maxDimensionPx = 512)
        assertNotNull(thumb)
        assertTrue(maxOf(thumb.width, thumb.height) <= 512)
        assertTrue(PlatformReceiptStorage.deleteReceipt(uri))
        assertFalse(PlatformReceiptStorage.receiptExists(uri))
    }
}
