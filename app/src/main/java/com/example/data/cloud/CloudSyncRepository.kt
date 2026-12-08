package com.example.data.cloud

import android.content.Context
import com.example.R
import com.example.data.local.DownloadRecordEntity
import com.example.model.DefaultQualityPreset
import com.example.model.MediaType
import com.example.model.SocialPlatform
import com.example.ui.theme.AppThemeMode
import com.google.firebase.Firebase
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

class CloudSyncRepository(private val db: FirebaseFirestore) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        require(!uid.isNullOrBlank()) { "User must be signed in with Google before accessing cloud sync." }
        return uid
    }

    private fun sanitizeDocId(rawId: String): String {
        val cleaned = rawId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(120)
        return cleaned.ifBlank { "item_${System.currentTimeMillis()}" }
    }

    fun observeCloudHistory(userId: String): Flow<List<CloudDownloadRecord>> = flow {
        require(userId.isNotBlank() && auth.currentUser?.uid == userId) {
            "Cannot observe cloud history without matching authenticated user."
        }
        val path = "users/$userId/history"
        emitAll(
            db.collection("users").document(userId).collection("history")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudDownloadRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeCloudBookmarks(userId: String): Flow<List<CloudBookmark>> = flow {
        require(userId.isNotBlank() && auth.currentUser?.uid == userId) {
            "Cannot observe cloud bookmarks without matching authenticated user."
        }
        val path = "users/$userId/bookmarks"
        emitAll(
            db.collection("users").document(userId).collection("bookmarks")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudBookmark::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeCloudPreferences(userId: String): Flow<CloudPreferences?> = flow {
        require(userId.isNotBlank() && auth.currentUser?.uid == userId) {
            "Cannot observe cloud preferences without matching authenticated user."
        }
        val path = "users/$userId/preferences/settings"
        emitAll(
            db.collection("users").document(userId).collection("preferences").document("settings")
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            CloudPreferences::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else null
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    suspend fun syncDownloadRecord(record: DownloadRecordEntity): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/history/${record.id}"
        return try {
            val uid = requireUserId()
            val safeId = sanitizeDocId(record.id)
            val docRef = db.collection("users").document(uid).collection("history").document(safeId)
            docPath = docRef.path

            val safeTitle = record.title.trim().take(200).ifBlank { "Downloaded Media" }
            val safeSourceUrl = record.sourceUrl.trim().take(2048).ifBlank { "https://local.device/media" }
            val safePlatform = SocialPlatform.safeValueOf(record.platform).name
            val safeMediaType = MediaType.safeValueOf(record.mediaType).name
            val safeQuality = record.qualityLabel.trim().take(64).ifBlank { "Original" }
            val safeSize = record.fileSizeBytes.coerceIn(0L, 107_374_182_400L)
            val safeThumb = record.thumbnailUrl?.trim()?.take(2048)?.takeIf { it.isNotEmpty() }

            val payload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "sourceUrl" to safeSourceUrl,
                "platform" to safePlatform,
                "mediaType" to safeMediaType,
                "qualityLabel" to safeQuality,
                "fileSizeBytes" to safeSize,
                "favorite" to record.favorite,
                "thumbnailUrl" to safeThumb,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateHistoryFavorite(recordId: String, favorite: Boolean): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/history/$recordId"
        return try {
            val uid = requireUserId()
            val safeId = sanitizeDocId(recordId)
            val docRef = db.collection("users").document(uid).collection("history").document(safeId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "favorite" to favorite,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteHistoryRecord(recordId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/history/$recordId"
        return try {
            val uid = requireUserId()
            val safeId = sanitizeDocId(recordId)
            val docRef = db.collection("users").document(uid).collection("history").document(safeId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun saveBookmark(
        bookmarkId: String,
        title: String,
        url: String,
        platform: SocialPlatform,
        preferredMediaType: MediaType
    ): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/bookmarks/$bookmarkId"
        return try {
            val uid = requireUserId()
            val safeId = sanitizeDocId(bookmarkId)
            val docRef = db.collection("users").document(uid).collection("bookmarks").document(safeId)
            docPath = docRef.path

            val safeTitle = title.trim().take(200).ifBlank { "Saved Link" }
            val safeUrl = url.trim().take(2048)
            require(safeUrl.isNotBlank()) { "Bookmark URL cannot be blank" }

            val payload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "url" to safeUrl,
                "platform" to platform.name,
                "preferredMediaType" to preferredMediaType.name,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteBookmark(bookmarkId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/bookmarks/$bookmarkId"
        return try {
            val uid = requireUserId()
            val safeId = sanitizeDocId(bookmarkId)
            val docRef = db.collection("users").document(uid).collection("bookmarks").document(safeId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun savePreferences(
        defaultQuality: DefaultQualityPreset,
        wifiOnly: Boolean,
        themeMode: AppThemeMode
    ): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/preferences/settings"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("preferences").document("settings")
            docPath = docRef.path

            val existing = docRef.get().await()
            if (existing.exists()) {
                docRef.update(
                    mapOf(
                        "defaultQuality" to defaultQuality.name,
                        "wifiOnly" to wifiOnly,
                        "themeMode" to themeMode.name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "defaultQuality" to defaultQuality.name,
                        "wifiOnly" to wifiOnly,
                        "themeMode" to themeMode.name,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }
}
