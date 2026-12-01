package org.mohtech.app.e2e

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.TimeZone
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.mohtech.app.ai.nlp.LocalDialectExpenseParser
import org.mohtech.app.ai.whisper.FakeAudioRecorder
import org.mohtech.app.ai.whisper.FakeTranscriber
import org.mohtech.app.ai.whisper.SpeechError
import org.mohtech.app.ai.whisper.generateSyntheticSpeechPcm
import org.mohtech.app.core.ui.buildTickerCharSlots
import org.mohtech.app.core.ui.formatCurrencyAmount
import org.mohtech.app.core.ui.formatTickerAmount
import org.mohtech.app.data.accounting.ExpenseSplitSplitter
import org.mohtech.app.data.accounting.LedgerIntegrityChecker
import org.mohtech.app.data.accounting.Money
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
import org.mohtech.app.data.storage.PlatformExpenseStorage
import org.mohtech.app.feature.dashboard.ExpenseEffect
import org.mohtech.app.feature.dashboard.ExpenseIntent
import org.mohtech.app.feature.dashboard.ExpenseUiState
import org.mohtech.app.feature.dashboard.ExpenseViewModel
import org.mohtech.app.feature.dashboard.FakeVoiceEngine
import org.mohtech.app.feature.dashboard.MainTab
import org.mohtech.app.feature.dashboard.MessageKind
import org.mohtech.app.feature.dashboard.ProcessingStage
import org.mohtech.app.feature.dashboard.ui.AllocationDraft
import org.mohtech.app.feature.dashboard.ui.ConfirmedDraftItem
import org.mohtech.app.feature.dashboard.ui.ExpenseItemDraft
import org.mohtech.app.feature.dashboard.ui.applyBillTotalInput
import org.mohtech.app.feature.dashboard.ui.applyPartyShareInput
import org.mohtech.app.feature.dashboard.ui.buildConfirmedBatch
import org.mohtech.app.feature.dashboard.ui.buildSplitBarSegments
import org.mohtech.app.feature.dashboard.ui.calculateWeeklySpending
import org.mohtech.app.feature.dashboard.ui.clampVoiceAmplitude
import org.mohtech.app.feature.dashboard.ui.parseLocalizedAmount
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Isolated ID-deduplicating in-memory storage double for Phase 3 E2E tests.
 */
class E2eExpenseStorage : PlatformExpenseStorage {
    private val itemsById = linkedMapOf<String, ExpenseItem>()

    override suspend fun saveExpense(item: ExpenseItem) {
        itemsById[item.id] = item
    }

    override suspend fun saveAll(items: List<ExpenseItem>) {
        for (item in items) {
            itemsById[item.id] = item
        }
    }

    override suspend fun getAllExpenses(): List<ExpenseItem> =
        itemsById.values.sortedByDescending { it.timestamp }

    override suspend fun deleteExpense(id: String) {
        itemsById.remove(id)
    }

    override suspend fun clearAll() {
        itemsById.clear()
    }
}

/**
 * Isolated in-memory preferences double supporting currency, weekly budget, and weekStartDay.
 */
class E2eAppPreferences : AppPreferences {
    private var onboardingDone = false
    private var currency = "₪"
    private var weeklyBudget = 0.0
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
 * Phase3WorkflowE2eTest:
 * Requirement-driven, opaque-box Tiers 1–4 E2E tests covering all portable commonTest (CT & UIT) scenarios
 * across F1–F12.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Phase3WorkflowE2eTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var storage: E2eExpenseStorage
    private lateinit var preferences: E2eAppPreferences
    private lateinit var repository: LocalExpenseRepository
    private lateinit var parser: LocalDialectExpenseParser
    private lateinit var fakeVoiceEngine: FakeVoiceEngine
    private lateinit var viewModel: ExpenseViewModel

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        storage = E2eExpenseStorage()
        preferences = E2eAppPreferences()
        repository = LocalExpenseRepository(storage, preferences)
        parser = LocalDialectExpenseParser()
        fakeVoiceEngine = FakeVoiceEngine(available = true)
        viewModel = ExpenseViewModel(repository, preferences, parser, fakeVoiceEngine)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createCanonical3WayBatch(
        now: Long,
        receiptUri: String? = null,
        rawText: String = "مية شيكل ثلاثين إلي وأربعين للبيت وثلاثين لأخوي"
    ): ExpenseBatch {
        val allocBeit = Allocation(
            id = "alloc_beit_$now",
            party = Payer(id = "البيت", name = "البيت", isCurrentUser = false),
            amount = 40.0,
            note = "مخصص لـ البيت"
        )
        val allocBrother = Allocation(
            id = "alloc_brother_$now",
            party = Payer(id = "أخيك", name = "أخيك", isCurrentUser = false),
            amount = 30.0,
            note = "مخصص لـ أخيك"
        )
        val item = ExpenseItem(
            id = "exp_bill_$now",
            title = "عشاء البيت",
            amount = 100.0,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = now,
            payer = Payer("self", "أنا", true),
            split = ExpenseSplit(
                totalAmount = 100.0,
                payer = Payer("self", "أنا", true),
                participants = listOf(
                    Payer("self", "أنا", true),
                    allocBeit.party,
                    allocBrother.party
                ),
                amountPerPerson = 30.0,
                note = "توزيع مستحقات",
                allocations = listOf(allocBeit, allocBrother)
            ),
            proofType = if (receiptUri != null) ProofType.RECEIPT_PHOTO else ProofType.NONE,
            rawSpokenText = rawText,
            myShare = 30.0,
            receiptPhotoPath = receiptUri
        )
        return ExpenseBatch(
            batchId = "batch_bill_$now",
            items = listOf(item),
            totalBatchAmount = 100.0,
            createdAt = now
        )
    }

    // =========================================================================
    // TIER 1 — Isolated Feature Coverage (CT & UIT)
    // =========================================================================

    // ── F1: Editable Voice-Parsed Text (MVI) ─────────────────────────────────

    @Test
    fun t1_f01_01_directEditUpdatesRawTextWithoutReparse() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين ب 50 شيكل"))
        advanceUntilIdle()

        val initialItem = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch?.items?.firstOrNull())
        assertEquals(50.0, initialItem.amount)
        assertEquals(ExpenseCategory.TRANSPORT, initialItem.category)

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("بنزين المحطة ب 50 شيكل"))
        advanceUntilIdle()

        val updatedItem = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch?.items?.firstOrNull())
        assertEquals("بنزين المحطة ب 50 شيكل", updatedItem.rawSpokenText)
        assertEquals(50.0, updatedItem.amount)
        assertEquals(initialItem.title, updatedItem.title)
        assertEquals(ExpenseCategory.TRANSPORT, updatedItem.category)
    }

    @Test
    fun t1_f01_02_changingAmountAndCategoryWordingViaUpdatePendingRawTextDoesNotAlterParsedFields() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة بعشرة شيكل"))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("عشاء بميتين شيكل"))
        advanceUntilIdle()

        val batch = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        assertEquals(1, batch.items.size)
        val item = batch.items.first()
        assertEquals("عشاء بميتين شيكل", item.rawSpokenText)
        assertEquals(10.0, item.amount)
        assertEquals(ExpenseCategory.DINING, item.category)
    }

    @Test
    fun t1_f01_03_explicitReparsePendingTextUpdatesParsedItems() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين ب 50 شيكل"))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("فطور ب 35 شيكل"))
        advanceUntilIdle()
        assertEquals(50.0, viewModel.uiState.value.reviewSheetPendingBatch?.items?.first()?.amount)

        viewModel.handleIntent(ExpenseIntent.ReparsePendingText("فطور ب 35 شيكل"))
        advanceUntilIdle()

        val reparsed = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch?.items?.firstOrNull())
        assertEquals(35.0, reparsed.amount)
        assertEquals(ExpenseCategory.DINING, reparsed.category)
        assertEquals("فطور ب 35 شيكل", reparsed.rawSpokenText)
    }

    @Test
    fun t1_f01_04_explicitReparsePendingTextPreservesExistingReceiptPhotoPath() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة بعشرة شيكل"))
        advanceUntilIdle()

        val originalBatch = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        val batchWithReceipt = originalBatch.copy(
            items = originalBatch.items.map {
                it.copy(receiptPhotoPath = "sandbox://receipts/r1.jpg", proofType = ProofType.RECEIPT_PHOTO)
            }
        )
        // Load edited batch back into review sheet via EditExpense
        viewModel.handleIntent(ExpenseIntent.EditExpense(batchWithReceipt.items.first()))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.ReparsePendingText("غداء ب 80 شيكل"))
        advanceUntilIdle()

        val items = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch?.items)
        assertTrue(items.isNotEmpty())
        assertTrue(items.all { it.receiptPhotoPath == "sandbox://receipts/r1.jpg" })
        assertEquals(80.0, items.first().amount)
    }

    @Test
    fun t1_f01_05_confirmingAfterUpdatePendingRawTextPersistsEditedSpokenText() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين ب 50 شيكل"))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("ملاحظة مخصصة: بنزين سفر"))
        advanceUntilIdle()

        val pendingBatch = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(pendingBatch))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(1, saved.size)
        assertEquals("ملاحظة مخصصة: بنزين سفر", saved.first().rawSpokenText)
        assertEquals(50.0, saved.first().amount)
        assertEquals(ExpenseCategory.TRANSPORT, saved.first().category)
    }

    // ── F2: Editable Voice-Parsed Text (UI State / MVI portions) ─────────────

    @Test
    fun t1_f02_04_draftOpenedViaOpenDraftReviewSheetSupportsDirectRawTextEditing() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.OpenDraftReviewSheet("ملاحظة مبدئية"))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("ملاحظة معدلة"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(ProcessingStage.IDLE, state.processingStage)
        assertEquals("ملاحظة معدلة", state.reviewSheetPendingBatch?.items?.firstOrNull()?.rawSpokenText)
    }

    @Test
    fun t1_f02_05_editingAlreadySavedExpenseUpdatesRawSpokenTextWithoutDuplicates() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة بعشرة شيكل"))
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(viewModel.uiState.value.reviewSheetPendingBatch!!))
        advanceUntilIdle()

        val savedItem = repository.getAllExpenses().single()
        viewModel.handleIntent(ExpenseIntent.EditExpense(savedItem))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("نص محدث بعد الحفظ"))
        advanceUntilIdle()

        val editedBatch = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(editedBatch))
        advanceUntilIdle()

        val allSaved = repository.getAllExpenses()
        assertEquals(1, allSaved.size)
        assertEquals(savedItem.id, allSaved.first().id)
        assertEquals("نص محدث بعد الحفظ", allSaved.first().rawSpokenText)
    }

    // ── F4: Single-File Receipt URI Linking ──────────────────────────────────

    @Test
    fun t1_f04_01_singleUriSharedAcrossPersonalAndReceivablesOnSplit() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val uri = "file:///sandbox/receipts/rec_100.jpg"
        val batch = createCanonical3WayBatch(now = now, receiptUri = uri)

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(3, saved.size)
        assertTrue(saved.all { it.receiptPhotoPath == uri })
        assertEquals(1, saved.count { it.recordType == ExpenseRecordType.PERSONAL })
        assertEquals(2, saved.count { it.recordType == ExpenseRecordType.RECEIVABLE })
    }

    @Test
    fun t1_f04_03_jsonSerializationStoresUriStringOnlyZeroBinaryBloat() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val uri = "file:///sandbox/receipts/bill_shared.jpg"
        val batch = createCanonical3WayBatch(now = now, receiptUri = uri)

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        val exportedJson = repository.exportJson(saved)
        assertTrue(exportedJson.length < 4096, "Expected compact metadata JSON, got ${exportedJson.length} chars")
        assertTrue(exportedJson.contains("\"receiptPhotoPath\":\"$uri\""))
        assertFalse(exportedJson.contains("data:image"))

        val roundTripped = Json.decodeFromString<List<ExpenseItem>>(exportedJson)
        assertEquals(saved, roundTripped)
    }

    // ── F5: Programmatic Record Splitting ────────────────────────────────────

    @Test
    fun t1_f05_01_canonical100Ils3WaySplitProduces1PersonalAnd2Receivables() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val batch = createCanonical3WayBatch(now = now)

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(3, saved.size)

        val groupIds = saved.map { it.splitGroupId }.distinct()
        assertEquals(1, groupIds.size)
        assertNotNull(groupIds.single())

        val personal = saved.single { it.recordType == ExpenseRecordType.PERSONAL }
        assertEquals(30.0, personal.amount)
        assertNull(personal.myShare)
        assertNull(personal.split)
        assertEquals(30.0, personal.effectiveAmount)

        val receivables = saved.filter { it.recordType == ExpenseRecordType.RECEIVABLE }
        assertEquals(2, receivables.size)
        val beit = receivables.single { it.split?.allocations?.singleOrNull()?.party?.name == "البيت" }
        val brother = receivables.single { it.split?.allocations?.singleOrNull()?.party?.name == "أخيك" }
        assertEquals(40.0, beit.amount)
        assertEquals(0.0, beit.myShare)
        assertEquals(0.0, beit.effectiveAmount)
        assertEquals(30.0, brother.amount)
        assertEquals(0.0, brother.myShare)
        assertEquals(0.0, brother.effectiveAmount)
    }

    @Test
    fun t1_f05_02_independentSettlementOf1PartyLeavesOtherPartyOpen() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val batch = createCanonical3WayBatch(now = now)

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val brotherExpense = viewModel.uiState.value.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "أخيك" }
        val brotherAlloc = brotherExpense.split!!.allocations.single()

        viewModel.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = brotherExpense.id,
                allocationId = brotherAlloc.id,
                amount = 30.0,
                settledAt = Clock.System.now().toEpochMilliseconds(),
                note = "سداد كامل"
            )
        )
        advanceUntilIdle()

        val computations = ReceivablesLedger.getAllocationComputations(viewModel.uiState.value.receivableExpenses)
        val brotherComp = computations.single { it.party.name == "أخيك" }
        val beitComp = computations.single { it.party.name == "البيت" }

        assertEquals(DebtStatus.SETTLED, brotherComp.status)
        assertEquals(0.0, brotherComp.remainingAmount)
        assertEquals(DebtStatus.OPEN, beitComp.status)
        assertEquals(40.0, beitComp.remainingAmount)
        assertEquals(40.0, viewModel.uiState.value.receivablesTotalRemaining)
        assertEquals(30.0, viewModel.uiState.value.todayTotal)
    }

    @Test
    fun t1_f05_03_recentExpensesExcludesReceivablesWhileReceivableExpensesTracksThem() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val batch = createCanonical3WayBatch(now = now)

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.recentExpenses.size)
        assertEquals(ExpenseRecordType.PERSONAL, state.recentExpenses.single().recordType)
        assertEquals(2, state.receivableExpenses.size)
        assertTrue(state.receivableExpenses.all { it.recordType == ExpenseRecordType.RECEIVABLE })
        assertEquals(30.0, state.todayTotal)
        assertEquals(70.0, state.receivablesTotalRemaining)
    }

    @Test
    fun t1_f05_04_nonSplitPersonalItemInConfirmSplitBatchSavesSinglePersonalItem() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين ب 50 شيكل"))
        advanceUntilIdle()

        val batch = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(1, saved.size)
        val item = saved.single()
        assertEquals(ExpenseRecordType.PERSONAL, item.recordType)
        assertEquals(50.0, item.amount)
        assertEquals(50.0, item.effectiveAmount)
        assertNull(item.splitGroupId)
    }

    @Test
    fun t1_f05_05_legacyConfirmBatchBehaviorRemainsIntactAndLedgerValid() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("عشاء بستين شيكل بيني وبين أحمد"))
        advanceUntilIdle()

        val legacyBatch = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(legacyBatch))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(1, saved.size)
        assertEquals(ExpenseRecordType.PERSONAL, saved.single().recordType)
        assertEquals(30.0, saved.single().effectiveAmount)
        assertEquals(30.0, viewModel.uiState.value.todayTotal)
        assertEquals(30.0, viewModel.uiState.value.receivablesTotalRemaining)

        // Add a Phase 3 split batch alongside legacy record and audit combined ledger
        val now = Clock.System.now().toEpochMilliseconds()
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(createCanonical3WayBatch(now)))
        advanceUntilIdle()

        val integrity = LedgerIntegrityChecker.verify(repository.getAllExpenses(), now)
        assertTrue(integrity.isValid, "Integrity errors: ${integrity.errors}")
    }

    // ── F6: Auto-Balancing Split Calculation & Clamping ──────────────────────

    @Test
    fun t1_f06_01_autoBalanceComputesPersonalShareInRealTime() {
        val summary = SplitCalculator.computeAutoBalancedSplit(
            totalAmount = 100.0,
            currency = "₪",
            partyShares = listOf(40.0, 30.0)
        )
        assertEquals(30.0, summary.personalShare)
        assertEquals(0.30f, summary.personalRatio, 0.001f)
        assertEquals(2, summary.partyRatios.size)
        assertEquals(0.40f, summary.partyRatios[0], 0.001f)
        assertEquals(0.30f, summary.partyRatios[1], 0.001f)

        val totalMinor = Money.doubleToMinor(summary.personalShare, "₪") +
            summary.partyShares.sumOf { Money.doubleToMinor(it, "₪") }
        assertEquals(10000L, totalMinor)
    }

    @Test
    fun t1_f06_02_clampPartyShareClampsExceedingRequest() {
        val result = SplitCalculator.clampPartyShare(
            totalAmount = 100.0,
            currency = "₪",
            otherPartyShares = listOf(60.0),
            requestedAmount = 55.0
        )
        assertTrue(result.wasClamped)
        assertEquals(40.0, result.clampedAmount)
        assertEquals(40.0, result.maxAllowed)
    }

    @Test
    fun t1_f06_03_clampPartyShareAcceptsValidNonExceedingAmount() {
        val result = SplitCalculator.clampPartyShare(
            totalAmount = 100.0,
            currency = "₪",
            otherPartyShares = listOf(40.0),
            requestedAmount = 30.0
        )
        assertFalse(result.wasClamped)
        assertEquals(30.0, result.clampedAmount)
        assertEquals(60.0, result.maxAllowed)
    }

    @Test
    fun t1_f06_04_shrinkingTotalBillClampsPartySharesDeterministically() {
        val clamped = SplitCalculator.clampSharesToTotal(
            totalAmount = 70.0,
            currency = "₪",
            partyShares = listOf(40.0, 50.0)
        )
        val sumMinor = clamped.sumOf { Money.doubleToMinor(it, "₪") }
        assertTrue(sumMinor <= 7000L)
        assertEquals(listOf(40.0, 30.0), clamped)
        assertTrue(clamped.all { it >= 0.0 })

        val summary = SplitCalculator.computeAutoBalancedSplit(70.0, "₪", clamped)
        assertTrue(summary.personalShare >= 0.0)
        assertEquals(0.0, summary.personalShare)
    }

    @Test
    fun t1_f06_05_threeDecimalJodPrecisionInSplitCalculator() {
        val summary = SplitCalculator.computeAutoBalancedSplit(
            totalAmount = 10.000,
            currency = "د.أ",
            partyShares = listOf(3.333, 3.333)
        )
        assertEquals(3.334, summary.personalShare)
        val totalRatio = summary.personalRatio + summary.partyRatios.sum()
        assertEquals(1.0f, totalRatio, 0.001f)
    }

    // ── F7: Auto-Balancing Split Bar UX (UIT) ────────────────────────────────

    @Test
    fun t1_f07_05_draftStateUpdatesPersonalShareImmediatelyAsPartySharesChange() {
        val draft = ExpenseItemDraft(
            originalId = "exp_draft_1",
            currency = "₪",
            initialTitle = "عشاء",
            initialAmountStr = "120",
            initialCategory = ExpenseCategory.DINING,
            initialPayer = Payer("self", "أنا", true),
            initialAllocations = listOf(
                AllocationDraft(id = "a1", partyName = "البيت", amountStr = "45"),
                AllocationDraft(id = "a2", partyName = "أحمد", amountStr = "25")
            )
        )
        assertEquals(50.0, draft.myShare)
        assertEquals(70.0, draft.sumAllocations)
        assertFalse(draft.isOverAllocated)
    }

    // ── F8: Rolling Counters (CT) ────────────────────────────────────────────

    @Test
    fun t1_f08_05_viewModelNumericTotalsUpdateMonotonicallyOnConfirmAndDelete() = runTest(testDispatcher) {
        advanceUntilIdle()
        assertEquals(0.0, viewModel.uiState.value.todayTotal)

        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين ب 50 شيكل"))
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(viewModel.uiState.value.reviewSheetPendingBatch!!))
        advanceUntilIdle()
        assertEquals(50.0, viewModel.uiState.value.todayTotal)

        val fiftyId = viewModel.uiState.value.recentExpenses.single().id

        val now = Clock.System.now().toEpochMilliseconds()
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(createCanonical3WayBatch(now)))
        advanceUntilIdle()
        assertEquals(80.0, viewModel.uiState.value.todayTotal)

        viewModel.handleIntent(ExpenseIntent.DeleteExpense(fiftyId))
        advanceUntilIdle()
        assertEquals(30.0, viewModel.uiState.value.todayTotal)
    }

    // ── F9: Hydraulic Microphone Button (CT) ─────────────────────────────────

    @Test
    fun t1_f09_05_amplitudePropagationTracksAndResetsToZeroOnStop() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber(transcribeResultText = "قهوة بعشرة شيكل")
        val fakeRecorder = FakeAudioRecorder(recordedPcm = generateSyntheticSpeechPcm())
        val whisperVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        advanceUntilIdle()

        whisperVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertTrue(whisperVm.uiState.value.isRecording)

        fakeRecorder.emitAmplitude(0.25f)
        assertEquals(0.25f, whisperVm.uiState.value.recordingAmplitude)

        fakeRecorder.emitAmplitude(0.85f)
        assertEquals(0.85f, whisperVm.uiState.value.recordingAmplitude)

        whisperVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        assertFalse(whisperVm.uiState.value.isRecording)
        assertEquals(0.0f, whisperVm.uiState.value.recordingAmplitude)
    }

    // ── F10: Chart Drag-Only Point Inspection (CT) ───────────────────────────

    @Test
    fun t1_f10_05_weeklyBarDataExcludesReceivableSpending() {
        val fixedNow = Instant.fromEpochMilliseconds(1_740_000_000_000L) // deterministic instant
        val personal = ExpenseItem(
            id = "p1",
            title = "غداء",
            amount = 40.0,
            category = ExpenseCategory.DINING,
            timestamp = fixedNow.toEpochMilliseconds(),
            recordType = ExpenseRecordType.PERSONAL
        )
        val receivable = ExpenseItem(
            id = "r1",
            title = "غداء",
            amount = 60.0,
            category = ExpenseCategory.DINING,
            timestamp = fixedNow.toEpochMilliseconds(),
            myShare = 0.0,
            recordType = ExpenseRecordType.RECEIVABLE
        )

        val days = calculateWeeklySpending(
            expenses = listOf(personal, receivable),
            weeklyBudget = 500.0,
            weekStartDayIso = 6,
            timeZone = TimeZone.UTC,
            nowInstant = fixedNow
        )

        assertEquals(7, days.size)
        val todayBar = days.single { it.isToday }
        assertEquals(40.0, todayBar.totalAmount)
    }

    // ── F12: Regression & Deterministic E2E Execution (CT) ───────────────────

    @Test
    fun t1_f12_01_baselineContractsAndOnboardingFlowRemainIntact() = runTest(testDispatcher) {
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isOnboardingDone)

        viewModel.handleIntent(ExpenseIntent.CompleteOnboarding)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isOnboardingDone)

        // Verify baseline dialect parser, receivables ledger, and MVI flow together
        val parsed = parser.parseSpokenText("عشاء بستين شيكل بيني وبين أحمد", "₪", Clock.System.now().toEpochMilliseconds())
        assertEquals(1, parsed.items.size)
        assertEquals(30.0, parsed.items.single().myShare)
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(parsed))
        advanceUntilIdle()

        assertEquals(30.0, viewModel.uiState.value.todayTotal)
        assertEquals(30.0, ReceivablesLedger.getTotalRemaining(repository.getAllExpenses(), "₪"))
    }

    @Test
    fun t1_f12_03_phase3WorkflowRunsDeterministicallyWithInjectedTimestamps() = runTest(testDispatcher) {
        advanceUntilIdle()
        val fixedTs = 1_740_100_000_000L
        val splitItems = ExpenseSplitSplitter.splitBatch(
            batch = createCanonical3WayBatch(now = fixedTs),
            nowEpochMs = fixedTs
        )
        assertEquals(3, splitItems.size)
        assertTrue(splitItems.all { it.timestamp == fixedTs })
        assertTrue(LedgerIntegrityChecker.verify(splitItems, fixedTs).isValid)

        val workbookBytes = org.mohtech.app.feature.reports.XlsxWriter.writeReceivablesWorkbook(splitItems, fixedTs)
        assertTrue(workbookBytes.size > 500)
        assertEquals(0x50.toByte(), workbookBytes[0]) // 'P'
        assertEquals(0x4B.toByte(), workbookBytes[1]) // 'K'
    }

    // =========================================================================
    // TIER 2 — Boundary, Edge & Negative Cases (CT & UIT)
    // =========================================================================

    // ── F1 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f01_01_clearingRawSpokenTextToEmptyKeepsSheetOpenAndParsedFieldsIntact() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة بعشرة شيكل"))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText(""))
        advanceUntilIdle()

        val batch = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        assertEquals("", batch.items.first().rawSpokenText)
        assertEquals(10.0, batch.items.first().amount)
        assertEquals(ExpenseCategory.DINING, batch.items.first().category)
    }

    @Test
    fun t2_f01_02_whitespaceOnlyUpdatePendingRawTextPreservedVerbatim() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة بعشرة شيكل"))
        advanceUntilIdle()

        val ws = "   \n\t  "
        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText(ws))
        advanceUntilIdle()

        val item = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch?.items?.firstOrNull())
        assertEquals(ws, item.rawSpokenText)
        assertEquals(10.0, item.amount)
    }

    @Test
    fun t2_f01_03_updatePendingRawTextWhenReviewSheetPendingBatchIsNullSafelyNoOps() = runTest(testDispatcher) {
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.reviewSheetPendingBatch)

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("نص عشوائي"))
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.reviewSheetPendingBatch)
        assertTrue(viewModel.uiState.value.recentExpenses.isEmpty())
    }

    @Test
    fun t2_f01_04_reparsePendingTextBlankIsSafeNoOpAndPreservesReceipt() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val itemWithReceipt = ExpenseItem(
            id = "exp_blank_reparse",
            title = "غداء",
            amount = 45.0,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = now,
            rawSpokenText = "غداء ب 45 شيكل",
            receiptPhotoPath = "sandbox://receipts/keep_me.jpg",
            proofType = ProofType.RECEIPT_PHOTO
        )
        viewModel.handleIntent(ExpenseIntent.EditExpense(itemWithReceipt))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText(""))
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ReparsePendingText(""))
        advanceUntilIdle()

        val pending = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        assertEquals("sandbox://receipts/keep_me.jpg", pending.items.first().receiptPhotoPath)
        assertEquals(45.0, pending.items.first().amount)
    }

    @Test
    fun t2_f01_05_long1000CharArabicWithDiacriticsRoundTripsWithoutTruncation() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة بعشرة شيكل"))
        advanceUntilIdle()

        val longText = "مَصْرُوفُ قَهْوَةٍ مُخْتَصَّةٍ — ".repeat(40).take(1000)
        assertEquals(1000, longText.length)

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText(longText))
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(viewModel.uiState.value.reviewSheetPendingBatch!!))
        advanceUntilIdle()

        val exportedJson = repository.exportJson(repository.getAllExpenses())
        val decoded = Json.decodeFromString<List<ExpenseItem>>(exportedJson)
        assertEquals(longText, decoded.single().rawSpokenText)
    }

    // ── F2 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f02_02_togglingEditWithoutReparsePreservesDraftFieldsAndSavesEditedRawText() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.OpenDraftReviewSheet("عشاء"))
        advanceUntilIdle()

        val draftBatch = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        val updatedDraftBatch = draftBatch.copy(
            items = listOf(draftBatch.items.first().copy(title = "عشاء عائلي", amount = 55.0))
        )
        viewModel.handleIntent(ExpenseIntent.EditExpense(updatedDraftBatch.items.first()))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("بنزين 999"))
        advanceUntilIdle()

        val toConfirm = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(toConfirm))
        advanceUntilIdle()

        val saved = repository.getAllExpenses().single()
        assertEquals("عشاء عائلي", saved.title)
        assertEquals(55.0, saved.amount)
        assertEquals("بنزين 999", saved.rawSpokenText)
    }

    @Test
    fun t2_f02_04_multiItemBatchDeleteOneItemRetainsEditedRawTextOnRemainingItem() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين 50 وقهوة 15"))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("بنزين 50 وقهوة 15 - تم حذف القهوة"))
        advanceUntilIdle()

        val pending = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        assertEquals(2, pending.items.size)
        val remainingOnly = pending.copy(
            items = listOf(pending.items.first()),
            totalBatchAmount = pending.items.first().amount
        )

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(remainingOnly))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(1, saved.size)
        assertEquals("بنزين 50 وقهوة 15 - تم حذف القهوة", saved.single().rawSpokenText)
        assertEquals(50.0, saved.single().amount)
    }

    @Test
    fun t2_f02_05_editingRawTextOnBankSmsBatchPreservesBankSmsProofAndDetails() = runTest(testDispatcher) {
        advanceUntilIdle()
        val sms = "حركات بطاقة: تم شراء بمبلغ 150.00 ILS في سوبرماركت برافو"
        viewModel.handleIntent(ExpenseIntent.ParseBankSms(sms))
        advanceUntilIdle()

        val initial = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch?.items?.firstOrNull())
        assertEquals(ProofType.BANK_SMS, initial.proofType)
        assertNotNull(initial.proofDetails)

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("شراء بطاقة - تم التوضيح"))
        advanceUntilIdle()

        val updated = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch?.items?.firstOrNull())
        assertEquals("شراء بطاقة - تم التوضيح", updated.rawSpokenText)
        assertEquals(ProofType.BANK_SMS, updated.proofType)
        assertEquals(initial.proofDetails, updated.proofDetails)
    }

    // ── F4 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f04_01_removingReceiptBeforeConfirmClearsUriOnAllSpawnedRecords() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val initialBatch = createCanonical3WayBatch(now = now, receiptUri = "sandbox://receipts/tmp.jpg")
        val clearedBatch = initialBatch.copy(
            items = initialBatch.items.map {
                it.copy(receiptPhotoPath = null, proofType = ProofType.NONE)
            }
        )

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(clearedBatch))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(3, saved.size)
        assertTrue(saved.all { it.receiptPhotoPath == null })
        assertTrue(saved.all { it.proofType == ProofType.NONE })
    }

    @Test
    fun t2_f04_02_tenPartySplitBillSharesSingleUriWithoutDuplication() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val uri = "sandbox://receipts/ten_party.jpg"
        val allocs = (1..10).map { i ->
            Allocation(
                id = "alloc_p$i",
                party = Payer("p_$i", "طرف_$i", false),
                amount = 90.0
            )
        }
        val item = ExpenseItem(
            id = "exp_10party",
            title = "رحلة جماعية",
            amount = 1000.0,
            currency = "₪",
            category = ExpenseCategory.GENERAL,
            timestamp = now,
            payer = Payer("self", "أنا", true),
            split = ExpenseSplit(
                totalAmount = 1000.0,
                payer = Payer("self", "أنا", true),
                participants = listOf(Payer("self", "أنا", true)) + allocs.map { it.party },
                amountPerPerson = 100.0,
                allocations = allocs
            ),
            proofType = ProofType.RECEIPT_PHOTO,
            myShare = 100.0,
            receiptPhotoPath = uri
        )

        viewModel.handleIntent(
            ExpenseIntent.ConfirmSplitBatch(ExpenseBatch("b_10p", listOf(item), 1000.0, now))
        )
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(11, saved.size)
        assertEquals(1, saved.count { it.recordType == ExpenseRecordType.PERSONAL })
        assertEquals(10, saved.count { it.recordType == ExpenseRecordType.RECEIVABLE })
        assertTrue(saved.all { it.receiptPhotoPath == uri })
    }

    @Test
    fun t2_f04_03_zeroPersonalShareStillLinksReceiptUriOnAllReceivableRecords() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val uri = "sandbox://receipts/zero_personal.jpg"
        val ali = Allocation(id = "a_ali", party = Payer("علي", "علي", false), amount = 60.0)
        val omar = Allocation(id = "a_omar", party = Payer("عمر", "عمر", false), amount = 40.0)
        val item = ExpenseItem(
            id = "exp_zp",
            title = "دفع بالنيابة",
            amount = 100.0,
            currency = "₪",
            category = ExpenseCategory.GENERAL,
            timestamp = now,
            payer = Payer("self", "أنا", true),
            split = ExpenseSplit(
                totalAmount = 100.0,
                payer = Payer("self", "أنا", true),
                participants = listOf(Payer("self", "أنا", true), ali.party, omar.party),
                amountPerPerson = 0.0,
                allocations = listOf(ali, omar)
            ),
            proofType = ProofType.RECEIPT_PHOTO,
            myShare = 0.0,
            receiptPhotoPath = uri
        )

        viewModel.handleIntent(
            ExpenseIntent.ConfirmSplitBatch(ExpenseBatch("b_zp", listOf(item), 100.0, now))
        )
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(2, saved.size)
        assertTrue(saved.all { it.recordType == ExpenseRecordType.RECEIVABLE })
        assertTrue(saved.all { it.receiptPhotoPath == uri })
        assertEquals(0.0, viewModel.uiState.value.todayTotal)
    }

    @Test
    fun t2_f04_05_nullReceiptAttachmentSucceedsWithProofTypeNone() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val batch = createCanonical3WayBatch(now = now, receiptUri = null)

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(3, saved.size)
        assertTrue(saved.all { it.receiptPhotoPath == null })
        assertTrue(saved.all { it.proofType == ProofType.NONE })
    }

    // ── F5 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f05_01_zeroPersonalShareCreatesOnlyReceivableRecord() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val alloc = Allocation(id = "a_ahmad", party = Payer("أحمد", "أحمد", false), amount = 100.0)
        val item = ExpenseItem(
            id = "exp_zpers",
            title = "سداد عن أحمد",
            amount = 100.0,
            currency = "₪",
            category = ExpenseCategory.GENERAL,
            timestamp = now,
            payer = Payer("self", "أنا", true),
            split = ExpenseSplit(
                totalAmount = 100.0,
                payer = Payer("self", "أنا", true),
                participants = listOf(alloc.party),
                amountPerPerson = 0.0,
                allocations = listOf(alloc)
            ),
            myShare = 0.0
        )

        viewModel.handleIntent(
            ExpenseIntent.ConfirmSplitBatch(ExpenseBatch("b_zpers", listOf(item), 100.0, now))
        )
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(0, saved.count { it.recordType == ExpenseRecordType.PERSONAL })
        assertEquals(1, saved.count { it.recordType == ExpenseRecordType.RECEIVABLE })
        val rec = saved.single()
        assertEquals(100.0, rec.amount)
        assertEquals(0.0, rec.myShare)
        assertEquals(0.0, viewModel.uiState.value.todayTotal)
        assertEquals(100.0, viewModel.uiState.value.receivablesTotalRemaining)
    }

    @Test
    fun t2_f05_02_100PercentPersonalShareCreatesOnlyPersonalRecord() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val item = ExpenseItem(
            id = "exp_100p",
            title = "مشتريات",
            amount = 100.0,
            currency = "₪",
            category = ExpenseCategory.GROCERIES,
            timestamp = now,
            payer = Payer("self", "أنا", true),
            split = ExpenseSplit(
                totalAmount = 100.0,
                payer = Payer("self", "أنا", true),
                participants = listOf(Payer("self", "أنا", true)),
                amountPerPerson = 100.0,
                allocations = listOf(Allocation("a_zero", Payer("خالد", "خالد", false), 0.0))
            ),
            myShare = 100.0
        )

        viewModel.handleIntent(
            ExpenseIntent.ConfirmSplitBatch(ExpenseBatch("b_100p", listOf(item), 100.0, now))
        )
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(1, saved.size)
        assertEquals(ExpenseRecordType.PERSONAL, saved.single().recordType)
        assertEquals(100.0, saved.single().amount)
        assertEquals(0.0, viewModel.uiState.value.receivablesTotalRemaining)
    }

    @Test
    fun t2_f05_03_softDeletingOneReceivableDoesNotDeleteSiblingPersonalOrOtherReceivable() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(createCanonical3WayBatch(now)))
        advanceUntilIdle()

        val brotherRec = viewModel.uiState.value.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "أخيك" }

        viewModel.handleIntent(ExpenseIntent.DeleteExpense(brotherRec.id))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.recentExpenses.size)
        assertEquals(30.0, state.todayTotal)
        assertEquals(1, state.receivableExpenses.size)
        assertEquals("البيت", state.receivableExpenses.single().split?.allocations?.singleOrNull()?.party?.name)
        assertEquals(40.0, state.receivablesTotalRemaining)
    }

    @Test
    fun t2_f05_04_externalPayerIsNotSplitAsUserOwedReceivables() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        val parsed = parser.parseSpokenText("غداء ب 80 شيكل دفعها محمد", "₪", now)
        val item = parsed.items.single().let { base ->
            if (base.split == null) {
                base.copy(
                    myShare = 80.0,
                    split = ExpenseSplit(
                        totalAmount = 80.0,
                        payer = base.payer,
                        participants = listOf(base.payer, Payer("self", "أنا", true)),
                        amountPerPerson = 80.0,
                        note = "دفع محمد عني"
                    )
                )
            } else base
        }
        val batch = parsed.copy(items = listOf(item))

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(batch))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(1, saved.size)
        val stored = saved.single()
        assertEquals(ExpenseRecordType.PAYABLE, stored.recordType)
        assertFalse(stored.payer.isCurrentUser)
        assertEquals(0.0, viewModel.uiState.value.receivablesTotalRemaining)
        assertTrue(LedgerIntegrityChecker.verify(saved, now).isValid)
    }

    @Test
    fun t2_f05_05_legacyJsonWithoutRecordTypeOrSplitGroupIdDeserializesCleanly() {
        val legacyJson = """
            [
              {
                "id": "exp_legacy_1",
                "title": "عشاء قديم",
                "amount": 60.0,
                "currency": "₪",
                "category": "DINING",
                "timestamp": 1700000000000,
                "payer": {"id": "self", "name": "أنا", "isCurrentUser": true},
                "proofType": "NONE",
                "rawSpokenText": "عشاء قديم ب 60 شيكل",
                "myShare": 30.0
              }
            ]
        """.trimIndent()

        val items = Json { ignoreUnknownKeys = true }.decodeFromString<List<ExpenseItem>>(legacyJson)
        assertEquals(1, items.size)
        val decoded = items.single()
        assertEquals(ExpenseRecordType.PERSONAL, decoded.recordType)
        assertNull(decoded.splitGroupId)
        assertEquals(30.0, decoded.effectiveAmount)
    }

    // ── F6 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f06_01_negativeRequestedPartyShareClampsToZero() {
        val result = SplitCalculator.clampPartyShare(
            totalAmount = 100.0,
            currency = "₪",
            otherPartyShares = listOf(20.0),
            requestedAmount = -25.0
        )
        assertEquals(0.0, result.clampedAmount)
        assertTrue(result.wasClamped)

        val summary = SplitCalculator.computeAutoBalancedSplit(100.0, "₪", listOf(20.0, result.clampedAmount))
        assertTrue(summary.personalShare <= 100.0)
        assertEquals(80.0, summary.personalShare)
    }

    @Test
    fun t2_f06_02_zeroTotalBillProducesZeroWithoutNaNOrInfinity() {
        val clamp = SplitCalculator.clampPartyShare(0.0, "₪", emptyList(), 15.0)
        assertEquals(0.0, clamp.clampedAmount)
        assertEquals(0.0, clamp.maxAllowed)
        assertTrue(clamp.wasClamped)

        val summary = SplitCalculator.computeAutoBalancedSplit(0.0, "₪", emptyList())
        assertEquals(0.0, summary.personalShare)
        assertEquals(0f, summary.personalRatio)
        assertFalse(summary.personalRatio.isNaN())
        assertFalse(summary.personalRatio.isInfinite())
    }

    @Test
    fun t2_f06_03_nonFiniteAndOverflowRequestedAmountSafelyClamps() {
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, 1e12)) {
            val result = SplitCalculator.clampPartyShare(
                totalAmount = 100.0,
                currency = "₪",
                otherPartyShares = listOf(30.0),
                requestedAmount = bad
            )
            assertTrue(result.clampedAmount.isFinite())
            assertTrue(result.clampedAmount <= 70.0)
            assertTrue(result.wasClamped)
            if (bad.isNaN()) {
                assertEquals(0.0, result.clampedAmount)
            }
            val summary = SplitCalculator.computeAutoBalancedSplit(100.0, "₪", listOf(30.0, result.clampedAmount))
            assertFalse(summary.personalRatio.isNaN())
            assertTrue(summary.personalShare >= 0.0)
        }
    }

    @Test
    fun t2_f06_04_otherPartySharesConsuming100PercentAllowsZeroMaxAllowed() {
        val result = SplitCalculator.clampPartyShare(
            totalAmount = 100.0,
            currency = "₪",
            otherPartyShares = listOf(60.0, 40.0),
            requestedAmount = 10.0
        )
        assertEquals(0.0, result.clampedAmount)
        assertEquals(0.0, result.maxAllowed)
        assertTrue(result.wasClamped)
    }

    @Test
    fun t2_f06_05_threeDecimalJodOneFilsBoundary() {
        val result = SplitCalculator.clampPartyShare(
            totalAmount = 10.000,
            currency = "د.أ",
            otherPartyShares = listOf(9.999),
            requestedAmount = 0.005
        )
        assertEquals(0.001, result.clampedAmount)
        assertTrue(result.wasClamped)

        val summary = SplitCalculator.computeAutoBalancedSplit(
            totalAmount = 10.000,
            currency = "د.أ",
            partyShares = listOf(9.999, result.clampedAmount)
        )
        assertEquals(0.0, summary.personalShare)
    }

    // ── F7 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f07_01_arabicIndicNumeralsInPartyShareAndTotalInputs() {
        assertEquals(40.0, parseLocalizedAmount("٤٠"))
        assertEquals(30.5, parseLocalizedAmount("٣٠٫٥"))

        val draft = ExpenseItemDraft(
            originalId = "exp_indic",
            currency = "₪",
            initialTitle = "مشتريات",
            initialAmountStr = "١٠٠",
            initialCategory = ExpenseCategory.GROCERIES,
            initialPayer = Payer("self", "أنا", true),
            initialAllocations = listOf(
                AllocationDraft(id = "a1", partyName = "علي", amountStr = "٤٠"),
                AllocationDraft(id = "a2", partyName = "عمر", amountStr = "٣٠٫٥")
            )
        )
        assertEquals(100.0, draft.totalAmount)
        assertEquals(70.5, draft.sumAllocations)
        assertEquals(29.5, draft.myShare)

        val inputResult = applyPartyShareInput(
            totalAmount = 100.0,
            currency = "₪",
            currentPartyShares = listOf("٤٠", ""),
            targetIndex = 1,
            requestedInput = "٣٠٫٥"
        )
        assertFalse(inputResult.wasClamped)
        assertEquals(30.5, inputResult.clampedAmount)
    }

    @Test
    fun t2_f07_02_emptyAndInvalidTextInPartyShareFieldTreatedAsZeroWithoutCrash() {
        for (invalid in listOf("", ".", "abc")) {
            val draft = ExpenseItemDraft(
                originalId = "exp_invalid_$invalid",
                currency = "₪",
                initialTitle = "قهوة",
                initialAmountStr = "100",
                initialCategory = ExpenseCategory.DINING,
                initialPayer = Payer("self", "أنا", true),
                initialAllocations = listOf(
                    AllocationDraft(id = "a1", partyName = "سعيد", amountStr = invalid)
                )
            )
            assertEquals(0.0, draft.sumAllocations)
            assertEquals(100.0, draft.myShare)
            assertFalse(draft.isOverAllocated)
        }
    }

    @Test
    fun t2_f07_03_blankPartyNameIgnoredAndDuplicatePartyNamesAggregatedAccurately() {
        val now = 1_740_200_000_000L
        val originalBatch = ExpenseBatch("batch_dup", emptyList(), 100.0, now)
        val draft = ConfirmedDraftItem(
            originalId = "exp_dup",
            currency = "₪",
            title = "عشاء",
            amountStr = "100",
            category = ExpenseCategory.DINING,
            payer = Payer("self", "أنا", true),
            allocations = listOf(
                AllocationDraft(id = "a_blank", partyName = "   ", amountStr = "20"),
                AllocationDraft(id = "a_ahmad_1", partyName = "أحمد", amountStr = "25"),
                AllocationDraft(id = "a_ahmad_2", partyName = "أحمد", amountStr = "15")
            )
        )
        val confirmed = buildConfirmedBatch(
            originalBatch = originalBatch,
            drafts = listOf(draft),
            rawSpokenText = "عشاء",
            billReceiptPath = null,
            nowEpochMs = now
        )
        val splitItems = ExpenseSplitSplitter.splitBatch(confirmed, now)
        assertEquals(3, splitItems.size) // 1 personal (60.0) + 2 receivables (25.0, 15.0)
        assertEquals(60.0, splitItems.single { it.recordType == ExpenseRecordType.PERSONAL }.amount)

        val ahmadSummary = ReceivablesLedger.getPartySummaries(splitItems).single { it.party.name == "أحمد" }
        assertEquals(40.0, ahmadSummary.totalReceivable)
        assertEquals(40.0, ahmadSummary.totalRemainingToMe)
    }

    @Test
    fun t2_f07_04_overpaymentAndFutureDateSettlementRejectedWithErrorEffect() = runTest(testDispatcher) {
        val collectedEffects = mutableListOf<ExpenseEffect>()
        val effectsJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.effects.collect { collectedEffects.add(it) }
        }
        advanceUntilIdle()

        val now = Clock.System.now().toEpochMilliseconds()
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(createCanonical3WayBatch(now)))
        advanceUntilIdle()

        val beitExpense = viewModel.uiState.value.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "البيت" }
        val beitAlloc = beitExpense.split!!.allocations.single()

        // Future timestamp rejection
        viewModel.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = beitExpense.id,
                allocationId = beitAlloc.id,
                amount = 10.0,
                settledAt = Clock.System.now().toEpochMilliseconds() + 86_400_000L
            )
        )
        advanceUntilIdle()
        assertTrue(
            collectedEffects.any { it is ExpenseEffect.ShowMessage && it.kind == MessageKind.ERROR },
            "Future-dated settlement must emit ERROR message"
        )

        // Full settlement of 40.0
        collectedEffects.clear()
        viewModel.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = beitExpense.id,
                allocationId = beitAlloc.id,
                amount = 40.0,
                settledAt = Clock.System.now().toEpochMilliseconds()
            )
        )
        advanceUntilIdle()

        // Attempt overpayment of 10.0 after full settlement
        collectedEffects.clear()
        viewModel.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = beitExpense.id,
                allocationId = beitAlloc.id,
                amount = 10.0,
                settledAt = Clock.System.now().toEpochMilliseconds()
            )
        )
        advanceUntilIdle()

        assertTrue(
            collectedEffects.any { it is ExpenseEffect.ShowMessage && it.kind == MessageKind.ERROR },
            "Overpayment settlement must emit ERROR message"
        )
        val beitComp = ReceivablesLedger.getAllocationComputations(viewModel.uiState.value.receivableExpenses)
            .single { it.party.name == "البيت" }
        assertEquals(0.0, beitComp.remainingAmount)
        effectsJob.cancel()
    }

    @Test
    fun t2_f07_05_voidingSettlementOnOneSplitReceivableRestoresOnlyThatPartysBalance() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(createCanonical3WayBatch(now)))
        advanceUntilIdle()

        val brotherExpense = viewModel.uiState.value.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "أخيك" }
        val beitExpense = viewModel.uiState.value.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "البيت" }

        val settleTime = Clock.System.now().toEpochMilliseconds()
        viewModel.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = brotherExpense.id,
                allocationId = brotherExpense.split!!.allocations.single().id,
                amount = 30.0,
                settledAt = settleTime
            )
        )
        viewModel.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = beitExpense.id,
                allocationId = beitExpense.split!!.allocations.single().id,
                amount = 40.0,
                settledAt = settleTime
            )
        )
        advanceUntilIdle()
        assertEquals(0.0, viewModel.uiState.value.receivablesTotalRemaining)

        val updatedBrother = viewModel.uiState.value.receivableExpenses.single { it.id == brotherExpense.id }
        val brotherSettlementId = updatedBrother.split!!.allocations.single().settlements.single().id

        viewModel.handleIntent(ExpenseIntent.VoidSettlement(brotherExpense.id, brotherSettlementId))
        advanceUntilIdle()

        val comps = ReceivablesLedger.getAllocationComputations(viewModel.uiState.value.receivableExpenses)
        val brotherComp = comps.single { it.party.name == "أخيك" }
        val beitComp = comps.single { it.party.name == "البيت" }
        assertEquals(DebtStatus.OPEN, brotherComp.status)
        assertEquals(30.0, brotherComp.remainingAmount)
        assertEquals(DebtStatus.SETTLED, beitComp.status)
        assertEquals(0.0, beitComp.remainingAmount)
        assertEquals(30.0, viewModel.uiState.value.receivablesTotalRemaining)
    }

    // ── F9 Boundaries ────────────────────────────────────────────────────────

    @Test
    fun t2_f09_01_outOfRangeAndNanAmplitudesClampedSafely() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber()
        val fakeRecorder = FakeAudioRecorder()
        val whisperVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        advanceUntilIdle()
        whisperVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()

        whisperVm.handleIntent(ExpenseIntent.UpdateAmplitude(-0.5f))
        assertEquals(0.0f, whisperVm.uiState.value.recordingAmplitude)

        whisperVm.handleIntent(ExpenseIntent.UpdateAmplitude(2.7f))
        assertEquals(1.0f, whisperVm.uiState.value.recordingAmplitude)

        whisperVm.handleIntent(ExpenseIntent.UpdateAmplitude(Float.NaN))
        assertEquals(0.0f, clampVoiceAmplitude(whisperVm.uiState.value.recordingAmplitude))
        assertEquals(0.0f, clampVoiceAmplitude(Float.NaN))
    }

    @Test
    fun t2_f09_02_rapidDoubleTapOnMicWhileAlreadyRecordingIgnored() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber()
        val fakeRecorder = FakeAudioRecorder()
        val whisperVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        advanceUntilIdle()

        whisperVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        whisperVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()

        assertTrue(whisperVm.uiState.value.isRecording)
        assertEquals(1, fakeRecorder.startRecordingCount)

        // Also verify VoiceEngine branch double-tap protection
        viewModel.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertEquals(1, fakeVoiceEngine.startListeningCount)
    }

    @Test
    fun t2_f09_03_processingStateFlaggedTrueWhileTranscribingAndClearedOnCancel() = runTest(testDispatcher) {
        assertTrue(ExpenseUiState(processingStage = ProcessingStage.FINALIZING_AUDIO).isProcessing)
        assertTrue(ExpenseUiState(processingStage = ProcessingStage.TRANSCRIBING).isProcessing)
        assertTrue(ExpenseUiState(processingStage = ProcessingStage.UNDERSTANDING).isProcessing)
        assertFalse(ExpenseUiState(processingStage = ProcessingStage.IDLE).isProcessing)

        val slowTranscriber = FakeTranscriber(delayMs = 5_000L, transcribeResultText = "قهوة بعشرة شيكل")
        val fakeRecorder = FakeAudioRecorder()
        val whisperVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = slowTranscriber,
            audioRecorder = fakeRecorder
        )
        advanceUntilIdle()

        whisperVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        whisperVm.handleIntent(ExpenseIntent.StopRecording)

        // Advance one virtual tick so coroutine enters TRANSCRIBING before delay completes
        testScheduler.runCurrent()
        assertTrue(whisperVm.uiState.value.isProcessing)

        whisperVm.handleIntent(ExpenseIntent.CancelProcessing)
        advanceUntilIdle()
        assertFalse(whisperVm.uiState.value.isProcessing)
        assertEquals(ProcessingStage.IDLE, whisperVm.uiState.value.processingStage)
    }

    @Test
    fun t2_f09_04_tabSwitchingBetweenReportsAndSettingsPreservesActiveRecordingState() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isRecording)

        viewModel.handleIntent(ExpenseIntent.SelectTab(MainTab.REPORTS))
        advanceUntilIdle()
        assertEquals(MainTab.REPORTS, viewModel.uiState.value.currentTab)
        assertTrue(viewModel.uiState.value.isRecording)

        viewModel.handleIntent(ExpenseIntent.SelectTab(MainTab.SETTINGS))
        advanceUntilIdle()
        assertEquals(MainTab.SETTINGS, viewModel.uiState.value.currentTab)
        assertTrue(viewModel.uiState.value.isRecording)

        viewModel.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isRecording)
    }

    @Test
    fun t2_f09_05_micLifecycleCleanupOnViewModelOnClearedMidRecording() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber()
        val fakeRecorder = FakeAudioRecorder()
        val whisperVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            voiceEngine = fakeVoiceEngine,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        advanceUntilIdle()

        whisperVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertTrue(fakeRecorder.isRecording())

        whisperVm.onCleared()

        assertEquals(1, fakeRecorder.stopRecordingCount)
        assertEquals(1, fakeRecorder.releaseCount)
        assertEquals(1, fakeVoiceEngine.releaseCount)
        assertEquals(1, fakeTranscriber.releaseCount)
    }

    // ── F10 Boundaries ───────────────────────────────────────────────────────

    @Test
    fun t2_f10_03_calculateWeeklySpendingWithEmptyExpensesReturnsSevenZeroDays() {
        val fixedNow = Instant.fromEpochMilliseconds(1_740_000_000_000L)
        val days = calculateWeeklySpending(
            expenses = emptyList(),
            weeklyBudget = 500.0,
            weekStartDayIso = 6,
            timeZone = TimeZone.UTC,
            nowInstant = fixedNow
        )
        assertEquals(7, days.size)
        assertTrue(days.all { it.totalAmount == 0.0 && it.expensesCount == 0 && !it.isExceeded })
    }

    @Test
    fun t2_f10_04_calculateWeeklySpendingWithZeroWeeklyBudgetNeverMarksExceeded() {
        val fixedNow = Instant.fromEpochMilliseconds(1_740_000_000_000L)
        val hugeExpense = ExpenseItem(
            id = "e_huge",
            title = "إيجار",
            amount = 9999.0,
            category = ExpenseCategory.BILLS,
            timestamp = fixedNow.toEpochMilliseconds()
        )
        val days = calculateWeeklySpending(
            expenses = listOf(hugeExpense),
            weeklyBudget = 0.0,
            weekStartDayIso = 6,
            timeZone = TimeZone.UTC,
            nowInstant = fixedNow
        )
        assertEquals(7, days.size)
        assertTrue(days.all { !it.isExceeded })
        assertEquals(9999.0, days.single { it.isToday }.totalAmount)
    }

    // ── F12 Boundaries ───────────────────────────────────────────────────────

    @Test
    fun t2_f12_01_emptyRepositoryStateOnColdStart() = runTest(testDispatcher) {
        advanceUntilIdle()
        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.recentExpenses.isEmpty())
        assertTrue(state.receivableExpenses.isEmpty())
        assertEquals(0.0, state.todayTotal)
        assertEquals(0.0, state.receivablesTotalRemaining)
    }

    @Test
    fun t2_f12_03_multiCurrencyIsolationInReceivablesLedgerAndMoney() {
        val ilsRec = ExpenseItem(
            id = "r_ils",
            title = "عشاء",
            amount = 100.0,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = 1_000L,
            recordType = ExpenseRecordType.RECEIVABLE,
            myShare = 0.0,
            split = ExpenseSplit(
                totalAmount = 100.0,
                payer = Payer("self", "أنا", true),
                participants = listOf(Payer("علي", "علي", false)),
                amountPerPerson = 100.0,
                allocations = listOf(Allocation("a_ils", Payer("علي", "علي", false), 100.0))
            )
        )
        val jodRec = ExpenseItem(
            id = "r_jod",
            title = "سفر",
            amount = 50.0,
            currency = "د.أ",
            category = ExpenseCategory.TRANSPORT,
            timestamp = 2_000L,
            recordType = ExpenseRecordType.RECEIVABLE,
            myShare = 0.0,
            split = ExpenseSplit(
                totalAmount = 50.0,
                payer = Payer("self", "أنا", true),
                participants = listOf(Payer("علي", "علي", false)),
                amountPerPerson = 50.0,
                allocations = listOf(Allocation("a_jod", Payer("علي", "علي", false), 50.0))
            )
        )
        val mixed = listOf(ilsRec, jodRec)
        assertEquals(100.0, ReceivablesLedger.getTotalRemaining(mixed, "₪"))
        assertEquals(50.0, ReceivablesLedger.getTotalRemaining(mixed, "د.أ"))

        assertFailsWith<IllegalArgumentException> {
            Money.of(100.0, "₪") + Money.of(50.0, "د.أ")
        }
    }

    // =========================================================================
    // TIER 3 — Cross-Feature Pairwise Combinations (CT & UIT)
    // =========================================================================

    @Test
    fun t3_p01_editRawSpokenTextAndAttachReceiptUriThenConfirm() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("غداء ب 60 شيكل"))
        advanceUntilIdle()

        val pending = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        val withReceipt = pending.copy(
            items = pending.items.map {
                it.copy(receiptPhotoPath = "sandbox://r1.jpg", proofType = ProofType.RECEIPT_PHOTO)
            }
        )
        viewModel.handleIntent(ExpenseIntent.EditExpense(withReceipt.items.first()))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("غداء عمل مع الفريق"))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(viewModel.uiState.value.reviewSheetPendingBatch!!))
        advanceUntilIdle()

        val saved = repository.getAllExpenses().single()
        assertEquals("غداء عمل مع الفريق", saved.rawSpokenText)
        assertEquals(60.0, saved.amount)
        assertEquals("sandbox://r1.jpg", saved.receiptPhotoPath)
    }

    @Test
    fun t3_p02_editThenExplicitReparseRoundTripPreservesReceiptUri() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة ب 15 شيكل"))
        advanceUntilIdle()

        val pending = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        val withReceipt = pending.items.first().copy(
            receiptPhotoPath = "sandbox://coffee_rec.jpg",
            proofType = ProofType.RECEIPT_PHOTO
        )
        viewModel.handleIntent(ExpenseIntent.EditExpense(withReceipt))
        advanceUntilIdle()

        // First: direct edit without reparse
        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("عشاء ب 90 شيكل"))
        advanceUntilIdle()
        assertEquals(15.0, viewModel.uiState.value.reviewSheetPendingBatch?.items?.first()?.amount)

        // Second: explicit reparse updates amount & category while preserving receipt URI
        viewModel.handleIntent(ExpenseIntent.ReparsePendingText("عشاء ب 90 شيكل"))
        advanceUntilIdle()
        val reparsed = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch?.items?.firstOrNull())
        assertEquals(90.0, reparsed.amount)
        assertEquals(ExpenseCategory.DINING, reparsed.category)
        assertEquals("sandbox://coffee_rec.jpg", reparsed.receiptPhotoPath)
    }

    @Test
    fun t3_p05_autoBalancedSplitToProgrammaticDbSplit() = runTest(testDispatcher) {
        advanceUntilIdle()
        val summary = SplitCalculator.computeAutoBalancedSplit(
            totalAmount = 150.0,
            currency = "₪",
            partyShares = listOf(55.0, 45.0)
        )
        assertEquals(50.0, summary.personalShare)

        val now = Clock.System.now().toEpochMilliseconds()
        val a1 = Allocation("a1", Payer("ط1", "طارق", false), summary.partyShares[0])
        val a2 = Allocation("a2", Payer("ط2", "وليد", false), summary.partyShares[1])
        val item = ExpenseItem(
            id = "exp_p05",
            title = "سفرية",
            amount = summary.totalAmount,
            currency = "₪",
            category = ExpenseCategory.TRANSPORT,
            timestamp = now,
            payer = Payer("self", "أنا", true),
            split = ExpenseSplit(
                totalAmount = summary.totalAmount,
                payer = Payer("self", "أنا", true),
                participants = listOf(Payer("self", "أنا", true), a1.party, a2.party),
                amountPerPerson = summary.personalShare,
                allocations = listOf(a1, a2)
            ),
            myShare = summary.personalShare
        )

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(ExpenseBatch("b_p05", listOf(item), 150.0, now)))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(1, saved.count { it.recordType == ExpenseRecordType.PERSONAL && it.amount == 50.0 })
        assertEquals(2, saved.count { it.recordType == ExpenseRecordType.RECEIVABLE })
        assertEquals(50.0, viewModel.uiState.value.todayTotal)
        assertEquals(100.0, viewModel.uiState.value.receivablesTotalRemaining)
        assertTrue(LedgerIntegrityChecker.verify(saved, now).isValid)
    }

    @Test
    fun t3_p06_shrinkingBillTotalClampsPartySharesLiveThenConfirmSplit() = runTest(testDispatcher) {
        advanceUntilIdle()
        val shrunkBill = applyBillTotalInput(
            newTotalInput = "60",
            currency = "₪",
            currentPartyShares = listOf("40", "40")
        )
        assertTrue(shrunkBill.anyClamped)

        val clampedDoubles = SplitCalculator.clampSharesToTotal(60.0, "₪", listOf(40.0, 40.0))
        assertTrue(clampedDoubles.sum() <= 60.0)
        val summary = SplitCalculator.computeAutoBalancedSplit(60.0, "₪", clampedDoubles)
        assertTrue(summary.personalShare >= 0.0)

        val now = Clock.System.now().toEpochMilliseconds()
        val confirmed = buildConfirmedBatch(
            originalBatch = ExpenseBatch("b_p06", emptyList(), 60.0, now),
            drafts = listOf(
                ConfirmedDraftItem(
                    originalId = "exp_p06",
                    currency = "₪",
                    title = "فطور",
                    amountStr = "60",
                    category = ExpenseCategory.DINING,
                    payer = Payer("self", "أنا", true),
                    allocations = listOf(
                        AllocationDraft("a1", partyName = "سامي", amountStr = shrunkBill.partyShares[0]),
                        AllocationDraft("a2", partyName = "رامي", amountStr = shrunkBill.partyShares[1])
                    )
                )
            ),
            rawSpokenText = "فطور",
            billReceiptPath = null,
            nowEpochMs = now
        )

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(confirmed))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(60.0, saved.sumOf { it.amount })
        assertTrue(LedgerIntegrityChecker.verify(saved, now).isValid)
    }

    @Test
    fun t3_p07_splitDbRecordsIndependentSettlementInReceivablesScreenState() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(createCanonical3WayBatch(now)))
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.recentExpenses.size)
        assertEquals(30.0, viewModel.uiState.value.recentExpenses.single().amount)
        assertEquals(2, viewModel.uiState.value.receivableExpenses.size)

        val brotherRec = viewModel.uiState.value.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "أخيك" }
        viewModel.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = brotherRec.id,
                allocationId = brotherRec.split!!.allocations.single().id,
                amount = 30.0,
                settledAt = Clock.System.now().toEpochMilliseconds()
            )
        )
        advanceUntilIdle()

        val comps = ReceivablesLedger.getAllocationComputations(viewModel.uiState.value.receivableExpenses)
        assertEquals(DebtStatus.SETTLED, comps.single { it.party.name == "أخيك" }.status)
        assertEquals(DebtStatus.OPEN, comps.single { it.party.name == "البيت" }.status)
        assertEquals(40.0, viewModel.uiState.value.receivablesTotalRemaining)
    }

    @Test
    fun t3_p08_editSpokenTextAfterSplitPreviewConfirmSplitBatchPreservesBothSplitAndEditedText() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("عشاء بستين شيكل بيني وبين أحمد"))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.UpdatePendingRawText("عشاء عمل مع أحمد - تمت المراجعة"))
        advanceUntilIdle()

        val pending = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(pending))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(2, saved.size)
        val personal = saved.single { it.recordType == ExpenseRecordType.PERSONAL }
        val receivable = saved.single { it.recordType == ExpenseRecordType.RECEIVABLE }
        assertEquals(30.0, personal.amount)
        assertEquals(30.0, receivable.amount)
        assertEquals("عشاء عمل مع أحمد - تمت المراجعة", personal.rawSpokenText)
        assertEquals("عشاء عمل مع أحمد - تمت المراجعة", receivable.rawSpokenText)
    }

    @Test
    fun t3_p10_splitAndSettlementStateDrivesRollingTickerTotalsWithoutDoubleCounting() = runTest(testDispatcher) {
        advanceUntilIdle()
        val now = Clock.System.now().toEpochMilliseconds()
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(createCanonical3WayBatch(now)))
        advanceUntilIdle()

        val stateAfterConfirm = viewModel.uiState.value
        assertEquals(30.0, stateAfterConfirm.todayTotal)
        assertEquals(70.0, stateAfterConfirm.receivablesTotalRemaining)
        assertEquals("30", formatTickerAmount(stateAfterConfirm.todayTotal, "₪"))
        assertEquals("70", formatTickerAmount(stateAfterConfirm.receivablesTotalRemaining, "₪"))

        val beitRec = stateAfterConfirm.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "البيت" }
        viewModel.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = beitRec.id,
                allocationId = beitRec.split!!.allocations.single().id,
                amount = 20.0,
                settledAt = Clock.System.now().toEpochMilliseconds()
            )
        )
        advanceUntilIdle()

        val stateAfterPartial = viewModel.uiState.value
        assertEquals(30.0, stateAfterPartial.todayTotal)
        assertEquals(50.0, stateAfterPartial.receivablesTotalRemaining)
        val slots = buildTickerCharSlots(formatCurrencyAmount(stateAfterPartial.receivablesTotalRemaining, "₪"))
        assertEquals(listOf('5', '0'), slots.map { it.char })
    }

    // =========================================================================
    // TIER 4 — Real-World Arabic Application Workloads (CT)
    // =========================================================================

    @Test
    fun t4_02_jordanian3DecimalJodSplitShrinkingTotalClampingVoidingAndResettlement() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.SetPreferredCurrency("د.أ"))
        advanceUntilIdle()
        assertEquals("د.أ", viewModel.uiState.value.activeCurrency)

        // 10.000 JOD split evenly across 3 -> 3.334 personal, 3.333 زيد, 3.333 عمر
        val even = Money.distributeSplitEvenly(10.000, "د.أ", 3)
        assertEquals(3.334, even.myShare)
        assertEquals(3.333, even.sharePerOther)

        // User reduces total bill to 7.500 JOD -> clamp party shares
        val clampedShares = SplitCalculator.clampSharesToTotal(
            totalAmount = 7.500,
            currency = "د.أ",
            partyShares = listOf(even.sharePerOther, even.sharePerOther)
        )
        assertEquals(listOf(3.333, 3.333), clampedShares)
        val rebalanced = SplitCalculator.computeAutoBalancedSplit(7.500, "د.أ", clampedShares)
        assertEquals(0.834, rebalanced.personalShare)

        val now = Clock.System.now().toEpochMilliseconds()
        val confirmed = buildConfirmedBatch(
            originalBatch = ExpenseBatch("b_jod", emptyList(), 7.500, now),
            drafts = listOf(
                ConfirmedDraftItem(
                    originalId = "exp_jod",
                    currency = "د.أ",
                    title = "عشاء عمان",
                    amountStr = "7.500",
                    category = ExpenseCategory.DINING,
                    payer = Payer("self", "أنا", true),
                    allocations = listOf(
                        AllocationDraft("a_zaid", partyName = "زيد", amountStr = "3.333"),
                        AllocationDraft("a_omar", partyName = "عمر", amountStr = "3.333")
                    )
                )
            ),
            rawSpokenText = "عشاء بعشرة دنانير تعدل لسبعة ونص",
            billReceiptPath = null,
            nowEpochMs = now
        )
        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(confirmed))
        advanceUntilIdle()

        assertEquals(0.834, viewModel.uiState.value.todayTotal)
        assertEquals(6.666, viewModel.uiState.value.receivablesTotalRemaining)

        // Partial settlement 1.500 JOD on زيد
        val zaidRec = viewModel.uiState.value.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "زيد" }
        val zaidAllocId = zaidRec.split!!.allocations.single().id
        val t1 = Clock.System.now().toEpochMilliseconds()
        viewModel.handleIntent(ExpenseIntent.RecordSettlement(zaidRec.id, zaidAllocId, 1.500, t1, "دفعة أولى"))
        advanceUntilIdle()

        val afterFirstSettle = viewModel.uiState.value.receivableExpenses.single { it.id == zaidRec.id }
        val s1Id = afterFirstSettle.split!!.allocations.single().settlements.single().id
        assertEquals(5.166, viewModel.uiState.value.receivablesTotalRemaining)

        // Void that settlement
        viewModel.handleIntent(ExpenseIntent.VoidSettlement(zaidRec.id, s1Id))
        advanceUntilIdle()
        val afterVoid = viewModel.uiState.value.receivableExpenses.single { it.id == zaidRec.id }
        assertNotNull(afterVoid.split!!.allocations.single().settlements.single().voidedAt)
        assertEquals(6.666, viewModel.uiState.value.receivablesTotalRemaining)

        // Re-settle 2.000 JOD
        val t2 = Clock.System.now().toEpochMilliseconds()
        viewModel.handleIntent(ExpenseIntent.RecordSettlement(zaidRec.id, zaidAllocId, 2.000, t2, "دفعة معدلة"))
        advanceUntilIdle()

        assertEquals(4.666, viewModel.uiState.value.receivablesTotalRemaining)
        val integrity = LedgerIntegrityChecker.verify(repository.getAllExpenses(), t2)
        assertTrue(integrity.isValid, "Integrity errors: ${integrity.errors}")
    }

    @Test
    fun t4_04_egyptianZeroPersonalShareExplicitReparseReceiptPreservationAndUndo() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.SetPreferredCurrency("ج.م"))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("سوبرماركت 200 جنيه"))
        advanceUntilIdle()

        val initial = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch?.items?.firstOrNull())
        val withReceipt = initial.copy(
            receiptPhotoPath = "sandbox://rec_egp.jpg",
            proofType = ProofType.RECEIPT_PHOTO
        )
        viewModel.handleIntent(ExpenseIntent.EditExpense(withReceipt))
        advanceUntilIdle()

        // Explicit re-parse with Egyptian multi-party allocation text
        viewModel.handleIntent(ExpenseIntent.ReparsePendingText("مشتريات 350 جنيه 150 لكريم و200 لمنى"))
        advanceUntilIdle()

        val reparsed = assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch?.items?.firstOrNull())
        assertEquals("sandbox://rec_egp.jpg", reparsed.receiptPhotoPath)
        assertEquals(350.0, reparsed.amount)
        assertEquals("ج.م", reparsed.currency)

        val autoSplit = SplitCalculator.computeAutoBalancedSplit(
            totalAmount = 350.0,
            currency = "ج.م",
            partyShares = listOf(150.0, 200.0)
        )
        assertEquals(0.0, autoSplit.personalShare)

        viewModel.handleIntent(ExpenseIntent.ConfirmSplitBatch(viewModel.uiState.value.reviewSheetPendingBatch!!))
        advanceUntilIdle()

        val saved = repository.getAllExpenses()
        assertEquals(0, saved.count { it.recordType == ExpenseRecordType.PERSONAL })
        assertEquals(2, saved.count { it.recordType == ExpenseRecordType.RECEIVABLE })
        assertTrue(saved.all { it.receiptPhotoPath == "sandbox://rec_egp.jpg" })
        assertEquals(0.0, viewModel.uiState.value.todayTotal)
        assertEquals(350.0, viewModel.uiState.value.receivablesTotalRemaining)

        // Settle كريم 150.0 then UndoLast
        val karimRec = viewModel.uiState.value.receivableExpenses
            .single { it.split?.allocations?.singleOrNull()?.party?.name == "كريم" }
        viewModel.handleIntent(
            ExpenseIntent.RecordSettlement(
                expenseId = karimRec.id,
                allocationId = karimRec.split!!.allocations.single().id,
                amount = 150.0,
                settledAt = Clock.System.now().toEpochMilliseconds()
            )
        )
        advanceUntilIdle()
        assertEquals(200.0, viewModel.uiState.value.receivablesTotalRemaining)

        viewModel.handleIntent(ExpenseIntent.UndoLast)
        advanceUntilIdle()

        val karimAfterUndo = ReceivablesLedger.getAllocationComputations(viewModel.uiState.value.receivableExpenses)
            .single { it.party.name == "كريم" }
        assertEquals(DebtStatus.OPEN, karimAfterUndo.status)
        assertEquals(350.0, viewModel.uiState.value.receivablesTotalRemaining)
    }
}
