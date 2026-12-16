package com.example.data

import android.content.Context
import com.example.R
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.example.model.SpeechEnginePreference
import com.example.model.VoiceInteraction
import com.example.model.VoiceNote
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class AssistantCloudRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(expectedUserId: String? = null): String {
        val uid = auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        if (expectedUserId != null) {
            check(uid == expectedUserId) { "Signed-in user changed; refusing cross-user Firestore operation." }
        }
        return uid
    }

    suspend fun ensureUserProfile(
        userId: String,
        displayName: String,
        email: String?,
        preferredEngine: SpeechEnginePreference
    ): Result<Unit> {
        val path = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val safeName = displayName.trim().ifBlank { "Aura User" }.take(80)
            val safeEmail = email?.trim()?.take(160)?.takeIf { it.isNotEmpty() }
            val docRef = db.collection("users").document(uid)
            val existingSnap = docRef.get().await()

            if (!existingSnap.exists()) {
                val createPayload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "displayName" to safeName,
                    "preferredEngine" to preferredEngine.name,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (safeEmail != null) {
                    createPayload["email"] = safeEmail
                }
                docRef.set(createPayload).await()
            } else {
                val updatePayload = mutableMapOf<String, Any>(
                    "displayName" to safeName,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (safeEmail != null) {
                    updatePayload["email"] = safeEmail
                }
                docRef.update(updatePayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun updatePreferredEngine(
        userId: String,
        preferredEngine: SpeechEnginePreference
    ): Result<Unit> {
        val path = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            db.collection("users").document(uid).update(
                mapOf(
                    "preferredEngine" to preferredEngine.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    fun observeNotes(userId: String): Flow<List<VoiceNote>> = flow {
        val uid = requireUserId(userId)
        val path = "users/$uid/notes"
        emitAll(
            db.collection("users")
                .document(uid)
                .collection("notes")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        VoiceNote::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun addNote(
        userId: String,
        text: String,
        sourceEngine: String
    ): Result<Unit> {
        val cleanText = text.trim().take(500)
        require(cleanText.isNotEmpty()) { "Note text cannot be blank." }
        val cleanSource = sourceEngine.trim().ifBlank { "Typed" }.take(40)
        var path = "users/$userId/notes"
        return try {
            val uid = requireUserId(userId)
            val docRef = db.collection("users").document(uid).collection("notes").document()
            path = docRef.path
            val payload = mapOf(
                "userId" to uid,
                "text" to cleanText,
                "completed" to false,
                "sourceEngine" to cleanSource,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun toggleNoteCompleted(
        userId: String,
        noteId: String,
        completed: Boolean
    ): Result<Unit> {
        require(noteId.isNotBlank()) { "Note ID must not be blank." }
        val path = "users/$userId/notes/$noteId"
        return try {
            val uid = requireUserId(userId)
            db.collection("users").document(uid).collection("notes").document(noteId).update(
                mapOf(
                    "completed" to completed,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteNote(userId: String, noteId: String): Result<Unit> {
        require(noteId.isNotBlank()) { "Note ID must not be blank." }
        val path = "users/$userId/notes/$noteId"
        return try {
            val uid = requireUserId(userId)
            db.collection("users").document(uid).collection("notes").document(noteId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    fun observeInteractions(userId: String): Flow<List<VoiceInteraction>> = flow {
        val uid = requireUserId(userId)
        val path = "users/$uid/interactions"
        emitAll(
            db.collection("users")
                .document(uid)
                .collection("interactions")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .limitToLast(60)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        VoiceInteraction::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun saveInteraction(
        userId: String,
        prompt: String,
        reply: String,
        kind: String,
        sourceBadge: String,
        taskTitle: String? = null
    ): Result<Unit> {
        val cleanPrompt = prompt.trim().take(1000)
        val cleanReply = reply.trim().take(8000)
        if (cleanPrompt.isEmpty() || cleanReply.isEmpty()) {
            return Result.success(Unit)
        }
        val validKind = if (kind in listOf("TASK", "ANSWER", "OFFLINE_NOTICE")) kind else "ANSWER"
        val cleanBadge = sourceBadge.trim().ifBlank { "Aura" }.take(40)
        val cleanTitle = taskTitle?.trim()?.take(120)?.takeIf { it.isNotEmpty() }
        var path = "users/$userId/interactions"

        return try {
            val uid = requireUserId(userId)
            val docRef = db.collection("users").document(uid).collection("interactions").document()
            path = docRef.path
            val payload = mapOf(
                "userId" to uid,
                "prompt" to cleanPrompt,
                "reply" to cleanReply,
                "kind" to validKind,
                "sourceBadge" to cleanBadge,
                "taskTitle" to cleanTitle,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun clearInteractions(userId: String): Result<Unit> {
        val path = "users/$userId/interactions"
        return try {
            val uid = requireUserId(userId)
            val colRef = db.collection("users").document(uid).collection("interactions")
            val docs = colRef.get().await().documents
            if (docs.isNotEmpty()) {
                val batch = db.batch()
                docs.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
