package com.example.model

import android.content.Intent

enum class SpeechEnginePreference(val displayName: String, val subtitle: String) {
    AUTO(
        displayName = "Auto (Best Offline)",
        subtitle = "Uses Vosk Universal if downloaded, otherwise Android On-Device ASR"
    ),
    VOSK_OFFLINE(
        displayName = "Vosk Universal Offline",
        subtitle = "Works on all Android devices without Google Speech Services"
    ),
    ANDROID_ON_DEVICE(
        displayName = "Android On-Device ASR",
        subtitle = "Uses system on-device recognizer (API 33+ or offline pack)"
    )
}

enum class ActiveSpeechEngine(val badgeLabel: String) {
    VOSK_OFFLINE("Vosk Offline"),
    ANDROID_ON_DEVICE("On-Device ASR"),
    ANDROID_LEGACY_OFFLINE("System Offline"),
    UNAVAILABLE("No Offline Engine")
}

enum class VoiceOrbState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR
}

enum class MessageRole {
    USER,
    ASSISTANT,
    SYSTEM_TASK
}

enum class TaskActionType {
    TIMER,
    ALARM,
    FLASHLIGHT,
    VOLUME,
    OPEN_APP,
    CALL_DIAL,
    SMS_DRAFT,
    CALENDAR_EVENT,
    WEB_SEARCH,
    CALCULATOR,
    CONVERSION,
    DEVICE_STATUS,
    QUICK_NOTE
}

data class ExecutedTaskInfo(
    val actionType: TaskActionType,
    val title: String,
    val detail: String,
    val intentToLaunch: Intent? = null,
    val intentButtonLabel: String? = null,
    val isToggleOn: Boolean? = null
)

data class ConversationMessage(
    val id: String,
    val role: MessageRole,
    val text: String,
    val sourceBadge: String? = null,
    val isStreaming: Boolean = false,
    val taskInfo: ExecutedTaskInfo? = null,
    val isError: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

data class ActiveTimer(
    val id: String,
    val label: String,
    val totalSeconds: Long,
    val remainingSeconds: Long,
    val isRunning: Boolean,
    val isFinished: Boolean = false
)

data class QuickNoteItem(
    val id: String,
    val text: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class SpeechDiagnostics(
    val apiLevel: Int,
    val androidOnDeviceSupported: Boolean,
    val androidRecognitionAvailable: Boolean,
    val voskModelReady: Boolean,
    val voskModelDownloading: Boolean,
    val voskDownloadProgress: Float,
    val voskDownloadError: String?,
    val activeEngine: ActiveSpeechEngine,
    val isNetworkOnline: Boolean
)
