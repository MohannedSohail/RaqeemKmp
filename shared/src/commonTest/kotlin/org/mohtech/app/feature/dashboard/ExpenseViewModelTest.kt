package org.mohtech.app.feature.dashboard

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.mohtech.app.ai.audio.VoicePlaybackController
import org.mohtech.app.ai.nlp.LocalDialectExpenseParser
import org.mohtech.app.ai.whisper.FakeAudioRecorder
import org.mohtech.app.ai.whisper.FakeTranscriber
import org.mohtech.app.ai.whisper.SpeechError
import org.mohtech.app.data.model.Allocation
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.data.model.ExpenseRecordType
import org.mohtech.app.data.model.ExpenseSplit
import org.mohtech.app.data.model.Payer
import org.mohtech.app.data.model.ProofType
import org.mohtech.app.data.repository.LocalExpenseRepository
import org.mohtech.app.data.storage.AppPreferences
import org.mohtech.app.data.storage.PlatformExpenseStorage
import org.mohtech.app.feature.dashboard.ui.parseLocalizedAmount
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakePlatformExpenseStorage : PlatformExpenseStorage {
    private val list = mutableListOf<ExpenseItem>()

    override suspend fun saveExpense(item: ExpenseItem) {
        list.removeAll { it.id == item.id }
        list.add(0, item)
    }

    override suspend fun saveAll(items: List<ExpenseItem>) {
        list.addAll(items)
    }

    override suspend fun getAllExpenses(): List<ExpenseItem> = list.toList()

    override suspend fun deleteExpense(id: String) {
        list.removeAll { it.id == id }
    }

    override suspend fun clearAll() {
        list.clear()
    }
}

class FakeAppPreferences : AppPreferences {
    private var onboardingDone = false
    private var currency = "₪"
    private var weeklyBudget = 0.0

    override fun isOnboardingCompleted(): Boolean = onboardingDone
    override fun setOnboardingCompleted(completed: Boolean) { onboardingDone = completed }
    override fun getPreferredCurrency(): String = currency
    override fun setPreferredCurrency(currency: String) { this.currency = currency }
    override fun getWeeklyBudget(): Double = weeklyBudget
    override fun setWeeklyBudget(budget: Double) { weeklyBudget = budget }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ExpenseViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var storage: FakePlatformExpenseStorage
    private lateinit var preferences: FakeAppPreferences
    private lateinit var repository: LocalExpenseRepository
    private lateinit var parser: LocalDialectExpenseParser
    private lateinit var fakeTranscriber: FakeTranscriber
    private lateinit var fakeAudioRecorder: FakeAudioRecorder
    private lateinit var viewModel: ExpenseViewModel

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        storage = FakePlatformExpenseStorage()
        preferences = FakeAppPreferences()
        repository = LocalExpenseRepository(storage, preferences)
        parser = LocalDialectExpenseParser()
        fakeTranscriber = FakeTranscriber(transcribeResultText = "دفعت خمسين شيكل بنزين")
        fakeAudioRecorder = FakeAudioRecorder()
        viewModel = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeAudioRecorder
        )
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun testInitialStateLoadsCorrectly() = runTest(testDispatcher) {
        advanceUntilIdle()
        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals("₪", state.activeCurrency)
        assertFalse(state.isOnboardingDone)
        assertTrue(state.recentExpenses.isEmpty())
        assertTrue(state.isHardwareSpeechAvailable)
    }

    @Test
    fun testParseManualSpeechTextOpensReviewSheet() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة بعشرة شيكل"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        val pendingBatch = state.reviewSheetPendingBatch
        assertNotNull(pendingBatch)
        assertEquals(1, pendingBatch.items.size)
        assertEquals(10.0, pendingBatch.items.first().amount)
        assertEquals(ExpenseCategory.DINING, pendingBatch.items.first().category)
    }

    @Test
    fun testConfirmBatchSavesToRepository() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين ب 50 شيكل"))
        advanceUntilIdle()

        val batch = viewModel.uiState.value.reviewSheetPendingBatch
        assertNotNull(batch)

        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(batch))
        advanceUntilIdle()

        val updatedState = viewModel.uiState.value
        assertNull(updatedState.reviewSheetPendingBatch)
        assertEquals(1, updatedState.recentExpenses.size)
        assertEquals(50.0, updatedState.todayTotal)
    }

    @Test
    fun testFilterByCategory() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين ب 50 شيكل"))
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(viewModel.uiState.value.reviewSheetPendingBatch!!))
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة بعشرة شيكل"))
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(viewModel.uiState.value.reviewSheetPendingBatch!!))
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.recentExpenses.size)

        // Filter by TRANSPORT
        viewModel.handleIntent(ExpenseIntent.FilterByCategory(ExpenseCategory.TRANSPORT))
        advanceUntilIdle()

        val filteredState = viewModel.uiState.value
        assertEquals(1, filteredState.filteredExpenses.size)
        assertEquals(ExpenseCategory.TRANSPORT, filteredState.filteredExpenses.first().category)

        // Clear filter
        viewModel.handleIntent(ExpenseIntent.FilterByCategory(null))
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.filteredExpenses.size)
    }

    @Test
    fun testCompleteOnboardingUpdatesPreferencesAndState() = runTest(testDispatcher) {
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isOnboardingDone)

        viewModel.handleIntent(ExpenseIntent.CompleteOnboarding)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isOnboardingDone)
        assertTrue(preferences.isOnboardingCompleted())
    }

    @Test
    fun testVoiceRecordingSuccessFlow() = runTest(testDispatcher) {
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isRecording)

        // 1. User taps record button
        viewModel.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isRecording)
        assertEquals(1, fakeAudioRecorder.startRecordingCount)
        assertTrue(fakeAudioRecorder.isRecording())

        // 2. Audio amplitude feedback
        fakeAudioRecorder.emitAmplitude(0.75f)
        assertEquals(0.75f, viewModel.uiState.value.recordingAmplitude)

        // 3. User stops recording and Whisper transcribes Arabic speech
        viewModel.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isRecording)
        assertEquals(0f, viewModel.uiState.value.recordingAmplitude)

        // 4. Batch parsed via DialectParser and displayed in ReviewSheet
        val batch = viewModel.uiState.value.reviewSheetPendingBatch
        assertNotNull(batch)
        assertEquals(1, batch.items.size)
        val item = batch.items.first()
        assertEquals(50.0, item.amount)
        assertEquals("₪", item.currency)
        assertEquals(ExpenseCategory.TRANSPORT, item.category)
    }

    @Test
    fun testVoiceRecordingStopFlow() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isRecording)

        // User taps stop recording
        viewModel.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isRecording)
        assertEquals(0f, viewModel.uiState.value.recordingAmplitude)
        assertEquals(1, fakeAudioRecorder.stopRecordingCount)
    }

    @Test
    fun testVoiceRecordingFallbackWhenEngineUnavailable() = runTest(testDispatcher) {
        val unavailableTranscriber = FakeTranscriber(isModelReadyState = false)
        val unavailableRecorder = FakeAudioRecorder()
        val fallbackVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = unavailableTranscriber,
            audioRecorder = unavailableRecorder
        )
        advanceUntilIdle()

        assertFalse(fallbackVm.uiState.value.isHardwareSpeechAvailable)

        fallbackVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()

        // Should not start recording; instead display Polite Fallback Sheet
        assertFalse(fallbackVm.uiState.value.isRecording)
        assertTrue(fallbackVm.uiState.value.showFallbackManualSheet)
        assertEquals(0, unavailableRecorder.startRecordingCount)
    }

    @Test
    fun testVoiceRecordingPermissionDeniedFallback() = runTest(testDispatcher) {
        val deniedRecorder = FakeAudioRecorder(errorToEmitOnStart = SpeechError.PermissionDenied)
        val deniedVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = deniedRecorder
        )
        advanceUntilIdle()
        deniedVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()

        assertFalse(deniedVm.uiState.value.isRecording)
        assertFalse(deniedVm.uiState.value.showFallbackManualSheet)
        assertTrue(
            deniedVm.uiState.value.showPermissionRationaleDialog ||
                deniedVm.uiState.value.showPermissionRationaleSheet
        )
    }

    @Test
    fun testOpenManualSheetIntentOpensFallbackSheet() = runTest(testDispatcher) {
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.showFallbackManualSheet)

        viewModel.handleIntent(ExpenseIntent.OpenManualSheet)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showFallbackManualSheet)
        assertFalse(viewModel.uiState.value.isRecording)
        assertEquals(0, fakeAudioRecorder.startRecordingCount)
    }

    @Test
    fun testDuplicateStartRecordingCallsAreSafelyIgnored() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isRecording)
        assertEquals(1, fakeAudioRecorder.startRecordingCount)

        // Second duplicate call while already recording
        viewModel.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isRecording)
        // Should not have triggered startRecording again
        assertEquals(1, fakeAudioRecorder.startRecordingCount)
    }

    @Test
    fun testRedundantStopRecordingIsSafelyIgnored() = runTest(testDispatcher) {
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isRecording)

        // Tapping stop when not recording
        viewModel.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        assertEquals(0, fakeAudioRecorder.stopRecordingCount)
        assertFalse(viewModel.uiState.value.isRecording)
    }

    @Test
    fun testBlankSpokenTextEmitsToastAndDoesNotOpenReview() = runTest(testDispatcher) {
        val blankTranscriber = FakeTranscriber(transcribeResultText = "   ")
        val blankRecorder = FakeAudioRecorder()
        val blankVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = blankTranscriber,
            audioRecorder = blankRecorder
        )
        advanceUntilIdle()
        blankVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertTrue(blankVm.uiState.value.isRecording)

        blankVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        assertFalse(blankVm.uiState.value.isRecording)
        assertNull(blankVm.uiState.value.reviewSheetPendingBatch)
        assertTrue(blankVm.uiState.value.showFallbackManualSheet)
    }

    @Test
    fun testSpeechTimeoutErrorResetsRecordingState() = runTest(testDispatcher) {
        val slowTranscriber = FakeTranscriber(delayMs = 35_000L)
        val recorder = FakeAudioRecorder()
        val timeoutVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = slowTranscriber,
            audioRecorder = recorder
        )
        advanceUntilIdle()
        timeoutVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertTrue(timeoutVm.uiState.value.isRecording)

        timeoutVm.handleIntent(ExpenseIntent.StopRecording)
        testScheduler.advanceTimeBy(31_000L)
        advanceUntilIdle()

        assertFalse(timeoutVm.uiState.value.isRecording)
        assertEquals(0f, timeoutVm.uiState.value.recordingAmplitude)
        assertTrue(timeoutVm.uiState.value.showFallbackManualSheet)
    }

    @Test
    fun testVoicePipelineReleasedWhenViewModelCleared() = runTest(testDispatcher) {
        assertEquals(0, fakeAudioRecorder.releaseCount)
        assertEquals(0, fakeTranscriber.releaseCount)

        viewModel.onCleared()

        assertEquals(1, fakeAudioRecorder.releaseCount)
        assertEquals(1, fakeTranscriber.releaseCount)
    }

    @Test
    fun testVoiceRecordingFallbackWhenVoiceHardwareIsNull() = runTest(testDispatcher) {
        val nullEngineVm = ExpenseViewModel(repository, preferences, parser)
        advanceUntilIdle()

        assertFalse(nullEngineVm.uiState.value.isHardwareSpeechAvailable)

        nullEngineVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()

        assertFalse(nullEngineVm.uiState.value.isRecording)
        assertTrue(nullEngineVm.uiState.value.showFallbackManualSheet)
    }

    @Test
    fun testDeleteExpenseRemovesItemFromRepository() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة بعشرة شيكل"))
        advanceUntilIdle()
        val batch = viewModel.uiState.value.reviewSheetPendingBatch!!
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(batch))
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.recentExpenses.size)
        val expenseId = viewModel.uiState.value.recentExpenses.first().id

        viewModel.handleIntent(ExpenseIntent.DeleteExpense(expenseId))
        advanceUntilIdle()

        assertEquals(0, viewModel.uiState.value.recentExpenses.size)
        assertEquals(0.0, viewModel.uiState.value.todayTotal)
    }

    @Test
    fun testDeleteExpenseEmitsShowUndoSnackbarEffect() = runTest(testDispatcher) {
        val collectedEffects = mutableListOf<ExpenseEffect>()
        val effectsJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.effects.collect { collectedEffects.add(it) }
        }
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("غداء بخمسين شيكل"))
        advanceUntilIdle()
        val batch = viewModel.uiState.value.reviewSheetPendingBatch!!
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(batch))
        advanceUntilIdle()

        val itemToDelete = viewModel.uiState.value.recentExpenses.first()
        viewModel.handleIntent(ExpenseIntent.DeleteExpense(itemToDelete.id))
        advanceUntilIdle()

        val undoEffect = collectedEffects.filterIsInstance<ExpenseEffect.ShowUndoSnackbar>().firstOrNull()
        assertNotNull(undoEffect, "Deleting an expense must emit ExpenseEffect.ShowUndoSnackbar")
        assertEquals(itemToDelete.id, undoEffect.item.id)
        assertEquals(itemToDelete.title, undoEffect.item.title)
        assertEquals(itemToDelete.amount, undoEffect.item.amount)

        effectsJob.cancel()
    }

    @Test
    fun testRestoreExpenseRestoresDeletedItemAndRecalculatesTotals() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين بـ 70 شيكل"))
        advanceUntilIdle()
        val batch = viewModel.uiState.value.reviewSheetPendingBatch!!
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(batch))
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.recentExpenses.size)
        assertEquals(70.0, viewModel.uiState.value.todayTotal)
        val originalItem = viewModel.uiState.value.recentExpenses.first()

        // Delete item
        viewModel.handleIntent(ExpenseIntent.DeleteExpense(originalItem.id))
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.recentExpenses.size)
        assertEquals(0.0, viewModel.uiState.value.todayTotal)

        // Restore item via Undo
        viewModel.handleIntent(ExpenseIntent.RestoreExpense(originalItem))
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.recentExpenses.size, "Restored expense must reappear in recentExpenses")
        assertEquals(originalItem.id, viewModel.uiState.value.recentExpenses.first().id)
        assertEquals(originalItem.title, viewModel.uiState.value.recentExpenses.first().title)
        assertEquals(70.0, viewModel.uiState.value.todayTotal, "Today's total must be restored")
    }

    @Test
    fun testRestoreExpensePreservesPayerAndSplitFidelity() = runTest(testDispatcher) {
        advanceUntilIdle()
        // Colloquial Arabic text with split
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("عشاء بستين شيكل بيني وبين أحمد"))
        advanceUntilIdle()
        val batch = viewModel.uiState.value.reviewSheetPendingBatch!!
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(batch))
        advanceUntilIdle()

        val originalItem = viewModel.uiState.value.recentExpenses.first()
        val originalSplit = originalItem.split
        assertNotNull(originalSplit, "Item should have split configuration")

        // Delete
        viewModel.handleIntent(ExpenseIntent.DeleteExpense(originalItem.id))
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.recentExpenses.size)

        // Restore
        viewModel.handleIntent(ExpenseIntent.RestoreExpense(originalItem))
        advanceUntilIdle()

        val restoredItem = viewModel.uiState.value.recentExpenses.first()
        val restoredSplit = restoredItem.split
        assertNotNull(restoredSplit, "Restored item must preserve split")
        assertEquals(originalSplit.totalAmount, restoredSplit.totalAmount)
        assertEquals(originalSplit.amountPerPerson, restoredSplit.amountPerPerson)
        assertEquals(originalItem.payer.name, restoredItem.payer.name)
    }

    @Test
    fun testDismissReviewSheetAndDismissFallbackSheet() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("قهوة بعشرة شيكل"))
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)

        viewModel.handleIntent(ExpenseIntent.DismissReviewSheet)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.reviewSheetPendingBatch)

        viewModel.handleIntent(ExpenseIntent.OpenManualSheet)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showFallbackManualSheet)

        viewModel.handleIntent(ExpenseIntent.DismissFallbackSheet)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.showFallbackManualSheet)
    }

    @Test
    fun testParseBankSmsIntent() = runTest(testDispatcher) {
        advanceUntilIdle()
        val sms = "حركات بطاقة: تم شراء بمبلغ 150.00 ILS في سوبرماركت برافو"
        viewModel.handleIntent(ExpenseIntent.ParseBankSms(sms))
        advanceUntilIdle()

        val batch = viewModel.uiState.value.reviewSheetPendingBatch
        assertNotNull(batch)
        assertEquals(1, batch.items.size)
        val item = batch.items.first()
        assertEquals(150.0, item.amount)
        assertEquals(ProofType.BANK_SMS, item.proofType)
        assertEquals("ILS", item.currency)
    }

    @Test
    fun testParseBankSmsInvalidBodyEmitsToast() = runTest(testDispatcher) {
        advanceUntilIdle()
        val invalidSms = "مرحبا بك عزيزي العميل في مصرفك المفضل"
        viewModel.handleIntent(ExpenseIntent.ParseBankSms(invalidSms))
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.reviewSheetPendingBatch)
    }

    // =========================================================================
    // Phase 1 Red Phase Tests: Whisper On-Device Engine Integration & Rationale
    // =========================================================================

    @Test
    fun testInitialDailyTotalIsZero() = runTest(testDispatcher) {
        advanceUntilIdle()
        val state = viewModel.uiState.value
        assertEquals(0.0, state.dailyTotal)
        assertEquals(0.0, state.todayTotal)
    }

    @Test
    fun testWhisperSuccessfulTranscriptionTriggersReviewState() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber(transcribeResultText = "بنزين ب 50 شيكل")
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

        whisperVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        val state = whisperVm.uiState.value
        val batch = state.reviewSheetPendingBatch
        assertNotNull(batch, "Expected ExpenseReviewSheet pending batch to be triggered upon successful transcription")
        assertEquals(1, batch.items.size)
        assertEquals(50.0, batch.items.first().amount)
        assertEquals(ExpenseCategory.TRANSPORT, batch.items.first().category)
        assertEquals(1, fakeRecorder.startRecordingCount, "startRecording must be invoked on RawAudioRecorder")
        assertEquals(1, fakeRecorder.stopRecordingCount, "stopRecording must be invoked on RawAudioRecorder")
        assertEquals(1, fakeTranscriber.transcribeCount, "transcribe must be invoked on LocalSpeechTranscriber")
        assertEquals("ar", fakeTranscriber.lastConfig?.language, "Transcription must target Arabic language")
    }

    @Test
    fun testWhisperErrorModelMissingShowsFallback() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber(
            shouldFailWith = SpeechError.ModelMissing,
            isModelReadyState = false
        )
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

        val state = whisperVm.uiState.value
        assertFalse(state.isRecording)
        assertTrue(state.showFallbackManualSheet, "Expected manual text fallback sheet to open on ModelMissing")
    }

    @Test
    fun testWhisperErrorEmptyResultShowsMessage() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber(shouldFailWith = SpeechError.EmptyResult)
        val fakeRecorder = FakeAudioRecorder()
        val whisperVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        val collectedEffects = mutableListOf<ExpenseEffect>()
        val effectsJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            whisperVm.effects.collect { collectedEffects.add(it) }
        }
        advanceUntilIdle()

        whisperVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()

        whisperVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        val state = whisperVm.uiState.value
        assertFalse(state.isRecording)
        assertNull(state.reviewSheetPendingBatch)
        assertTrue(state.showFallbackManualSheet, "Expected fallback manual sheet to open on EmptyResult")
        val hasMessage = state.userErrorMessage != null ||
            collectedEffects.any { it is ExpenseEffect.ShowToast }
        assertTrue(hasMessage, "Expected toast or userErrorMessage to be shown when EmptyResult occurs")
        effectsJob.cancel()
    }

    @Test
    fun testWhisperErrorAudioCaptureShowsErrorMessage() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber()
        val fakeRecorder = FakeAudioRecorder(errorToEmitOnStart = SpeechError.AudioCapture)
        val whisperVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        val collectedEffects = mutableListOf<ExpenseEffect>()
        val effectsJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            whisperVm.effects.collect { collectedEffects.add(it) }
        }
        advanceUntilIdle()

        whisperVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()

        val state = whisperVm.uiState.value
        assertFalse(state.isRecording)
        assertTrue(state.showFallbackManualSheet, "Expected fallback manual sheet to open on AudioCapture error")
        val hasErrorFeedback = state.userErrorMessage != null ||
            collectedEffects.any { it is ExpenseEffect.ShowToast }
        assertTrue(hasErrorFeedback, "Expected user error message or toast on AudioCapture error")
        effectsJob.cancel()
    }

    @Test
    fun testWhisperErrorPermissionDeniedShowsRationaleDialog() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber()
        val fakeRecorder = FakeAudioRecorder(errorToEmitOnStart = SpeechError.PermissionDenied)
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

        val state = whisperVm.uiState.value
        assertFalse(state.isRecording)
        assertFalse(state.showFallbackManualSheet, "Expected fallback manual sheet NOT to open on PermissionDenied")
        assertTrue(
            state.showPermissionRationaleDialog || state.showPermissionRationaleSheet,
            "Expected microphone permission rationale sheet/dialog to be displayed"
        )
    }

    @Test
    fun testWhisperTranscriberAndRecorderReleasedWhenViewModelCleared() = runTest(testDispatcher) {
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

        assertEquals(0, fakeTranscriber.releaseCount)
        assertEquals(0, fakeRecorder.releaseCount)

        whisperVm.onCleared()

        assertEquals(1, fakeTranscriber.releaseCount)
        assertEquals(1, fakeRecorder.releaseCount)
    }

    @Test
    fun testWhisperRecordingAmplitudeUpdatesState() = runTest(testDispatcher) {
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

        fakeRecorder.emitAmplitude(0.72f)
        assertEquals(0.72f, whisperVm.uiState.value.recordingAmplitude, "Audio recorder amplitude must propagate to ExpenseUiState")

        // Amplitude clamping boundaries
        fakeRecorder.emitAmplitude(1.5f)
        assertEquals(1.0f, whisperVm.uiState.value.recordingAmplitude, "Amplitude above 1.0f must be clamped to 1.0f")

        fakeRecorder.emitAmplitude(-0.5f)
        assertEquals(0.0f, whisperVm.uiState.value.recordingAmplitude, "Amplitude below 0.0f must be clamped to 0.0f")
    }

    @Test
    fun testWhisperStopRecordingNullPcmShowsErrorFeedback() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber()
        val fakeRecorder = FakeAudioRecorder(recordedPcm = null)
        val whisperVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        val collectedEffects = mutableListOf<ExpenseEffect>()
        val effectsJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            whisperVm.effects.collect { collectedEffects.add(it) }
        }
        advanceUntilIdle()

        whisperVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()

        whisperVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        val state = whisperVm.uiState.value
        assertFalse(state.isRecording)
        assertNull(state.reviewSheetPendingBatch)
        val hasFeedback = state.userErrorMessage != null ||
            collectedEffects.any { it is ExpenseEffect.ShowToast }
        assertTrue(hasFeedback, "Expected user error feedback when recorded PCM is null")
        effectsJob.cancel()
    }

    @Test
    fun testDismissPermissionRationaleDialog() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber()
        val fakeRecorder = FakeAudioRecorder(errorToEmitOnStart = SpeechError.PermissionDenied)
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

        val stateBeforeDismiss = whisperVm.uiState.value
        assertTrue(
            stateBeforeDismiss.showPermissionRationaleDialog || stateBeforeDismiss.showPermissionRationaleSheet,
            "Permission rationale dialog/sheet must be visible following mic permission denial"
        )

        whisperVm.handleIntent(ExpenseIntent.DismissPermissionRationale)
        advanceUntilIdle()

        val state = whisperVm.uiState.value
        assertFalse(state.showPermissionRationaleDialog, "showPermissionRationaleDialog must be dismissed")
        assertFalse(state.showPermissionRationaleSheet, "showPermissionRationaleSheet must be dismissed")
    }

    @Test
    fun testWhisperVadSilenceShowsFallbackManualSheetWithoutHanging() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber()
        // Pure zero silence PCM (2 seconds)
        val silencePcm = ShortArray(32000) { 0 }
        val fakeRecorder = FakeAudioRecorder(recordedPcm = silencePcm)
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

        whisperVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        val state = whisperVm.uiState.value
        assertFalse(state.isRecording, "Recording must be stopped")
        assertEquals(ProcessingStage.IDLE, state.processingStage, "Processing stage must be IDLE")
        assertNull(state.reviewSheetPendingBatch, "Pending batch must be null on pure silence")
        assertTrue(state.showFallbackManualSheet, "showFallbackManualSheet must open immediately on VAD silence")
        assertNotNull(state.userErrorMessage, "userErrorMessage must indicate no speech detected")
    }

    @Test
    fun testWhisperTranscriptionTimeoutTransitionsToFallbackSheet() = runTest(testDispatcher) {
        // Transcriber delay exceeding dynamic timeout (e.g. 35 seconds)
        val fakeTranscriber = FakeTranscriber(delayMs = 35_000L)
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

        whisperVm.handleIntent(ExpenseIntent.StopRecording)
        // Advance virtual time by 31 seconds to trigger dynamic timeout
        testScheduler.advanceTimeBy(31_000L)
        advanceUntilIdle()

        val state = whisperVm.uiState.value
        assertFalse(state.isRecording, "Recording must be stopped")
        assertEquals(ProcessingStage.IDLE, state.processingStage, "Processing stage must reset to IDLE on timeout")
        assertNull(state.reviewSheetPendingBatch, "Pending batch must be null on timeout")
        assertTrue(state.showFallbackManualSheet, "showFallbackManualSheet must open when transcription times out")
        assertNotNull(state.userErrorMessage, "userErrorMessage must be populated on timeout")
    }

    @Test
    fun testFallbackManualTextParseTransitionsDirectlyToReviewSheet() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber()
        val fakeRecorder = FakeAudioRecorder(recordedPcm = ShortArray(16000) { 0 })
        val whisperVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        advanceUntilIdle()

        // 1. Simulate silence triggering fallback manual sheet
        whisperVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        whisperVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        assertTrue(whisperVm.uiState.value.showFallbackManualSheet, "Fallback sheet must be visible")
        assertNull(whisperVm.uiState.value.reviewSheetPendingBatch)

        // 2. User submits manual text from the fallback sheet
        whisperVm.handleIntent(ExpenseIntent.ParseManualSpeechText("عشاء ب 80 شيكل"))
        advanceUntilIdle()

        val state = whisperVm.uiState.value
        assertFalse(state.showFallbackManualSheet, "Fallback sheet must close when manual text is parsed")
        assertEquals(ProcessingStage.IDLE, state.processingStage, "Processing stage must be IDLE")
        assertNotNull(state.reviewSheetPendingBatch, "ExpenseReviewSheet pending batch must be populated")
        assertEquals(1, state.reviewSheetPendingBatch!!.items.size)
        assertEquals(80.0, state.reviewSheetPendingBatch!!.items.first().amount)

        // 3. User confirms batch from ReviewSheet
        whisperVm.handleIntent(ExpenseIntent.ConfirmBatch(state.reviewSheetPendingBatch!!))
        advanceUntilIdle()

        assertEquals(1, whisperVm.uiState.value.recentExpenses.size, "Confirmed expense must be persisted")
        assertEquals("عشاء", whisperVm.uiState.value.recentExpenses.first().title)
    }

    @Test
    fun testWhisperModelNotReadyDoesNotStartRecordingAndOpensFallback() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber(isModelReadyState = false)
        val fakeRecorder = FakeAudioRecorder()
        val whisperOnlyVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        advanceUntilIdle()

        whisperOnlyVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()

        assertEquals(0, fakeRecorder.startRecordingCount, "Whisper recorder must not start when model is missing")
        val state = whisperOnlyVm.uiState.value
        assertFalse(state.isHardwareSpeechAvailable)
        assertFalse(state.isRecording, "ViewModel must not enter recording state when model is not ready")
        assertTrue(state.showFallbackManualSheet, "Manual fallback sheet must open with explicit error")
        assertNotNull(state.userErrorMessage)
    }

    @Test
    fun testWhisperStopRecordingStopsAudioRecorderCleanly() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber(isModelReadyState = true, transcribeResultText = "قهوة ب 15 شيكل")
        val fakeRecorder = FakeAudioRecorder(recordedPcm = ShortArray(16000) { 1000 })
        val whisperOnlyVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        advanceUntilIdle()

        whisperOnlyVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        assertTrue(whisperOnlyVm.uiState.value.isRecording, "ViewModel must be recording via Whisper")
        assertEquals(1, fakeRecorder.startRecordingCount)

        whisperOnlyVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        assertEquals(1, fakeRecorder.stopRecordingCount, "audioRecorder.stopRecording must be invoked")
        assertFalse(whisperOnlyVm.uiState.value.isRecording, "Recording state must reset to false")
    }

    @Test
    fun testWhisperRecognitionTransitionsToReadyAndFinishProcessingReachesIdle() = runTest(testDispatcher) {
        val fakeTranscriber = FakeTranscriber(isModelReadyState = true, transcribeResultText = "فاتورة كهرباء 150 شيكل")
        val fakeRecorder = FakeAudioRecorder()
        val whisperOnlyVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeRecorder
        )
        advanceUntilIdle()

        whisperOnlyVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        whisperOnlyVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        val readyState = whisperOnlyVm.uiState.value
        assertEquals(ProcessingStage.READY, readyState.processingStage)
        assertNotNull(readyState.reviewSheetPendingBatch)
        assertEquals(150.0, readyState.reviewSheetPendingBatch!!.items.first().amount)
        assertEquals(ExpenseCategory.BILLS, readyState.reviewSheetPendingBatch!!.items.first().category)

        // Overlay animation completes and signals ready finished
        whisperOnlyVm.handleIntent(ExpenseIntent.FinishProcessingReady)
        advanceUntilIdle()

        val idleState = whisperOnlyVm.uiState.value
        assertEquals(ProcessingStage.IDLE, idleState.processingStage, "processingStage must transition to IDLE so review sheet opens")
        assertNotNull(idleState.reviewSheetPendingBatch)
    }

    @Test
    fun testReviewSheetParseLocalizedArabicNumerals() {
        assertEquals(50.0, parseLocalizedAmount("٥٠"))
        assertEquals(12.5, parseLocalizedAmount("١٢٫٥"))
        assertEquals(12.5, parseLocalizedAmount("١٢.٥"))
        assertEquals(100.0, parseLocalizedAmount("100"))
        assertEquals(0.5, parseLocalizedAmount("٠٫٥"))
        assertNull(parseLocalizedAmount(""))
        assertNull(parseLocalizedAmount("   "))
    }

    @Test
    fun testOpenDraftReviewSheetInitializesEditableEmptyDraft() = runTest(testDispatcher) {
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.reviewSheetPendingBatch)

        viewModel.handleIntent(ExpenseIntent.OpenDraftReviewSheet("ملاحظة سريعة"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNotNull(state.reviewSheetPendingBatch, "reviewSheetPendingBatch must be created")
        assertEquals(ProcessingStage.IDLE, state.processingStage)
        assertFalse(state.showFallbackManualSheet)
        val draftItem = state.reviewSheetPendingBatch!!.items.first()
        assertEquals(0.0, draftItem.amount, "Initial draft amount must be 0.0")
        assertEquals("", draftItem.title, "Initial draft title must be empty for user input")
        assertEquals("ملاحظة سريعة", draftItem.rawSpokenText)
    }

    @Test
    fun testRequestDeleteRequiresConfirmationAndDismissalLeavesListIntact() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين ب 50 شيكل"))
        advanceUntilIdle()
        val batch = viewModel.uiState.value.reviewSheetPendingBatch!!
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(batch))
        advanceUntilIdle()

        val item = viewModel.uiState.value.recentExpenses.first()

        // 1. Request delete -> item remains until confirmed
        viewModel.handleIntent(ExpenseIntent.RequestDelete(item))
        advanceUntilIdle()
        assertEquals(CardAction.Delete(item), viewModel.uiState.value.pendingCardAction)
        assertEquals(1, viewModel.uiState.value.recentExpenses.size)

        // 2. Dismiss -> action cancelled, item remains
        viewModel.handleIntent(ExpenseIntent.DismissPendingAction)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.pendingCardAction)
        assertEquals(1, viewModel.uiState.value.recentExpenses.size)

        // 3. Confirm -> action executed
        viewModel.handleIntent(ExpenseIntent.RequestDelete(item))
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.ConfirmPendingAction)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.pendingCardAction)
        assertEquals(0, viewModel.uiState.value.recentExpenses.size)
    }

    @Test
    fun testRepeatExpenseGeneratesNewUniqueIdAndPreservesFields() = runTest(testDispatcher) {
        advanceUntilIdle()
        val originalItem = ExpenseItem(
            id = "exp_orig_01",
            title = "قهوة وحلا",
            amount = 35.0,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = 1000000L,
            payer = Payer("u1", "أنا", true)
        )
        repository.saveExpense(originalItem)
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.RepeatExpense(originalItem))
        advanceUntilIdle()

        val list = viewModel.uiState.value.recentExpenses
        assertEquals(2, list.size)
        val repeated = list.first { it.id != originalItem.id }

        assertTrue(repeated.id.isNotBlank() && repeated.id != originalItem.id)
        assertTrue(repeated.timestamp >= originalItem.timestamp)
        assertEquals(originalItem.title, repeated.title)
        assertEquals(originalItem.amount, repeated.amount)
        assertEquals(originalItem.currency, repeated.currency)
        assertEquals(originalItem.category, repeated.category)
        assertEquals(originalItem.payer, repeated.payer)
    }

    @Test
    fun testDeleteThenUndoCycleAndConsecutiveDeletes() = runTest(testDispatcher) {
        advanceUntilIdle()
        val itemA = ExpenseItem(id = "item_A", title = "بنزين", amount = 50.0, currency = "₪", category = ExpenseCategory.TRANSPORT, timestamp = 2000L)
        val itemB = ExpenseItem(id = "item_B", title = "قهوة", amount = 10.0, currency = "₪", category = ExpenseCategory.DINING, timestamp = 1000L)
        repository.saveExpense(itemB)
        repository.saveExpense(itemA)
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.recentExpenses.size)

        // Delete item A
        viewModel.handleIntent(ExpenseIntent.DeleteExpense(itemA.id))
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.recentExpenses.size)

        // Undo -> restores item A
        viewModel.handleIntent(ExpenseIntent.UndoLast)
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.recentExpenses.size)
        assertTrue(viewModel.uiState.value.recentExpenses.any { it.id == itemA.id })

        // Consecutive deletes: delete A then delete B
        viewModel.handleIntent(ExpenseIntent.DeleteExpense(itemA.id))
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.DeleteExpense(itemB.id))
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.recentExpenses.size)

        // Undo restores only the last operation (item B)
        viewModel.handleIntent(ExpenseIntent.UndoLast)
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.recentExpenses.size)
        assertEquals(itemB.id, viewModel.uiState.value.recentExpenses.first().id)
    }

    @Test
    fun testChangeCategorySupportsUndo() = runTest(testDispatcher) {
        advanceUntilIdle()
        val item = ExpenseItem(id = "item_cat", title = "شراء دواء", amount = 40.0, currency = "₪", category = ExpenseCategory.GENERAL, timestamp = 3000L)
        repository.saveExpense(item)
        advanceUntilIdle()

        // Change category to HEALTH
        viewModel.handleIntent(ExpenseIntent.ChangeCategory(item, ExpenseCategory.HEALTH))
        advanceUntilIdle()
        assertEquals(ExpenseCategory.HEALTH, viewModel.uiState.value.recentExpenses.first().category)

        // Undo restores previous category GENERAL
        viewModel.handleIntent(ExpenseIntent.UndoLast)
        advanceUntilIdle()
        assertEquals(ExpenseCategory.GENERAL, viewModel.uiState.value.recentExpenses.first().category)
    }

    @Test
    fun testExportExcelReportWorkflow() = runTest(testDispatcher) {
        advanceUntilIdle()
        val item = ExpenseItem(id = "item_exp", title = "سوبرماركت", amount = 85.0, currency = "₪", category = ExpenseCategory.GROCERIES, timestamp = 4000L)
        repository.saveExpense(item)
        advanceUntilIdle()

        viewModel.handleIntent(ExpenseIntent.ExportExcelReport)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isExportingReport)
        assertNotNull(state.exportSuccessPath)
        assertTrue(state.exportSuccessSize > 0L)
        assertTrue(state.exportSuccessName?.endsWith(".xlsx") == true)
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", state.exportMimeType)

        viewModel.handleIntent(ExpenseIntent.DismissExportResult)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.exportSuccessPath)
    }

    @Test
    fun testEditExpenseAndConfirmBatchDoesNotDuplicateItemInState() = runTest(testDispatcher) {
        advanceUntilIdle()
        val item = ExpenseItem(
            id = "exp_1795081036881_708",
            title = "قهوة",
            amount = 12.0,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = 5000L
        )
        repository.saveExpense(item)
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.recentExpenses.size)

        // Trigger edit on the item
        viewModel.handleIntent(ExpenseIntent.EditExpense(item))
        advanceUntilIdle()
        val pendingBatch = viewModel.uiState.value.reviewSheetPendingBatch
        assertNotNull(pendingBatch)
        assertEquals("exp_1795081036881_708", pendingBatch.items.first().id)

        // User edits title/amount and confirms batch
        val modifiedBatch = pendingBatch.copy(
            items = listOf(pendingBatch.items.first().copy(title = "قهوة تركي", amount = 14.0))
        )
        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(modifiedBatch))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.recentExpenses.size, "Editing and confirming batch must not create duplicate items with identical ID")
        assertEquals(1, state.filteredExpenses.size)
        assertEquals("exp_1795081036881_708", state.recentExpenses.first().id)
        assertEquals("قهوة تركي", state.recentExpenses.first().title)
        assertEquals(14.0, state.recentExpenses.first().amount)
    }

    @Test
    fun testFilteredExpensesAndRecentExpensesStrictlyUniqueUnderSearchAndFilter() = runTest(testDispatcher) {
        advanceUntilIdle()
        val item1 = ExpenseItem(
            id = "exp_unique_1",
            title = "بنزين للسيارة",
            amount = 50.0,
            currency = "₪",
            category = ExpenseCategory.TRANSPORT,
            timestamp = 1000L
        )
        val item2 = ExpenseItem(
            id = "exp_unique_2",
            title = "بنزين للمولد",
            amount = 30.0,
            currency = "₪",
            category = ExpenseCategory.TRANSPORT,
            timestamp = 2000L
        )
        repository.saveExpense(item1)
        repository.saveExpense(item2)
        advanceUntilIdle()

        // Filter by TRANSPORT
        viewModel.handleIntent(ExpenseIntent.FilterByCategory(ExpenseCategory.TRANSPORT))
        advanceUntilIdle()
        val filtered1 = viewModel.uiState.value.filteredExpenses
        assertEquals(2, filtered1.size)
        assertEquals(filtered1.size, filtered1.map { it.id }.toSet().size, "Filtered items must have unique IDs")

        // Search for "بنزين"
        viewModel.handleIntent(ExpenseIntent.SearchExpenses("بنزين"))
        advanceUntilIdle()
        val filtered2 = viewModel.uiState.value.filteredExpenses
        assertEquals(2, filtered2.size)
        assertEquals(filtered2.size, filtered2.map { it.id }.toSet().size, "Filtered items under search must have unique IDs")
    }

    @Test
    fun testStopWhisperRecordingPassesDynamicPromptWithCurrencyAndLedgerContacts() = runTest(testDispatcher) {
        preferences.setPreferredCurrency("ر.س")

        val self = Payer("self", "أنا", isCurrentUser = true)
        val tariq = Payer("p_tariq", "طارق", isCurrentUser = false)
        val mazen = Payer("p_mazen", "مازن", isCurrentUser = false)
        val deletedGhost = Payer("p_deleted", "محذوف", isCurrentUser = false)

        storage.saveExpense(
            ExpenseItem(
                id = "exp_rec_prompt_1",
                title = "عشاء عمل",
                amount = 120.0,
                currency = "ر.س",
                category = ExpenseCategory.DINING,
                timestamp = 10_000L,
                payer = self,
                recordType = ExpenseRecordType.RECEIVABLE,
                myShare = 0.0,
                split = ExpenseSplit(
                    totalAmount = 120.0,
                    payer = self,
                    participants = listOf(self, tariq),
                    amountPerPerson = 60.0,
                    allocations = listOf(Allocation(id = "alloc_t1", party = tariq, amount = 120.0))
                )
            )
        )
        storage.saveExpense(
            ExpenseItem(
                id = "exp_pay_prompt_2",
                title = "قهوة",
                amount = 30.0,
                currency = "ر.س",
                category = ExpenseCategory.DINING,
                timestamp = 20_000L,
                payer = mazen,
                recordType = ExpenseRecordType.PAYABLE
            )
        )
        storage.saveExpense(
            ExpenseItem(
                id = "exp_deleted_prompt_3",
                title = "محذوف",
                amount = 90.0,
                currency = "ر.س",
                category = ExpenseCategory.GENERAL,
                timestamp = 30_000L,
                payer = deletedGhost,
                deletedAt = 31_000L
            )
        )

        val localTranscriber = FakeTranscriber(transcribeResultText = "بنزين بخمسين ريال")
        val localRecorder = FakeAudioRecorder()
        val promptVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = localTranscriber,
            audioRecorder = localRecorder
        )
        advanceUntilIdle()

        promptVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        promptVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        val config = localTranscriber.lastConfig
        assertNotNull(config, "Expected transcriber to receive WhisperModelConfig")
        assertEquals("ar", config.language)
        assertFalse(config.translate)
        assertTrue(
            config.initialPrompt.contains("ريال"),
            "Dynamic initialPrompt must include active currency phrase for ر.س: ${config.initialPrompt}"
        )
        assertTrue(
            config.initialPrompt.contains("طارق"),
            "Dynamic initialPrompt must include ReceivablesLedger contact 'طارق': ${config.initialPrompt}"
        )
        assertTrue(
            config.initialPrompt.contains("مازن"),
            "Dynamic initialPrompt must include external payer 'مازن': ${config.initialPrompt}"
        )
        assertFalse(
            config.initialPrompt.contains("محذوف"),
            "Dynamic initialPrompt must exclude soft-deleted contact names: ${config.initialPrompt}"
        )
        assertTrue(
            config.initialPrompt.length <= 360,
            "Dynamic initialPrompt must stay bounded <= 360 chars, got ${config.initialPrompt.length}"
        )
    }

    @Test
    fun testStopWhisperRecordingUpdatesDynamicPromptWhenCurrencyChanges() = runTest(testDispatcher) {
        val localTranscriber = FakeTranscriber(transcribeResultText = "قهوة بعشرة دولار")
        val localRecorder = FakeAudioRecorder()
        val promptVm = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = localTranscriber,
            audioRecorder = localRecorder
        )
        advanceUntilIdle()

        promptVm.handleIntent(ExpenseIntent.SetPreferredCurrency("$"))
        advanceUntilIdle()

        promptVm.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        promptVm.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        val config = localTranscriber.lastConfig
        assertNotNull(config)
        assertTrue(
            config.initialPrompt.contains("دولار"),
            "Updated currency '$' must propagate to dynamic initialPrompt: ${config.initialPrompt}"
        )
    }

    @Test
    fun testTempVoiceAudioCacheCleanedOnConfirmBatch() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        val pendingBatch = viewModel.uiState.value.reviewSheetPendingBatch
        assertNotNull(pendingBatch)
        assertEquals(0, fakeAudioRecorder.clearTempAudioCacheCount)

        viewModel.handleIntent(ExpenseIntent.ConfirmBatch(pendingBatch))
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.reviewSheetPendingBatch)
        assertEquals(
            1,
            fakeAudioRecorder.clearTempAudioCacheCount,
            "Temporary voice audio cache must be cleaned up after confirming batch"
        )
    }

    @Test
    fun testTempVoiceAudioCacheCleanedOnDismissReviewSheet() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.CheckPermissionsAndStartRecord)
        advanceUntilIdle()
        viewModel.handleIntent(ExpenseIntent.StopRecording)
        advanceUntilIdle()

        assertNotNull(viewModel.uiState.value.reviewSheetPendingBatch)
        assertEquals(0, fakeAudioRecorder.clearTempAudioCacheCount)

        viewModel.handleIntent(ExpenseIntent.DismissReviewSheet)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.reviewSheetPendingBatch)
        assertEquals(
            1,
            fakeAudioRecorder.clearTempAudioCacheCount,
            "Temporary voice audio cache must be cleaned up after dismissing review sheet"
        )
    }

    @Test
    fun testClearAllLocalDataWipesRepositoryAndAudioCache() = runTest(testDispatcher) {
        var clearSessionAudioCount = 0
        val fakePlaybackController = object : VoicePlaybackController {
            override var isPlaying: Boolean = false
            override var hasSessionAudio: Boolean = true
            override fun cacheSessionAudio(pcm16kMono: ShortArray) { hasSessionAudio = true }
            override fun togglePlayPause(
                onPlaybackStateChanged: (Boolean) -> Unit,
                onPlaybackCompleted: () -> Unit
            ) {}
            override fun stop() { isPlaying = false }
            override fun clearSessionAudio() {
                clearSessionAudioCount++
                hasSessionAudio = false
                isPlaying = false
            }
            override fun cleanupStaleTempFiles() {}
            override fun release() {}
        }

        val vmWithPlayback = ExpenseViewModel(
            repository = repository,
            preferences = preferences,
            parser = parser,
            transcriber = fakeTranscriber,
            audioRecorder = fakeAudioRecorder,
            playbackController = fakePlaybackController
        )
        advanceUntilIdle()

        // Seed expenses
        vmWithPlayback.handleIntent(ExpenseIntent.ParseManualSpeechText("بنزين ب 50 شيكل"))
        advanceUntilIdle()
        val batch = vmWithPlayback.uiState.value.reviewSheetPendingBatch
        assertNotNull(batch)
        vmWithPlayback.handleIntent(ExpenseIntent.ConfirmBatch(batch))
        advanceUntilIdle()
        assertEquals(1, repository.getAllExpenses().size)
        assertEquals(50.0, vmWithPlayback.uiState.value.todayTotal)

        val clearCountBefore = fakeAudioRecorder.clearTempAudioCacheCount
        val sessionClearBefore = clearSessionAudioCount

        val collectedEffects = mutableListOf<ExpenseEffect>()
        val effectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            vmWithPlayback.effects.collect { collectedEffects.add(it) }
        }

        // Trigger ClearAllLocalData
        vmWithPlayback.handleIntent(ExpenseIntent.ClearAllLocalData)
        advanceUntilIdle()
        effectJob.cancel()

        assertTrue(repository.getAllExpenses().isEmpty(), "Repository expenses must be wiped")
        assertTrue(storage.getAllExpenses().isEmpty(), "Underlying storage must be wiped")
        assertTrue(vmWithPlayback.uiState.value.recentExpenses.isEmpty())
        assertTrue(vmWithPlayback.uiState.value.filteredExpenses.isEmpty())
        assertEquals(0.0, vmWithPlayback.uiState.value.todayTotal)
        assertEquals(0.0, vmWithPlayback.uiState.value.weeklyTotal)
        assertFalse(vmWithPlayback.uiState.value.hasVoicePlaybackAudio)
        assertEquals(sessionClearBefore + 1, clearSessionAudioCount, "VoicePlaybackController.clearSessionAudio() must be called")
        assertEquals(clearCountBefore + 1, fakeAudioRecorder.clearTempAudioCacheCount, "AudioRecorder temp cache must be cleared")
        assertTrue(
            collectedEffects.contains(ExpenseEffect.ShowToast("تم مسح جميع البيانات المحلية")),
            "Must emit ShowToast(\"تم مسح جميع البيانات المحلية\"), got: $collectedEffects"
        )
    }
}
