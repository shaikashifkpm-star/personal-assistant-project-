package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class UserProfile(
    val userId: String = "",
    val displayName: String = "",
    val email: String? = null,
    val preferredEngine: String = SpeechEnginePreference.AUTO.name,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class VoiceNote(
    @DocumentId val id: String = "",
    val userId: String = "",
    val text: String = "",
    val completed: Boolean = false,
    val sourceEngine: String = "Typed",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class VoiceInteraction(
    @DocumentId val id: String = "",
    val userId: String = "",
    val prompt: String = "",
    val reply: String = "",
    val kind: String = "ANSWER",
    val sourceBadge: String = "Gemini AI",
    val taskTitle: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)
