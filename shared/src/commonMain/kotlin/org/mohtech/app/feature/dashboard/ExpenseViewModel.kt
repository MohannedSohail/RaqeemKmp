package org.mohtech.app.feature.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Clock
import org.mohtech.app.ai.audio.AudioProcessor
import org.mohtech.app.ai.audio.VoiceActivityDetector
import org.mohtech.app.ai.audio.VoicePlaybackController
import org.mohtech.app.ai.audio.VadResult
import org.mohtech.app.ai.nlp.LocalDialectExpenseParser
import org.mohtech.app.ai.nlp.TranscriptNormalizer
import org.mohtech.app.ai.whisper.LocalSpeechTranscriber
import org.mohtech.app.ai.whisper.RawAudioRecorder
import org.mohtech.app.ai.whisper.SpeechError
import org.mohtech.app.ai.whisper.TranscribeResult
import org.mohtech.app.ai.whisper.WhisperModelConfig
import org.mohtech.app.ai.whisper.WhisperPromptBuilder
import org.mohtech.app.core.haptics.HapticKind
import org.mohtech.app.data.accounting.ExpenseSplitSplitter
import org.mohtech.app.data.accounting.ReceivablesLedger
import org.mohtech.app.data.model.ExpenseBatch
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.data.model.ExpenseRecordType
import org.mohtech.app.data.model.Payer
import org.mohtech.app.data.model.ProofType
import org.mohtech.app.data.repository.ExpenseRepository
import org.mohtech.app.data.storage.AppPreferences
import org.mohtech.app.feature.reports.ExportNamer
import org.mohtech.app.feature.reports.PdfReportWriter
import org.mohtech.app.feature.reports.ReportBuilder
import org.mohtech.app.feature.reports.ReportPeriod
import org.mohtech.app.feature.reports.XlsxWriter
import org.mohtech.app.feature.reports.writeExportFileToCache

class ExpenseViewModel(
    private val repository: ExpenseRepository,
    private val preferences: AppPreferences,
    private val parser: LocalDialectExpenseParser = LocalDialectExpenseParser(),
    private val transcriber: LocalSpeechTranscriber? = null,
    private val audioRecorder: RawAudioRecorder? = null,
    private val playbackController: VoicePlaybackController? = null,
    private val computeDispatcher: kotlinx.coroutines.CoroutineDispatcher? = null
) : ViewModel() {

    private suspend fun <T> withCompute(block: () -> T): T {
        val dispatcher = computeDispatcher
        return if (dispatcher != null) kotlinx.coroutines.withContext(dispatcher) { block() } else block()
    }

    private var processingJob: kotlinx.coroutines.Job? = null
    private var recordingStartTimeMs: Long = 0L
    private var smsSequence: Long = 1000L
    private var cachedAllExpenses: List<ExpenseItem> = emptyList()

    private val _uiState = MutableStateFlow(
        ExpenseUiState(
            activeCurrency = preferences.getPreferredCurrency(),
            isOnboardingDone = preferences.isOnboardingCompleted(),
            weeklyBudget = preferences.getWeeklyBudget(),
            weekStartDay = preferences.getWeekStartDay(),
            isHardwareSpeechAvailable = audioRecorder != null && transcriber != null && transcriber.isModelReady()
        )
    )
    val uiState: StateFlow<ExpenseUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<ExpenseEffect>()
    val effects: SharedFlow<ExpenseEffect> = _effects.asSharedFlow()

    init {
        try {
            playbackController?.cleanupStaleTempFiles()
        } catch (_: Throwable) {}
        handleIntent(ExpenseIntent.LoadInitialData)
    }

    fun handleIntent(intent: ExpenseIntent) {
        when (intent) {
            is ExpenseIntent.LoadInitialData -> loadInitialData()
            is ExpenseIntent.SelectTab -> selectTab(intent.tab)
            is ExpenseIntent.CheckPermissionsAndStartRecord -> startRecording()
            is ExpenseIntent.StopRecording -> stopRecording()
            is ExpenseIntent.CancelProcessing -> cancelProcessing()
            is ExpenseIntent.FinishProcessingReady -> finishProcessingReady()
            is ExpenseIntent.ToggleVoicePlayback -> toggleVoicePlayback()
            is ExpenseIntent.UpdateAmplitude -> updateAmplitude(intent.amplitude)
            is ExpenseIntent.ParseManualSpeechText -> parseManualSpeechText(intent.rawText)
            is ExpenseIntent.UpdatePendingRawText -> updatePendingRawText(intent.rawText)
            is ExpenseIntent.ReparsePendingText -> reparsePendingText(intent.rawText)
            is ExpenseIntent.ParseBankSms -> parseBankSms(intent.smsBody)
            is ExpenseIntent.ConfirmBatch -> confirmBatch(intent.batch)
            is ExpenseIntent.ConfirmSplitBatch -> confirmSplitBatch(intent.batch)
            is ExpenseIntent.DeleteExpense -> deleteExpense(intent.expenseId)
            is ExpenseIntent.RestoreExpense -> restoreExpense(intent.item)
            is ExpenseIntent.EditExpense -> editExpense(intent.item)
            is ExpenseIntent.FilterByCategory -> filterByCategory(intent.category)
            is ExpenseIntent.SearchExpenses -> searchExpenses(intent.query)
            is ExpenseIntent.UpdateWeeklyBudget -> updateWeeklyBudget(intent.budget)
            is ExpenseIntent.SetWeeklyBudget -> setWeeklyBudget(intent.budget)
            is ExpenseIntent.SetWeekStartDay -> setWeekStartDay(intent.dayIso)
            is ExpenseIntent.SetPreferredCurrency -> setPreferredCurrency(intent.currency)
            is ExpenseIntent.OpenBudgetEditor -> _uiState.update { it.copy(showBudgetEditor = true) }
            is ExpenseIntent.DismissBudgetEditor -> _uiState.update { it.copy(showBudgetEditor = false) }
            is ExpenseIntent.RequestDelete -> requestDelete(intent.item)
            is ExpenseIntent.RequestRepeat -> requestRepeat(intent.item)
            is ExpenseIntent.RepeatExpense -> repeatExpense(intent.item)
            is ExpenseIntent.ChangeCategory -> changeCategory(intent.item, intent.newCategory)
            is ExpenseIntent.ConfirmPendingAction -> confirmPendingAction()
            is ExpenseIntent.DismissPendingAction -> dismissPendingAction()
            is ExpenseIntent.UndoLast -> undoLast()
            is ExpenseIntent.ClearHighlight -> _uiState.update { it.copy(highlightedExpenseId = null) }
            is ExpenseIntent.SelectReportPeriod -> selectReportPeriod(intent.period)
            is ExpenseIntent.ExportExcelReport -> exportExcelReport()
            is ExpenseIntent.ExportPdfReport -> exportPdfReport()
            is ExpenseIntent.DismissExportResult -> dismissExportResult()
            is ExpenseIntent.OpenManualSheet -> openManualSheet()
            is ExpenseIntent.OpenDraftReviewSheet -> openDraftReviewSheet(intent.initialText)
            is ExpenseIntent.DismissReviewSheet -> dismissReviewSheet()
            is ExpenseIntent.DismissFallbackSheet -> dismissFallbackSheet()
            is ExpenseIntent.DismissPermissionRationale -> dismissPermissionRationale()
            is ExpenseIntent.CompleteOnboarding -> completeOnboarding()
            is ExpenseIntent.OpenReceivables -> _uiState.update { it.copy(showReceivablesScreen = true) }
            is ExpenseIntent.CloseReceivables -> _uiState.update { it.copy(showReceivablesScreen = false) }
            is ExpenseIntent.RecordSettlement -> recordSettlement(
                expenseId = intent.expenseId,
                allocationId = intent.allocationId,
                amount = intent.amount,
                settledAt = intent.settledAt,
                note = intent.note
            )
            is ExpenseIntent.VoidSettlement -> voidSettlement(
                expenseId = intent.expenseId,
                settlementId = intent.settlementId
            )
            is ExpenseIntent.ExportReceivablesExcel -> exportReceivablesExcel()
            is ExpenseIntent.RenameParty -> renameParty(intent.oldName, intent.newName)
            is ExpenseIntent.MergeParties -> mergeParties(intent.sourceName, intent.targetName)
            is ExpenseIntent.ClearAllLocalData -> clearAllLocalData()
        }
    }

    private fun selectTab(tab: MainTab) {
        _uiState.update { it.copy(currentTab = tab) }
        viewModelScope.launch {
            _effects.emit(ExpenseEffect.Haptic(HapticKind.TICK))
        }
    }

    private fun loadInitialData() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            repository.initialize()

            repository.expensesFlow.collect { rawExpenses ->
                val allExpenses = rawExpenses.distinctBy { it.id }
                cachedAllExpenses = allExpenses
                val personalExpenses = allExpenses.filter { it.recordType != ExpenseRecordType.RECEIVABLE }
                val receivableExpenses = allExpenses.filter {
                    it.recordType == ExpenseRecordType.RECEIVABLE ||
                        it.recordType == ExpenseRecordType.PAYABLE ||
                        it.split != null
                }
                val todayTotal = repository.getTodayTotal()
                val weeklyTotal = repository.getWeeklyTotal()
                val currentFilter = _uiState.value.selectedCategoryFilter
                val currentSearch = _uiState.value.searchQuery.trim().lowercase()

                val filtered = personalExpenses.filter { item ->
                    val matchCat = currentFilter == null || item.category == currentFilter
                    val matchQuery = currentSearch.isEmpty() ||
                        item.title.lowercase().contains(currentSearch) ||
                        item.payer.name.lowercase().contains(currentSearch)
                    matchCat && matchQuery
                }.distinctBy { it.id }

                val currentPeriod = _uiState.value.selectedReportPeriod
                val report = ReportBuilder.buildReport(
                    expenses = allExpenses,
                    period = currentPeriod,
                    weekStartDayIso = preferences.getWeekStartDay()
                )

                val activeCur = preferences.getPreferredCurrency()
                val totalReceivables = ReceivablesLedger.getTotalRemaining(allExpenses, activeCur)

                _uiState.update { state ->
                    state.copy(
                        isLoading = false,
                        recentExpenses = personalExpenses,
                        filteredExpenses = filtered,
                        receivableExpenses = receivableExpenses,
                        todayTotal = todayTotal,
                        weeklyTotal = weeklyTotal,
                        weeklyBudget = preferences.getWeeklyBudget(),
                        weekStartDay = preferences.getWeekStartDay(),
                        activeCurrency = activeCur,
                        isOnboardingDone = preferences.isOnboardingCompleted(),
                        isHardwareSpeechAvailable = audioRecorder != null && transcriber != null && transcriber.isModelReady(),
                        reportData = report,
                        receivablesTotalRemaining = totalReceivables
                    )
                }
            }
        }
    }

    private fun startRecording() {
        viewModelScope.launch {
            if (_uiState.value.isRecording) return@launch
            _effects.emit(ExpenseEffect.TriggerHapticFeedback)
            _effects.emit(ExpenseEffect.Haptic(HapticKind.TICK))

            // Deterministic 100% on-device Whisper JNI pipeline
            if (audioRecorder != null && transcriber != null && transcriber.isModelReady()) {
                recordingStartTimeMs = Clock.System.now().toEpochMilliseconds()
                _uiState.update {
                    it.copy(
                        isRecording = true,
                        recordingAmplitude = 0f,
                        userErrorMessage = null,
                        showFallbackManualSheet = false,
                        reviewSheetPendingBatch = null
                    )
                }

                audioRecorder.startRecording(
                    onAmplitudeChanged = { amp ->
                        updateAmplitude(amp)
                    },
                    onError = { error ->
                        handleSpeechError(error)
                    }
                )
                return@launch
            }

            if (audioRecorder == null && transcriber != null) {
                handleSpeechError(SpeechError.AudioCapture)
            } else {
                handleSpeechError(SpeechError.ModelMissing)
            }
        }
    }

    private fun stopRecording() {
        if (!_uiState.value.isRecording) return

        if (audioRecorder != null) {
            stopWhisperRecording()
        } else {
            _uiState.update { it.copy(isRecording = false, recordingAmplitude = 0f) }
        }
    }

    private fun stopWhisperRecording() {
        val recorder = audioRecorder
        var audioCaptureFailed = false
        val pcm: ShortArray? = try {
            recorder?.stopRecording()
        } catch (_: Throwable) {
            audioCaptureFailed = true
            null
        } finally {
            _uiState.update {
                it.copy(
                    isRecording = false,
                    recordingAmplitude = 0f
                )
            }
        }

        if (audioCaptureFailed) {
            handleSpeechError(SpeechError.AudioCapture)
            return
        }

        if (pcm == null || pcm.isEmpty()) {
            handleSpeechError(SpeechError.EmptyResult)
            return
        }

        // Apply Voice Activity Detection (VAD) to trim silence and reject empty audio
        val vad = VoiceActivityDetector()
        val (speechPcm, speechDurationMs) = when (val vadResult = vad.process(pcm)) {
            is VadResult.Speech -> vadResult.trimmedPcm to vadResult.speechDurationMs
            is VadResult.NoSpeech -> {
                handleSpeechError(SpeechError.EmptyResult)
                return
            }
        }

        val transcriberEngine = transcriber
        if (transcriberEngine == null) {
            handleSpeechError(SpeechError.ModelMissing)
            return
        }

        // Retain recorded speech PCM in temp cache while ExpenseReviewSheet is open for playback verification
        try {
            playbackController?.cacheSessionAudio(speechPcm)
        } catch (_: Throwable) {}
        _uiState.update {
            it.copy(
                hasVoicePlaybackAudio = playbackController?.hasSessionAudio == true,
                isPlayingVoiceAudio = false
            )
        }

        val recordedDurationMs = if (recordingStartTimeMs > 0L) {
            maxOf(0L, Clock.System.now().toEpochMilliseconds() - recordingStartTimeMs)
        } else {
            speechDurationMs
        }
        recordingStartTimeMs = 0L
        val effectiveDurationMs = maxOf(recordedDurationMs, speechDurationMs)
        val dynamicTimeoutMs = (effectiveDurationMs * 4 + 15_000L).coerceIn(20_000L, 45_000L)

        val allKnownExpenses = (_uiState.value.recentExpenses + _uiState.value.receivableExpenses).distinctBy { it.id }
        val dynamicPrompt = WhisperPromptBuilder.buildInitialPrompt(
            activeCurrency = _uiState.value.activeCurrency,
            expenses = allKnownExpenses
        )
        val modelConfig = WhisperModelConfig(
            modelFileName = "ggml-small-q5_1.bin",
            language = "ar",
            translate = false,
            initialPrompt = dynamicPrompt,
            beamSize = 3
        )

        val speechChunks = vad.chunkBySilence(speechPcm, maxChunkSamples = AudioProcessor.SAMPLES_PER_25S_CHUNK)
            .ifEmpty { listOf(speechPcm) }

        processingJob?.cancel()
        processingJob = viewModelScope.launch {
            _uiState.update { it.copy(processingStage = ProcessingStage.FINALIZING_AUDIO) }
            _uiState.update { it.copy(processingStage = ProcessingStage.TRANSCRIBING) }

            try {
                val result = kotlinx.coroutines.withTimeoutOrNull(dynamicTimeoutMs) {
                    transcribeChunksInOrder(
                        transcriberEngine = transcriberEngine,
                        chunks = speechChunks,
                        config = modelConfig
                    )
                }

                if (result == null) {
                    _uiState.update {
                        it.copy(
                            processingStage = ProcessingStage.IDLE,
                            showFallbackManualSheet = true,
                            reviewSheetPendingBatch = null,
                            userErrorMessage = "استغرقت المعالجة وقتاً أطول من المتوقع، يمكنك إدخال المصروف يدوياً"
                        )
                    }
                    _effects.emit(ExpenseEffect.ShowToast("استغرقت المعالجة وقتاً أطول من المتوقع"))
                    return@launch
                }

                when (result) {
                    is TranscribeResult.Success -> {
                        val knownNames = allKnownExpenses.flatMap { exp ->
                            buildList {
                                if (!exp.payer.isCurrentUser) add(exp.payer.name)
                                exp.split?.participants?.filter { !it.isCurrentUser }?.forEach { add(it.name) }
                                exp.split?.allocations?.filter { !it.party.isCurrentUser }?.forEach { add(it.party.name) }
                            }
                        }.toSet()
                        val cleaned = org.mohtech.app.ai.nlp.ArabicSpeechPostProcessor.correctKnownContactNames(
                            org.mohtech.app.ai.nlp.ArabicSpeechPostProcessor.clean(result.text),
                            knownNames
                        )
                        if (cleaned.isNotBlank()) {
                            processRecognizedSpeech(cleaned)
                        } else {
                            handleSpeechError(SpeechError.EmptyResult)
                        }
                    }
                    is TranscribeResult.Failure -> {
                        handleSpeechError(result.error)
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                handleSpeechError(SpeechError.Unknown(t.message ?: "Transcription failed"))
            }
        }
    }

    private fun processRecognizedSpeech(text: String) {
        if (text.isBlank()) {
            handleSpeechError(SpeechError.EmptyResult)
            return
        }
        _uiState.update { it.copy(processingStage = ProcessingStage.UNDERSTANDING) }
        val now = Clock.System.now().toEpochMilliseconds()
        val normalized = TranscriptNormalizer.normalize(text)
        val initialBatch = parser.parseSpokenText(
            spokenText = normalized.normalizedText,
            defaultCurrency = _uiState.value.activeCurrency,
            currentTimestamp = now
        )
        val batch = initialBatch.copy(
            items = initialBatch.items.map { it.copy(rawSpokenText = text) }
        )
        _uiState.update {
            it.copy(
                processingStage = ProcessingStage.READY,
                reviewSheetPendingBatch = batch,
                showFallbackManualSheet = false,
                userErrorMessage = null
            )
        }
    }

    private suspend fun transcribeChunksInOrder(
        transcriberEngine: LocalSpeechTranscriber,
        chunks: List<ShortArray>,
        config: WhisperModelConfig
    ): TranscribeResult {
        val transcripts = mutableListOf<String>()
        var totalDurationMs = 0L
        var lastFailure: SpeechError? = null

        for (chunk in chunks) {
            when (val chunkResult = transcriberEngine.transcribe(chunk, config)) {
                is TranscribeResult.Success -> {
                    val trimmed = chunkResult.text.trim()
                    if (trimmed.isNotEmpty()) {
                        transcripts.add(trimmed)
                    }
                    totalDurationMs += chunkResult.durationMs
                }
                is TranscribeResult.Failure -> {
                    if (chunkResult.error !is SpeechError.EmptyResult) {
                        return chunkResult
                    }
                    lastFailure = chunkResult.error
                }
            }
        }

        return if (transcripts.isNotEmpty()) {
            TranscribeResult.Success(transcripts.joinToString(" "), totalDurationMs)
        } else {
            TranscribeResult.Failure(lastFailure ?: SpeechError.EmptyResult)
        }
    }

    private fun toggleVoicePlayback() {
        val controller = playbackController ?: return
        if (!controller.hasSessionAudio) {
            _uiState.update { it.copy(hasVoicePlaybackAudio = false, isPlayingVoiceAudio = false) }
            return
        }
        controller.togglePlayPause(
            onPlaybackStateChanged = { playing ->
                _uiState.update { it.copy(isPlayingVoiceAudio = playing) }
            },
            onPlaybackCompleted = {
                _uiState.update { it.copy(isPlayingVoiceAudio = false) }
            }
        )
    }

    private fun clearTempVoiceAudioCache() {
        try {
            playbackController?.clearSessionAudio()
        } catch (_: Throwable) {}
        try {
            audioRecorder?.clearTempAudioCache()
        } catch (_: Throwable) {}
        _uiState.update {
            it.copy(
                hasVoicePlaybackAudio = false,
                isPlayingVoiceAudio = false
            )
        }
    }

    private fun cancelProcessing() {
        processingJob?.cancel()
        processingJob = null
        recordingStartTimeMs = 0L
        try {
            if (audioRecorder?.isRecording() == true) {
                audioRecorder.stopRecording()
            }
        } catch (_: Throwable) {}
        clearTempVoiceAudioCache()
        _uiState.update {
            it.copy(
                processingStage = ProcessingStage.IDLE,
                isRecording = false,
                recordingAmplitude = 0f,
                reviewSheetPendingBatch = null
            )
        }
    }

    private fun handleSpeechError(error: SpeechError) {
        processingJob?.cancel()
        processingJob = null
        recordingStartTimeMs = 0L
        _uiState.update {
            it.copy(
                isRecording = false,
                recordingAmplitude = 0f,
                processingStage = ProcessingStage.IDLE,
                showFallbackManualSheet = error !is SpeechError.PermissionDenied,
                reviewSheetPendingBatch = null
            )
        }
        when (error) {
            is SpeechError.PermissionDenied -> {
                _uiState.update {
                    it.copy(
                        showFallbackManualSheet = false,
                        showPermissionRationaleDialog = true,
                        showPermissionRationaleSheet = true
                    )
                }
                viewModelScope.launch {
                    _effects.emit(ExpenseEffect.RequestMicPermission)
                    _effects.emit(ExpenseEffect.ShowToast("يرجى منح إذن استخدام الميكروفون"))
                }
            }
            is SpeechError.ModelMissing -> {
                _uiState.update {
                    it.copy(
                        showFallbackManualSheet = true,
                        userErrorMessage = "نموذج التعرف الصوتي غير متوفر"
                    )
                }
                viewModelScope.launch {
                    _effects.emit(ExpenseEffect.ShowToast("نموذج التعرف الصوتي غير متوفر"))
                }
            }
            is SpeechError.EmptyResult -> {
                _uiState.update {
                    it.copy(
                        showFallbackManualSheet = true,
                        userErrorMessage = "لم يتم التقاط أي كلام، يمكنك إدخال المصروف يدوياً"
                    )
                }
                viewModelScope.launch {
                    _effects.emit(ExpenseEffect.ShowToast("لم يتم التقاط أي كلام، حاول مجدداً"))
                }
            }
            is SpeechError.AudioCapture -> {
                _uiState.update {
                    it.copy(
                        showFallbackManualSheet = true,
                        userErrorMessage = "تعذر تسجيل الصوت من الميكروفون"
                    )
                }
                viewModelScope.launch {
                    _effects.emit(ExpenseEffect.ShowToast("تعذر تسجيل الصوت من الميكروفون"))
                }
            }
            is SpeechError.ModelLoadFailed, is SpeechError.InitializationFailed -> {
                _uiState.update {
                    it.copy(
                        showFallbackManualSheet = true,
                        userErrorMessage = "تعذر تحميل نموذج التعرف الصوتي"
                    )
                }
                viewModelScope.launch {
                    _effects.emit(ExpenseEffect.ShowToast("تعذر تحميل نموذج التعرف الصوتي"))
                }
            }
            is SpeechError.TranscriptionFailed -> {
                _uiState.update {
                    it.copy(
                        showFallbackManualSheet = true,
                        userErrorMessage = "فشلت عملية معالجة الصوت"
                    )
                }
                viewModelScope.launch {
                    _effects.emit(ExpenseEffect.ShowToast("فشلت عملية معالجة الصوت"))
                }
            }
            is SpeechError.OutOfMemory -> {
                _uiState.update {
                    it.copy(
                        showFallbackManualSheet = true,
                        userErrorMessage = "ذاكرة الجهاز غير كافية لمعالجة الصوت"
                    )
                }
                viewModelScope.launch {
                    _effects.emit(ExpenseEffect.ShowToast("ذاكرة الجهاز غير كافية لمعالجة الصوت"))
                }
            }
            is SpeechError.Unknown -> {
                val msg = error.message.ifBlank { "حدث خطأ غير متوقع أثناء المعالجة" }
                _uiState.update {
                    it.copy(
                        showFallbackManualSheet = true,
                        userErrorMessage = msg
                    )
                }
                viewModelScope.launch {
                    _effects.emit(ExpenseEffect.ShowToast(msg))
                }
            }
        }
    }

    private fun updateAmplitude(amplitude: Float) {
        _uiState.update { it.copy(recordingAmplitude = amplitude.coerceIn(0f, 1f)) }
    }

    private fun parseManualSpeechText(rawText: String) {
        if (rawText.isBlank()) return
        val now = Clock.System.now().toEpochMilliseconds()
        val normalized = TranscriptNormalizer.normalize(rawText)
        val initialBatch = parser.parseSpokenText(
            spokenText = normalized.normalizedText,
            defaultCurrency = _uiState.value.activeCurrency,
            currentTimestamp = now
        )
        val batch = initialBatch.copy(
            items = initialBatch.items.map { it.copy(rawSpokenText = rawText) }
        )

        _uiState.update {
            it.copy(
                isRecording = false,
                recordingAmplitude = 0f,
                processingStage = ProcessingStage.IDLE,
                reviewSheetPendingBatch = batch,
                showFallbackManualSheet = false,
                userErrorMessage = null
            )
        }
    }

    private fun updatePendingRawText(rawText: String) {
        _uiState.update { state ->
            val pendingBatch = state.reviewSheetPendingBatch ?: return@update state
            val updatedItems = pendingBatch.items.map { item ->
                item.copy(rawSpokenText = rawText)
            }
            state.copy(
                reviewSheetPendingBatch = pendingBatch.copy(items = updatedItems)
            )
        }
    }

    private fun reparsePendingText(rawText: String) {
        if (rawText.isBlank()) return
        val existingBatch = _uiState.value.reviewSheetPendingBatch
        val existingItems = existingBatch?.items.orEmpty()
        val fallbackReceiptPath = existingItems.firstNotNullOfOrNull { item ->
            item.receiptPhotoPath?.takeIf { it.isNotBlank() }
        }

        val now = Clock.System.now().toEpochMilliseconds()
        val normalized = TranscriptNormalizer.normalize(rawText)
        val parsedBatch = parser.parseSpokenText(
            spokenText = normalized.normalizedText,
            defaultCurrency = _uiState.value.activeCurrency,
            currentTimestamp = now
        )
        val updatedItems = parsedBatch.items.mapIndexed { index, item ->
            val existingItem = existingItems.getOrNull(index)
            val preservedReceiptPath = existingItem
                ?.receiptPhotoPath
                ?.takeIf { it.isNotBlank() }
                ?: fallbackReceiptPath
            val preservedProofType = if (preservedReceiptPath != null) {
                existingItem?.proofType?.takeIf { it != ProofType.NONE } ?: ProofType.RECEIPT_PHOTO
            } else {
                item.proofType
            }
            item.copy(
                rawSpokenText = rawText,
                receiptPhotoPath = preservedReceiptPath,
                proofType = preservedProofType
            )
        }
        val updatedBatch = parsedBatch.copy(
            batchId = existingBatch?.batchId ?: parsedBatch.batchId,
            items = updatedItems
        )

        _uiState.update {
            it.copy(
                isRecording = false,
                recordingAmplitude = 0f,
                processingStage = ProcessingStage.IDLE,
                reviewSheetPendingBatch = updatedBatch,
                showFallbackManualSheet = false,
                userErrorMessage = null
            )
        }
    }

    private fun parseBankSms(smsBody: String) {
        if (smsBody.isBlank()) return
        val now = Clock.System.now().toEpochMilliseconds()
        val proof = parser.parseBankSms(smsBody, now)

        if (proof != null) {
            val suffix = ++smsSequence
            val item = ExpenseItem(
                id = "exp_sms_${now}_$suffix",
                title = proof.merchant,
                amount = proof.extractedAmount,
                currency = proof.currency,
                category = ExpenseCategory.GROCERIES,
                timestamp = now,
                proofType = ProofType.BANK_SMS,
                proofDetails = proof,
                rawSpokenText = smsBody
            )
            val batch = ExpenseBatch(
                batchId = "batch_sms_${now}_$suffix",
                items = listOf(item),
                totalBatchAmount = item.amount,
                createdAt = now
            )
            _uiState.update { it.copy(reviewSheetPendingBatch = batch) }
        } else {
            viewModelScope.launch {
                _effects.emit(ExpenseEffect.ShowToast("لم نتمكن من قراءة الإشعار البنكي"))
            }
        }
    }

    private fun finishProcessingReady() {
        _uiState.update { it.copy(processingStage = ProcessingStage.IDLE) }
    }

    private fun confirmBatch(batch: ExpenseBatch) {
        viewModelScope.launch {
            repository.saveBatch(batch)
            clearTempVoiceAudioCache()
            _uiState.update {
                it.copy(
                    reviewSheetPendingBatch = null,
                    processingStage = ProcessingStage.IDLE
                )
            }
            _effects.emit(ExpenseEffect.TriggerHapticFeedback)
            _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))
            _effects.emit(ExpenseEffect.ShowToast("تم تسجيل المصروف بنجاح"))
        }
    }

    private fun confirmSplitBatch(batch: ExpenseBatch) {
        viewModelScope.launch {
            val splitItems = ExpenseSplitSplitter.splitBatch(
                batch = batch,
                nowEpochMs = Clock.System.now().toEpochMilliseconds()
            )
            val existingIds = repository.getAllExpenses().map { it.id }.toSet()
            val splitIds = splitItems.map { it.id }.toSet()
            val replacedSourceIds = batch.items
                .map { it.id }
                .filter { it.isNotBlank() && it in existingIds && it !in splitIds }
            for (oldId in replacedSourceIds) {
                repository.deleteExpense(oldId)
            }
            val splitBatch = batch.copy(
                items = splitItems,
                totalBatchAmount = splitItems.sumOf { it.amount }
            )
            repository.saveBatch(splitBatch)
            clearTempVoiceAudioCache()
            _uiState.update {
                it.copy(
                    reviewSheetPendingBatch = null,
                    processingStage = ProcessingStage.IDLE
                )
            }
            _effects.emit(ExpenseEffect.TriggerHapticFeedback)
            _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))
            _effects.emit(ExpenseEffect.ShowToast("تم تسجيل المصروف بنجاح"))
        }
    }

    // Direct deletion (tests expect DeleteExpense to remove item directly)
    private fun deleteExpense(expenseId: String) {
        viewModelScope.launch {
            val currentState = _uiState.value
            val itemToDelete = currentState.recentExpenses.find { it.id == expenseId }
                ?: currentState.receivableExpenses.find { it.id == expenseId }
            repository.deleteExpense(expenseId)
            if (itemToDelete != null) {
                _uiState.update { it.copy(lastUndoOperation = UndoOperation.Deleted(itemToDelete)) }
                _effects.emit(ExpenseEffect.Haptic(HapticKind.HEAVY))
                _effects.emit(ExpenseEffect.ShowUndoSnackbar(itemToDelete))
                _effects.emit(
                    ExpenseEffect.ShowMessage(
                        message = "تم حذف ${itemToDelete.title}",
                        kind = MessageKind.SUCCESS,
                        undo = UndoOperation.Deleted(itemToDelete)
                    )
                )
            } else {
                _effects.emit(ExpenseEffect.ShowToast("تم حذف المصروف"))
            }
        }
    }

    private fun requestDelete(item: ExpenseItem) {
        _uiState.update { it.copy(pendingCardAction = CardAction.Delete(item)) }
        viewModelScope.launch {
            _effects.emit(ExpenseEffect.Haptic(HapticKind.TICK))
        }
    }

    private fun requestRepeat(item: ExpenseItem) {
        _uiState.update { it.copy(pendingCardAction = CardAction.Repeat(item)) }
        viewModelScope.launch {
            _effects.emit(ExpenseEffect.Haptic(HapticKind.TICK))
        }
    }

    private fun confirmPendingAction() {
        val action = _uiState.value.pendingCardAction
        _uiState.update { it.copy(pendingCardAction = null) }
        when (action) {
            is CardAction.Delete -> deleteExpense(action.item.id)
            is CardAction.Repeat -> repeatExpense(action.item)
            null -> {}
        }
    }

    private fun dismissPendingAction() {
        _uiState.update { it.copy(pendingCardAction = null) }
    }

    private fun repeatExpense(item: ExpenseItem) {
        viewModelScope.launch {
            val now = Clock.System.now().toEpochMilliseconds()
            val seq = LocalDialectExpenseParser.nextSequence()
            val newItem = item.copy(
                id = "exp_${now}_$seq",
                timestamp = now
            )
            repository.saveExpense(newItem)
            _uiState.update {
                it.copy(
                    highlightedExpenseId = newItem.id,
                    lastUndoOperation = UndoOperation.Repeated(newItem.id)
                )
            }
            _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))
            _effects.emit(
                ExpenseEffect.ShowMessage(
                    message = "تم تكرار المصروف",
                    kind = MessageKind.SUCCESS,
                    undo = UndoOperation.Repeated(newItem.id)
                )
            )
        }
    }

    private fun changeCategory(item: ExpenseItem, newCategory: ExpenseCategory) {
        viewModelScope.launch {
            val prevCat = item.category
            val updated = item.copy(category = newCategory)
            repository.updateExpense(updated)
            _uiState.update {
                it.copy(
                    highlightedExpenseId = updated.id,
                    lastUndoOperation = UndoOperation.CategoryChanged(updated, prevCat)
                )
            }
            _effects.emit(ExpenseEffect.Haptic(HapticKind.TICK))
            _effects.emit(
                ExpenseEffect.ShowMessage(
                    message = "تم تغيير التصنيف إلى ${newCategory.arabicTitle}",
                    kind = MessageKind.SUCCESS,
                    undo = UndoOperation.CategoryChanged(updated, prevCat)
                )
            )
        }
    }

    private fun undoLast() {
        viewModelScope.launch {
            val undo = _uiState.value.lastUndoOperation ?: return@launch
            _uiState.update { it.copy(lastUndoOperation = null) }
            _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))

            when (undo) {
                is UndoOperation.Deleted -> {
                    repository.saveExpense(undo.item)
                    _uiState.update { it.copy(highlightedExpenseId = undo.item.id) }
                    _effects.emit(ExpenseEffect.ShowToast("تم استرجاع المصروف"))
                }
                is UndoOperation.Repeated -> {
                    repository.deleteExpense(undo.newItemId)
                    _effects.emit(ExpenseEffect.ShowToast("تم التراجع عن التكرار"))
                }
                is UndoOperation.CategoryChanged -> {
                    val restored = undo.item.copy(category = undo.previousCategory)
                    repository.updateExpense(restored)
                    _uiState.update { it.copy(highlightedExpenseId = restored.id) }
                    _effects.emit(ExpenseEffect.ShowToast("تم استرجاع التصنيف السابق"))
                }
                is UndoOperation.SettlementRecorded -> {
                    repository.updateExpense(undo.previousExpense)
                    _effects.emit(ExpenseEffect.ShowToast("تم التراجع عن تسجيل السداد"))
                }
                is UndoOperation.SettlementVoided -> {
                    repository.updateExpense(undo.previousExpense)
                    _effects.emit(ExpenseEffect.ShowToast("تم التراجع عن إلغاء السداد"))
                }
            }
        }
    }

    private fun restoreExpense(item: ExpenseItem) {
        viewModelScope.launch {
            repository.saveExpense(item)
            _uiState.update { it.copy(highlightedExpenseId = item.id) }
        }
    }

    private fun editExpense(item: ExpenseItem) {
        val batch = ExpenseBatch(
            batchId = "batch_edit_${item.id}",
            items = listOf(item),
            totalBatchAmount = item.amount,
            createdAt = item.timestamp
        )
        _uiState.update { it.copy(reviewSheetPendingBatch = batch) }
    }

    fun exportCsv(): String = repository.exportCsv(_uiState.value.recentExpenses)

    fun exportJson(): String = repository.exportJson(_uiState.value.recentExpenses)

    private fun filterByCategory(category: ExpenseCategory?) {
        _uiState.update { state ->
            val q = state.searchQuery.trim().lowercase()
            val filtered = state.recentExpenses.distinctBy { it.id }.filter { item ->
                val matchCat = category == null || item.category == category
                val matchQuery = q.isEmpty() ||
                    item.title.lowercase().contains(q) ||
                    item.payer.name.lowercase().contains(q)
                matchCat && matchQuery
            }.distinctBy { it.id }
            state.copy(
                selectedCategoryFilter = category,
                filteredExpenses = filtered
            )
        }
    }

    private fun searchExpenses(query: String) {
        _uiState.update { state ->
            val q = query.trim().lowercase()
            val filtered = state.recentExpenses.distinctBy { it.id }.filter { item ->
                val matchCat = state.selectedCategoryFilter == null || item.category == state.selectedCategoryFilter
                val matchQuery = q.isEmpty() ||
                    item.title.lowercase().contains(q) ||
                    item.payer.name.lowercase().contains(q)
                matchCat && matchQuery
            }.distinctBy { it.id }
            state.copy(
                searchQuery = query,
                filteredExpenses = filtered
            )
        }
    }

    private fun updateWeeklyBudget(budget: Double) {
        setWeeklyBudget(budget)
    }

    private fun setWeeklyBudget(budget: Double) {
        preferences.setWeeklyBudget(budget)
        _uiState.update { it.copy(weeklyBudget = budget, showBudgetEditor = false) }
        viewModelScope.launch {
            val wt = repository.getWeeklyTotal()
            _uiState.update { it.copy(weeklyTotal = wt) }
            _effects.emit(ExpenseEffect.ShowMessage("تم تحديث الميزانية بنجاح", MessageKind.SUCCESS))
        }
    }

    private fun setWeekStartDay(dayIso: Int) {
        preferences.setWeekStartDay(dayIso)
        _uiState.update { it.copy(weekStartDay = dayIso) }
        viewModelScope.launch {
            val wt = repository.getWeeklyTotal()
            _uiState.update { it.copy(weeklyTotal = wt) }
        }
    }

    private fun setPreferredCurrency(currency: String) {
        preferences.setPreferredCurrency(currency)
        _uiState.update { it.copy(activeCurrency = currency) }
        viewModelScope.launch {
            val tt = repository.getTodayTotal()
            val wt = repository.getWeeklyTotal()
            val totalReceivables = ReceivablesLedger.getTotalRemaining(
                expenses = repository.getAllExpenses(),
                currency = currency
            )
            _uiState.update {
                it.copy(
                    todayTotal = tt,
                    weeklyTotal = wt,
                    receivablesTotalRemaining = totalReceivables
                )
            }
        }
    }

    private fun selectReportPeriod(period: ReportPeriod) {
        val report = ReportBuilder.buildReport(
            expenses = cachedAllExpenses.ifEmpty { _uiState.value.recentExpenses },
            period = period,
            weekStartDayIso = _uiState.value.weekStartDay
        )
        _uiState.update { it.copy(selectedReportPeriod = period, reportData = report) }
    }

    private fun exportExcelReport() {
        viewModelScope.launch {
            _uiState.update { it.copy(isExportingReport = true, exportErrorMessage = null) }
            try {
                val report = withCompute {
                    _uiState.value.reportData ?: ReportBuilder.buildReport(
                        cachedAllExpenses.ifEmpty { _uiState.value.recentExpenses },
                        _uiState.value.selectedReportPeriod,
                        _uiState.value.weekStartDay
                    )
                }
                val (bytes, path) = withCompute {
                    val generatedBytes = XlsxWriter.write(report)
                    val scope = ExportNamer.scopeForPeriod(_uiState.value.selectedReportPeriod)
                    val fileName = ExportNamer.generateFileName(
                        type = "expenses",
                        scope = scope,
                        extension = "xlsx"
                    )
                    generatedBytes to writeExportFileToCache(fileName, generatedBytes)
                }
                val actualFileName = path.substringAfterLast('/').substringAfterLast('\\')
                _uiState.update {
                    it.copy(
                        isExportingReport = false,
                        exportSuccessPath = path,
                        exportSuccessName = actualFileName,
                        exportSuccessSize = bytes.size.toLong(),
                        exportMimeType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                    )
                }
                _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))
                _effects.emit(ExpenseEffect.ShowMessage("تم تجهيز ملف Excel بنجاح", MessageKind.SUCCESS))
            } catch (_: Throwable) {
                _uiState.update {
                    it.copy(
                        isExportingReport = false,
                        exportErrorMessage = "تعذر إنشاء ملف Excel، يرجى المحاولة لاحقاً"
                    )
                }
                _effects.emit(ExpenseEffect.ShowMessage("تعذر إنشاء ملف Excel", MessageKind.ERROR))
            }
        }
    }

    private fun exportPdfReport() {
        viewModelScope.launch {
            _uiState.update { it.copy(isExportingReport = true, exportErrorMessage = null) }
            try {
                val report = withCompute {
                    _uiState.value.reportData ?: ReportBuilder.buildReport(
                        cachedAllExpenses.ifEmpty { _uiState.value.recentExpenses },
                        _uiState.value.selectedReportPeriod,
                        _uiState.value.weekStartDay
                    )
                }
                val writer = PdfReportWriter()
                val bytes = withCompute { writer.generatePdf(report) }
                if (bytes != null && bytes.isNotEmpty()) {
                    val scope = ExportNamer.scopeForPeriod(_uiState.value.selectedReportPeriod)
                    val fileName = ExportNamer.generateFileName(
                        type = "expenses",
                        scope = scope,
                        extension = "pdf"
                    )
                    val path = withCompute { writeExportFileToCache(fileName, bytes) }
                    val actualFileName = path.substringAfterLast('/').substringAfterLast('\\')
                    _uiState.update {
                        it.copy(
                            isExportingReport = false,
                            exportSuccessPath = path,
                            exportSuccessName = actualFileName,
                            exportSuccessSize = bytes.size.toLong(),
                            exportMimeType = "application/pdf"
                        )
                    }
                    _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))
                    _effects.emit(ExpenseEffect.ShowMessage("تم تجهيز ملف PDF بنجاح", MessageKind.SUCCESS))
                } else {
                    _uiState.update {
                        it.copy(
                            isExportingReport = false,
                            exportErrorMessage = "تصدير PDF غير مدعوم على هذا النظام"
                        )
                    }
                    _effects.emit(ExpenseEffect.ShowMessage("تصدير PDF غير متاح حالياً", MessageKind.ERROR))
                }
            } catch (_: Throwable) {
                _uiState.update {
                    it.copy(
                        isExportingReport = false,
                        exportErrorMessage = "تعذر إنشاء ملف PDF، يرجى المحاولة لاحقاً"
                    )
                }
                _effects.emit(ExpenseEffect.ShowMessage("تعذر إنشاء ملف PDF", MessageKind.ERROR))
            }
        }
    }

    private fun exportReceivablesExcel() {
        viewModelScope.launch {
            _uiState.update { it.copy(isExportingReport = true, exportErrorMessage = null) }
            try {
                val allExpenses = repository.getAllExpenses()
                val (bytes, path) = withCompute {
                    val generatedBytes = XlsxWriter.writeReceivablesWorkbook(allExpenses)
                    val fileName = ExportNamer.generateFileName(
                        type = "receivables",
                        scope = "all",
                        extension = "xlsx"
                    )
                    generatedBytes to writeExportFileToCache(fileName, generatedBytes)
                }
                val actualFileName = path.substringAfterLast('/').substringAfterLast('\\')
                _uiState.update {
                    it.copy(
                        isExportingReport = false,
                        exportSuccessPath = path,
                        exportSuccessName = actualFileName,
                        exportSuccessSize = bytes.size.toLong(),
                        exportMimeType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                    )
                }
                _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))
                _effects.emit(ExpenseEffect.ShowMessage("تم تجهيز تقرير المستحقات بنجاح", MessageKind.SUCCESS))
            } catch (_: Throwable) {
                _uiState.update {
                    it.copy(
                        isExportingReport = false,
                        exportErrorMessage = "تعذر إنشاء تقرير المستحقات، يرجى المحاولة لاحقاً"
                    )
                }
                _effects.emit(ExpenseEffect.ShowMessage("تعذر إنشاء تقرير المستحقات", MessageKind.ERROR))
            }
        }
    }

    private fun recordSettlement(
        expenseId: String,
        allocationId: String,
        amount: Double,
        settledAt: Long,
        note: String
    ) {
        viewModelScope.launch {
            try {
                val expense = repository.getAllExpenses().firstOrNull { it.id == expenseId } ?: return@launch
                val updatedExpense = ReceivablesLedger.recordSettlement(
                    expense = expense,
                    allocationId = allocationId,
                    amount = amount,
                    settledAt = settledAt,
                    note = note
                )
                val newSettlementId = updatedExpense.split?.allocations
                    ?.firstOrNull { it.id == allocationId }
                    ?.settlements?.lastOrNull()?.id ?: ""

                repository.updateExpense(updatedExpense)
                val undoOp = UndoOperation.SettlementRecorded(
                    expenseId = expenseId,
                    allocationId = allocationId,
                    settlementId = newSettlementId,
                    previousExpense = expense
                )
                _uiState.update { it.copy(lastUndoOperation = undoOp) }
                _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))
                _effects.emit(
                    ExpenseEffect.ShowMessage(
                        message = "تم تسجيل السداد بنجاح",
                        kind = MessageKind.SUCCESS,
                        undo = undoOp
                    )
                )
            } catch (t: Throwable) {
                _effects.emit(ExpenseEffect.Haptic(HapticKind.REJECT))
                _effects.emit(ExpenseEffect.ShowMessage(t.message ?: "تعذر تسجيل السداد", MessageKind.ERROR))
            }
        }
    }

    private fun voidSettlement(
        expenseId: String,
        settlementId: String
    ) {
        viewModelScope.launch {
            try {
                val expense = repository.getAllExpenses().firstOrNull { it.id == expenseId } ?: return@launch
                val updatedExpense = ReceivablesLedger.voidSettlement(
                    expense = expense,
                    settlementId = settlementId
                )
                repository.updateExpense(updatedExpense)
                val undoOp = UndoOperation.SettlementVoided(
                    expenseId = expenseId,
                    settlementId = settlementId,
                    previousExpense = expense
                )
                _uiState.update { it.copy(lastUndoOperation = undoOp) }
                _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))
                _effects.emit(
                    ExpenseEffect.ShowMessage(
                        message = "تم إلغاء السداد",
                        kind = MessageKind.INFO,
                        undo = undoOp
                    )
                )
            } catch (t: Throwable) {
                _effects.emit(ExpenseEffect.Haptic(HapticKind.REJECT))
                _effects.emit(ExpenseEffect.ShowMessage(t.message ?: "تعذر إلغاء السداد", MessageKind.ERROR))
            }
        }
    }

    private fun renameParty(oldName: String, newName: String) {
        viewModelScope.launch {
            try {
                val current = repository.getAllExpenses()
                val updated = ReceivablesLedger.renameParty(current, oldName, newName)
                updated.forEachIndexed { idx, item ->
                    if (item != current.getOrNull(idx)) {
                        repository.updateExpense(item)
                    }
                }
                _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))
                _effects.emit(ExpenseEffect.ShowMessage("تم تعديل الاسم بنجاح", MessageKind.SUCCESS))
            } catch (t: Throwable) {
                _effects.emit(ExpenseEffect.Haptic(HapticKind.REJECT))
                _effects.emit(ExpenseEffect.ShowMessage(t.message ?: "تعذر تعديل الاسم", MessageKind.ERROR))
            }
        }
    }

    private fun mergeParties(sourceName: String, targetName: String) {
        viewModelScope.launch {
            try {
                val trimmedTarget = targetName.trim()
                val current = repository.getAllExpenses()
                if (trimmedTarget.isNotBlank() && sourceName != trimmedTarget) {
                    val targetPartyId = findCanonicalPartyId(current, trimmedTarget)
                    val merged = ReceivablesLedger.mergeParties(current, sourceName, trimmedTarget)
                    merged.forEachIndexed { idx, item ->
                        val unified = unifyPartyIdForName(item, trimmedTarget, targetPartyId)
                        if (unified != current.getOrNull(idx)) {
                            repository.updateExpense(unified)
                        }
                    }
                }
                _effects.emit(ExpenseEffect.Haptic(HapticKind.CONFIRM))
                _effects.emit(ExpenseEffect.ShowMessage("تم دمج الأسماء وتوحيد الأرصدة بنجاح", MessageKind.SUCCESS))
            } catch (t: Throwable) {
                _effects.emit(ExpenseEffect.Haptic(HapticKind.REJECT))
                _effects.emit(ExpenseEffect.ShowMessage(t.message ?: "تعذر دمج الأسماء", MessageKind.ERROR))
            }
        }
    }

    private fun findCanonicalPartyId(expenses: List<ExpenseItem>, targetName: String): String {
        for (expense in expenses) {
            if (!expense.payer.isCurrentUser && expense.payer.name == targetName && expense.payer.id.isNotBlank()) {
                return expense.payer.id
            }
            val split = expense.split ?: continue
            if (!split.payer.isCurrentUser && split.payer.name == targetName && split.payer.id.isNotBlank()) {
                return split.payer.id
            }
            split.allocations
                .firstOrNull { !it.party.isCurrentUser && it.party.name == targetName && it.party.id.isNotBlank() }
                ?.let { return it.party.id }
            split.participants
                .firstOrNull { !it.isCurrentUser && it.name == targetName && it.id.isNotBlank() }
                ?.let { return it.id }
        }
        return targetName
    }

    private fun unifyPartyIdForName(
        item: ExpenseItem,
        targetName: String,
        targetPartyId: String
    ): ExpenseItem {
        val updatedPayer = if (!item.payer.isCurrentUser && item.payer.name == targetName && item.payer.id != targetPartyId) {
            item.payer.copy(id = targetPartyId)
        } else {
            item.payer
        }
        val split = item.split
        val updatedSplit = if (split != null) {
            val updatedSplitPayer = if (!split.payer.isCurrentUser && split.payer.name == targetName && split.payer.id != targetPartyId) {
                split.payer.copy(id = targetPartyId)
            } else {
                split.payer
            }
            val updatedAllocations = split.allocations.map { alloc ->
                if (!alloc.party.isCurrentUser && alloc.party.name == targetName && alloc.party.id != targetPartyId) {
                    alloc.copy(party = alloc.party.copy(id = targetPartyId))
                } else {
                    alloc
                }
            }
            val updatedParticipants = split.participants.map { p ->
                if (!p.isCurrentUser && p.name == targetName && p.id != targetPartyId) {
                    p.copy(id = targetPartyId)
                } else {
                    p
                }
            }
            split.copy(
                payer = updatedSplitPayer,
                allocations = updatedAllocations,
                participants = updatedParticipants
            )
        } else {
            null
        }
        return if (updatedPayer == item.payer && updatedSplit == item.split) {
            item
        } else {
            item.copy(payer = updatedPayer, split = updatedSplit)
        }
    }

    private fun dismissExportResult() {
        _uiState.update {
            it.copy(
                exportSuccessPath = null,
                exportSuccessName = null,
                exportSuccessSize = 0L,
                exportMimeType = null,
                exportErrorMessage = null
            )
        }
    }

    private fun openManualSheet() {
        _uiState.update {
            it.copy(
                processingStage = ProcessingStage.IDLE,
                showFallbackManualSheet = true,
                reviewSheetPendingBatch = null,
                userErrorMessage = null
            )
        }
    }

    private fun openDraftReviewSheet(initialText: String = "") {
        val now = Clock.System.now().toEpochMilliseconds()
        val seq = LocalDialectExpenseParser.nextSequence()
        val defaultCurrency = _uiState.value.activeCurrency
        val initialItem = ExpenseItem(
            id = "exp_draft_${now}_$seq",
            title = "",
            amount = 0.0,
            currency = defaultCurrency,
            category = ExpenseCategory.GENERAL,
            timestamp = now,
            payer = Payer("self", "أنا", true),
            rawSpokenText = initialText
        )
        val batch = ExpenseBatch(
            batchId = "batch_draft_${now}_$seq",
            items = listOf(initialItem),
            totalBatchAmount = 0.0,
            createdAt = now
        )
        _uiState.update {
            it.copy(
                processingStage = ProcessingStage.IDLE,
                reviewSheetPendingBatch = batch,
                showFallbackManualSheet = false,
                userErrorMessage = null
            )
        }
    }

    private fun dismissReviewSheet() {
        clearTempVoiceAudioCache()
        _uiState.update {
            it.copy(
                reviewSheetPendingBatch = null,
                processingStage = ProcessingStage.IDLE
            )
        }
    }

    private fun dismissFallbackSheet() {
        _uiState.update {
            it.copy(
                showFallbackManualSheet = false,
                userErrorMessage = null
            )
        }
    }

    private fun dismissPermissionRationale() {
        _uiState.update {
            it.copy(
                showPermissionRationaleDialog = false,
                showPermissionRationaleSheet = false
            )
        }
    }

    private fun completeOnboarding() {
        preferences.setOnboardingCompleted(true)
        _uiState.update { it.copy(isOnboardingDone = true) }
    }

    private fun clearAllLocalData() {
        viewModelScope.launch {
            clearTempVoiceAudioCache()
            repository.clearAll()
            _uiState.update {
                it.copy(
                    todayTotal = 0.0,
                    weeklyTotal = 0.0,
                    recentExpenses = emptyList(),
                    filteredExpenses = emptyList(),
                    receivableExpenses = emptyList(),
                    receivablesTotalRemaining = 0.0,
                    reportData = null,
                    highlightedExpenseId = null,
                    lastUndoOperation = null,
                    pendingCardAction = null,
                    reviewSheetPendingBatch = null,
                    showReceivablesScreen = false,
                    searchQuery = "",
                    selectedCategoryFilter = null
                )
            }
            _effects.emit(ExpenseEffect.Haptic(HapticKind.HEAVY))
            _effects.emit(ExpenseEffect.ShowToast("تم مسح جميع البيانات المحلية"))
        }
    }

    public override fun onCleared() {
        super.onCleared()
        processingJob?.cancel()
        processingJob = null
        recordingStartTimeMs = 0L
        try {
            if (audioRecorder?.isRecording() == true) {
                audioRecorder.stopRecording()
            }
        } catch (_: Throwable) {
        } finally {
            try {
                audioRecorder?.release()
            } catch (_: Throwable) {}
            try {
                playbackController?.release()
            } catch (_: Throwable) {}
            try {
                audioRecorder?.clearTempAudioCache()
            } catch (_: Throwable) {}
        }
        try {
            transcriber?.release()
        } catch (_: Throwable) {}
    }
}
