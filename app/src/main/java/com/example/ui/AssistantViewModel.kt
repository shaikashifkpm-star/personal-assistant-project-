package com.example.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.QuestionAnsweringRepository
import com.example.data.AssistantCloudRepository
import com.example.data.PreferencesRepository
import com.example.data.VoskModelManager
import com.example.domain.OfflineTaskExecutor
import com.example.domain.TaskExecutionResult
import com.example.model.ActiveTimer
import com.example.model.ConversationMessage
import com.example.model.ExecutedTaskInfo
import com.example.model.MessageRole
import com.example.model.SpeechDiagnostics
import com.example.model.SpeechEnginePreference
import com.example.model.TaskActionType
import com.example.model.VoiceInteraction
import com.example.model.VoiceNote
import com.example.model.VoiceOrbState
import com.example.speech.OfflineSpeechController
import com.example.speech.VoiceOutputManager
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

sealed interface CloudCollectionState<out T> {
    data object Loading : CloudCollectionState<Nothing>
    data class Success<T>(val data: T) : CloudCollectionState<T>
    data class Error(val message: String) : CloudCollectionState<Nothing>
}

class AssistantViewModel(
    private val appContext: Context,
    private val cloudRepo: AssistantCloudRepository,
    val currentUserId: String,
    val userDisplayName: String,
    val userEmail: String?
) : ViewModel() {

    companion object {
        private const val TAG = "AssistantViewModel"
        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }

    private val preferencesRepo = PreferencesRepository(appContext)
    private val voskModelManager = VoskModelManager(appContext)
    private val speechController = OfflineSpeechController(appContext, voskModelManager, viewModelScope)
    private val taskExecutor = OfflineTaskExecutor(appContext)
    private val qaRepository = QuestionAnsweringRepository()
    private val voiceOutput = VoiceOutputManager(appContext)

    val speechEnginePreference: StateFlow<SpeechEnginePreference> =
        preferencesRepo.speechEnginePreference.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            SpeechEnginePreference.AUTO
        )

    val autoSpeakReplies: StateFlow<Boolean> =
        preferencesRepo.autoSpeakReplies.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            true
        )

    val darkTheme: StateFlow<Boolean> =
        preferencesRepo.darkTheme.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            true
        )

    val notesState: StateFlow<CloudCollectionState<List<VoiceNote>>> =
        cloudRepo.observeNotes(currentUserId)
            .map<List<VoiceNote>, CloudCollectionState<List<VoiceNote>>> {
                CloudCollectionState.Success(it)
            }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing notes", rootError)
                emit(CloudCollectionState.Error(rootError.localizedMessage ?: "Failed to load cloud notes"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = CloudCollectionState.Loading
            )

    private val syncedInteractionsState: StateFlow<List<VoiceInteraction>> =
        cloudRepo.observeInteractions(currentUserId)
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing interaction history", rootError)
                _statusBannerError.value = rootError.localizedMessage ?: "Unable to sync voice history."
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = emptyList()
            )

    private val _liveMessages = MutableStateFlow<List<ConversationMessage>>(emptyList())

    val messages: StateFlow<List<ConversationMessage>> = combine(
        syncedInteractionsState,
        _liveMessages
    ) { synced, live ->
        if (live.isNotEmpty()) {
            live
        } else {
            synced.flatMap { interaction ->
                buildList {
                    add(
                        ConversationMessage(
                            id = "${interaction.id}_u",
                            role = MessageRole.USER,
                            text = interaction.prompt,
                            sourceBadge = interaction.sourceBadge
                        )
                    )
                    if (interaction.kind == "TASK") {
                        add(
                            ConversationMessage(
                                id = "${interaction.id}_r",
                                role = MessageRole.SYSTEM_TASK,
                                text = interaction.reply,
                                sourceBadge = "Synced Task",
                                taskInfo = ExecutedTaskInfo(
                                    actionType = TaskActionType.DEVICE_STATUS,
                                    title = interaction.taskTitle ?: "Executed Task",
                                    detail = interaction.reply
                                )
                            )
                        )
                    } else {
                        add(
                            ConversationMessage(
                                id = "${interaction.id}_r",
                                role = MessageRole.ASSISTANT,
                                text = interaction.reply,
                                sourceBadge = if (interaction.kind == "OFFLINE_NOTICE") "Offline Mode" else "Gemini AI"
                            )
                        )
                    }
                }
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    private val _timers = MutableStateFlow<List<ActiveTimer>>(emptyList())
    val timers: StateFlow<List<ActiveTimer>> = _timers.asStateFlow()

    private val _isThinking = MutableStateFlow(false)
    private val _statusBannerError = MutableStateFlow<String?>(null)
    val statusBannerError: StateFlow<String?> = _statusBannerError.asStateFlow()

    val isListening: StateFlow<Boolean> = speechController.isListening
    val partialTranscript: StateFlow<String> = speechController.partialTranscript
    val rmsLevel: StateFlow<Float> = speechController.rmsLevel
    val isSpeaking: StateFlow<Boolean> = voiceOutput.isSpeaking

    val orbState: StateFlow<VoiceOrbState> = combine(
        isListening,
        _isThinking,
        isSpeaking,
        _statusBannerError
    ) { listening, thinking, speaking, error ->
        when {
            listening -> VoiceOrbState.LISTENING
            thinking -> VoiceOrbState.THINKING
            speaking -> VoiceOrbState.SPEAKING
            error != null -> VoiceOrbState.ERROR
            else -> VoiceOrbState.IDLE
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), VoiceOrbState.IDLE)

    val diagnostics: StateFlow<SpeechDiagnostics> = combine(
        speechEnginePreference,
        voskModelManager.state
    ) { pref, voskState ->
        SpeechDiagnostics(
            apiLevel = Build.VERSION.SDK_INT,
            androidOnDeviceSupported = speechController.isAndroidOnDeviceSupported(),
            androidRecognitionAvailable = speechController.isAndroidRecognitionAvailable(),
            voskModelReady = voskState.isReady,
            voskModelDownloading = voskState.isDownloading,
            voskDownloadProgress = voskState.progress,
            voskDownloadError = voskState.error,
            activeEngine = speechController.resolveEngine(pref),
            isNetworkOnline = speechController.isNetworkOnline()
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        SpeechDiagnostics(
            apiLevel = Build.VERSION.SDK_INT,
            androidOnDeviceSupported = speechController.isAndroidOnDeviceSupported(),
            androidRecognitionAvailable = speechController.isAndroidRecognitionAvailable(),
            voskModelReady = voskModelManager.checkModelExists(),
            voskModelDownloading = false,
            voskDownloadProgress = 0f,
            voskDownloadError = null,
            activeEngine = speechController.resolveEngine(SpeechEnginePreference.AUTO),
            isNetworkOnline = speechController.isNetworkOnline()
        )
    )

    private var timerTickerJob: Job? = null

    init {
        speechController.resolveEngine(SpeechEnginePreference.AUTO)
        startTimerTicker()
        viewModelScope.launch {
            val pref = preferencesRepo.speechEnginePreference.first()
            cloudRepo.ensureUserProfile(
                userId = currentUserId,
                displayName = userDisplayName,
                email = userEmail,
                preferredEngine = pref
            )
        }
    }

    private fun startTimerTicker() {
        timerTickerJob?.cancel()
        timerTickerJob = viewModelScope.launch {
            while (true) {
                delay(1_000L)
                var anyFinishedNow: ActiveTimer? = null
                _timers.update { list ->
                    list.map { timer ->
                        if (timer.isRunning && !timer.isFinished) {
                            val next = (timer.remainingSeconds - 1L).coerceAtLeast(0L)
                            if (next == 0L) {
                                val finished = timer.copy(
                                    remainingSeconds = 0L,
                                    isRunning = false,
                                    isFinished = true
                                )
                                anyFinishedNow = finished
                                finished
                            } else {
                                timer.copy(remainingSeconds = next)
                            }
                        } else {
                            timer
                        }
                    }
                }
                anyFinishedNow?.let { finished ->
                    voiceOutput.playTimerAlert()
                    if (autoSpeakReplies.value) {
                        voiceOutput.speak("Your timer for ${finished.label} is complete.")
                    }
                }
            }
        }
    }

    fun onMicOrbTapped() {
        _statusBannerError.value = null
        if (isSpeaking.value) {
            voiceOutput.stop()
        }
        if (isListening.value) {
            speechController.stopListening()
            return
        }
        voiceOutput.vibrateSubtle()
        speechController.startListening(
            preference = speechEnginePreference.value,
            onResult = { transcript, engine ->
                handleUserInput(transcript, engine.badgeLabel)
            },
            onError = { errorMsg ->
                _statusBannerError.value = errorMsg
            }
        )
    }

    fun submitTypedQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        _statusBannerError.value = null
        if (isSpeaking.value) voiceOutput.stop()
        handleUserInput(trimmed, "Typed")
    }

    fun clearErrorBanner() {
        _statusBannerError.value = null
    }

    private fun handleUserInput(text: String, sourceBadge: String) {
        // Seed live messages with current visible messages on first turn in this session
        if (_liveMessages.value.isEmpty() && messages.value.isNotEmpty()) {
            _liveMessages.value = messages.value
        }

        val userMsg = ConversationMessage(
            id = UUID.randomUUID().toString(),
            role = MessageRole.USER,
            text = text,
            sourceBadge = sourceBadge
        )
        _liveMessages.update { it + userMsg }

        when (val result = taskExecutor.tryExecute(text)) {
            is TaskExecutionResult.Handled -> {
                result.newTimerSeconds?.let { secs ->
                    val label = result.newTimerLabel ?: "Timer"
                    addTimer(label, secs)
                }
                result.newNoteText?.let { note ->
                    addCloudNote(note, sourceBadge)
                }

                val taskMsg = ConversationMessage(
                    id = UUID.randomUUID().toString(),
                    role = MessageRole.SYSTEM_TASK,
                    text = result.spokenReply,
                    sourceBadge = "Offline Task",
                    taskInfo = result.taskInfo
                )
                _liveMessages.update { it + taskMsg }
                if (autoSpeakReplies.value) {
                    voiceOutput.speak(result.spokenReply)
                }

                viewModelScope.launch {
                    cloudRepo.saveInteraction(
                        userId = currentUserId,
                        prompt = text,
                        reply = result.spokenReply,
                        kind = "TASK",
                        sourceBadge = sourceBadge,
                        taskTitle = result.taskInfo.title
                    )
                }

                if (shouldAutoLaunchIntent(result.taskInfo.actionType)) {
                    result.taskInfo.intentToLaunch?.let { launchExternalIntent(it) }
                }
            }

            TaskExecutionResult.NotATask -> {
                answerQuestion(text, sourceBadge)
            }
        }
    }

    private fun shouldAutoLaunchIntent(actionType: TaskActionType): Boolean {
        return actionType == TaskActionType.OPEN_APP ||
            actionType == TaskActionType.CALL_DIAL ||
            actionType == TaskActionType.SMS_DRAFT ||
            actionType == TaskActionType.WEB_SEARCH
    }

    private fun answerQuestion(question: String, sourceBadge: String) {
        if (!speechController.isNetworkOnline()) {
            val offlineNotice =
                "You're offline right now, so I can't reach cloud knowledge for \"$question\". " +
                    "Offline speech recognition and all device tasks—timers, alarms, flashlight, volume, math, unit conversions, and notes—still work locally."
            val msg = ConversationMessage(
                id = UUID.randomUUID().toString(),
                role = MessageRole.ASSISTANT,
                text = offlineNotice,
                sourceBadge = "Offline Mode"
            )
            _liveMessages.update { it + msg }
            if (autoSpeakReplies.value) {
                voiceOutput.speak(offlineNotice)
            }
            viewModelScope.launch {
                cloudRepo.saveInteraction(
                    userId = currentUserId,
                    prompt = question,
                    reply = offlineNotice,
                    kind = "OFFLINE_NOTICE",
                    sourceBadge = sourceBadge
                )
            }
            return
        }

        val replyId = UUID.randomUUID().toString()
        _isThinking.value = true

        viewModelScope.launch {
            var messageInserted = false
            try {
                val finalAnswer = qaRepository.askQuestionStream(question) { streamed ->
                    if (!messageInserted) {
                        messageInserted = true
                        _liveMessages.update {
                            it + ConversationMessage(
                                id = replyId,
                                role = MessageRole.ASSISTANT,
                                text = streamed,
                                sourceBadge = "Gemini AI",
                                isStreaming = true
                            )
                        }
                    } else {
                        _liveMessages.update { list ->
                            list.map { item ->
                                if (item.id == replyId) item.copy(text = streamed) else item
                            }
                        }
                    }
                }

                if (finalAnswer.isBlank()) {
                    upsertErrorAssistantMessage(
                        replyId,
                        messageInserted,
                        "No response was returned. Please try asking again."
                    )
                } else {
                    _liveMessages.update { list ->
                        list.map { item ->
                            if (item.id == replyId) {
                                item.copy(text = finalAnswer, isStreaming = false)
                            } else {
                                item
                            }
                        }
                    }
                    if (autoSpeakReplies.value) {
                        voiceOutput.speak(finalAnswer)
                    }
                    cloudRepo.saveInteraction(
                        userId = currentUserId,
                        prompt = question,
                        reply = finalAnswer,
                        kind = "ANSWER",
                        sourceBadge = sourceBadge
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Question answering timed out", e)
                upsertErrorAssistantMessage(
                    replyId,
                    messageInserted,
                    "Response timed out. Please check your connection and try again."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini Q&A failed", e)
                upsertErrorAssistantMessage(
                    replyId,
                    messageInserted,
                    e.localizedMessage ?: "Unable to reach Gemini AI right now."
                )
            } finally {
                _isThinking.value = false
            }
        }
    }

    private fun upsertErrorAssistantMessage(
        replyId: String,
        alreadyInserted: Boolean,
        errorText: String
    ) {
        if (alreadyInserted) {
            _liveMessages.update { list ->
                list.map { item ->
                    if (item.id == replyId) {
                        item.copy(text = errorText, isStreaming = false, isError = true)
                    } else {
                        item
                    }
                }
            }
        } else {
            _liveMessages.update {
                it + ConversationMessage(
                    id = replyId,
                    role = MessageRole.ASSISTANT,
                    text = errorText,
                    sourceBadge = "Error",
                    isError = true
                )
            }
        }
    }

    fun launchExternalIntent(intent: Intent) {
        try {
            val launchIntent = Intent(intent).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(launchIntent)
        } catch (e: ActivityNotFoundException) {
            _statusBannerError.value = "No compatible app found on this device to open that action."
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch task intent", e)
            _statusBannerError.value = e.localizedMessage ?: "Could not launch action."
        }
    }

    private fun addTimer(label: String, totalSeconds: Long) {
        val timer = ActiveTimer(
            id = UUID.randomUUID().toString(),
            label = label,
            totalSeconds = totalSeconds,
            remainingSeconds = totalSeconds,
            isRunning = true
        )
        _timers.update { listOf(timer) + it }
    }

    fun toggleTimerPause(timerId: String) {
        _timers.update { list ->
            list.map { timer ->
                if (timer.id == timerId && !timer.isFinished) {
                    timer.copy(isRunning = !timer.isRunning)
                } else {
                    timer
                }
            }
        }
    }

    fun dismissTimer(timerId: String) {
        _timers.update { list -> list.filterNot { it.id == timerId } }
    }

    private fun addCloudNote(text: String, sourceEngine: String) {
        viewModelScope.launch {
            val res = cloudRepo.addNote(currentUserId, text, sourceEngine)
            res.onFailure { err ->
                _statusBannerError.value = err.localizedMessage ?: "Failed to save note to cloud."
            }
        }
    }

    fun toggleNoteCompleted(note: VoiceNote) {
        viewModelScope.launch {
            val res = cloudRepo.toggleNoteCompleted(currentUserId, note.id, !note.completed)
            res.onFailure { err ->
                _statusBannerError.value = err.localizedMessage ?: "Failed to update note."
            }
        }
    }

    fun deleteNote(noteId: String) {
        viewModelScope.launch {
            val res = cloudRepo.deleteNote(currentUserId, noteId)
            res.onFailure { err ->
                _statusBannerError.value = err.localizedMessage ?: "Failed to delete note."
            }
        }
    }

    fun speakText(text: String) {
        voiceOutput.speak(text)
    }

    fun stopSpeaking() {
        voiceOutput.stop()
    }

    fun setSpeechEnginePreference(preference: SpeechEnginePreference) {
        viewModelScope.launch {
            preferencesRepo.setSpeechEnginePreference(preference)
            speechController.resolveEngine(preference)
            cloudRepo.updatePreferredEngine(currentUserId, preference)
        }
    }

    fun setAutoSpeakReplies(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepo.setAutoSpeakReplies(enabled)
            if (!enabled) voiceOutput.stop()
        }
    }

    fun setDarkTheme(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepo.setDarkTheme(enabled)
        }
    }

    fun downloadVoskModel() {
        viewModelScope.launch {
            val res = voskModelManager.downloadAndInstallModel()
            if (res.isSuccess) {
                speechController.resolveEngine(speechEnginePreference.value)
            }
        }
    }

    fun deleteVoskModel() {
        viewModelScope.launch {
            voskModelManager.deleteModel()
            speechController.resolveEngine(speechEnginePreference.value)
        }
    }

    fun clearConversation() {
        voiceOutput.stop()
        qaRepository.clearHistory()
        _liveMessages.value = emptyList()
        _statusBannerError.value = null
        viewModelScope.launch {
            val res = cloudRepo.clearInteractions(currentUserId)
            res.onFailure { err ->
                _statusBannerError.value = err.localizedMessage ?: "Failed to clear cloud history."
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        timerTickerJob?.cancel()
        speechController.release()
        voiceOutput.release()
    }
}
