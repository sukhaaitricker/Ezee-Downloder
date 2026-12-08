package com.example.data.media

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.example.data.local.DownloadDao
import com.example.data.local.DownloadRecordEntity
import com.example.model.DownloadStatus
import com.example.model.MediaFormatOption
import com.example.model.MediaType
import com.example.model.ResolvedMedia
import com.example.model.SocialPlatform
import com.example.model.WhatsAppStatusItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class MediaDownloadEngine(
    private val context: Context,
    private val downloadDao: DownloadDao,
    private val onDownloadCompleted: suspend (DownloadRecordEntity) -> Unit = {}
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val userAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

    fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    suspend fun enqueueDownload(
        media: ResolvedMedia,
        option: MediaFormatOption,
        wifiOnly: Boolean
    ): Result<String> {
        if (wifiOnly && !isOnWifi()) {
            return Result.failure(
                IllegalStateException("Wi-Fi Only mode is enabled. Connect to Wi-Fi or turn off Wi-Fi Only in Settings.")
            )
        }
        val recordId = "dl_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val record = DownloadRecordEntity(
            id = recordId,
            title = media.title.trim().take(160).ifBlank { "Ezee Media" },
            sourceUrl = media.sourceUrl,
            downloadUrl = option.downloadUrl,
            platform = media.platform.name,
            mediaType = option.mediaType.name,
            qualityLabel = option.qualityLabel,
            mimeType = option.mimeType,
            extension = option.extension,
            fileSizeBytes = option.fileSizeBytes ?: 0L,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            status = DownloadStatus.QUEUED.name,
            thumbnailUrl = media.thumbnailUrl,
            favorite = false,
            createdAt = System.currentTimeMillis()
        )
        downloadDao.upsert(record)
        startDownloadJob(record)
        return Result.success(recordId)
    }

    suspend fun retryDownload(recordId: String, wifiOnly: Boolean): Result<Unit> {
        if (wifiOnly && !isOnWifi()) {
            return Result.failure(
                IllegalStateException("Wi-Fi Only mode is enabled. Connect to Wi-Fi or change Settings.")
            )
        }
        val existing = downloadDao.getById(recordId)
            ?: return Result.failure(IllegalArgumentException("Download record not found."))
        val resetRecord = existing.copy(
            status = DownloadStatus.QUEUED.name,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            errorMessage = null
        )
        downloadDao.upsert(resetRecord)
        startDownloadJob(resetRecord)
        return Result.success(Unit)
    }

    fun cancelDownload(recordId: String) {
        activeJobs.remove(recordId)?.cancel()
        engineScope.launch {
            downloadDao.markFailedOrCancelled(
                id = recordId,
                status = DownloadStatus.CANCELLED.name,
                errorMessage = "Cancelled by user"
            )
        }
    }

    private fun startDownloadJob(record: DownloadRecordEntity) {
        activeJobs.remove(record.id)?.cancel()
        val job = engineScope.launch {
            var pendingUri: Uri? = null
            var legacyFile: File? = null
            try {
                downloadDao.updateProgress(
                    id = record.id,
                    downloadedBytes = 0L,
                    totalBytes = record.fileSizeBytes,
                    speedBytesPerSec = 0L,
                    status = DownloadStatus.DOWNLOADING.name
                )

                val request = Request.Builder()
                    .url(record.downloadUrl)
                    .header("User-Agent", userAgent)
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("Download failed (HTTP ${response.code})")
                    }
                    val body = response.body ?: throw IllegalStateException("Empty media response")
                    val totalBytes = body.contentLength().takeIf { it > 0 } ?: record.fileSizeBytes
                    val safeFileName = buildSafeFilename(record.title, record.extension)
                    val mediaType = MediaType.safeValueOf(record.mediaType)

                    val target = openOutputTarget(safeFileName, record.mimeType, mediaType)
                    pendingUri = target.mediaStoreUri
                    legacyFile = target.legacyFile

                    var bytesCopied = 0L
                    var lastEmitTime = System.currentTimeMillis()
                    var lastEmitBytes = 0L

                    body.byteStream().use { input ->
                        target.outputStream.use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                if (!isActive) throw CancellationException("Cancelled")
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                bytesCopied += read

                                val now = System.currentTimeMillis()
                                val elapsed = now - lastEmitTime
                                if (elapsed >= 250L) {
                                    val deltaBytes = bytesCopied - lastEmitBytes
                                    val speed = if (elapsed > 0) (deltaBytes * 1000L) / elapsed else 0L
                                    downloadDao.updateProgress(
                                        id = record.id,
                                        downloadedBytes = bytesCopied,
                                        totalBytes = maxOf(totalBytes, bytesCopied),
                                        speedBytesPerSec = speed,
                                        status = DownloadStatus.DOWNLOADING.name
                                    )
                                    lastEmitTime = now
                                    lastEmitBytes = bytesCopied
                                }
                            }
                            output.flush()
                        }
                    }

                    val finalUriString = finalizeOutputTarget(target)
                    downloadDao.markCompleted(
                        id = record.id,
                        status = DownloadStatus.COMPLETED.name,
                        localUri = finalUriString,
                        finalSize = bytesCopied
                    )
                    val completedRecord = record.copy(
                        status = DownloadStatus.COMPLETED.name,
                        localUri = finalUriString,
                        downloadedBytes = bytesCopied,
                        fileSizeBytes = bytesCopied,
                        speedBytesPerSec = 0L
                    )
                    runCatching { onDownloadCompleted(completedRecord) }
                }
            } catch (e: CancellationException) {
                cleanupFailedTarget(pendingUri, legacyFile)
                downloadDao.markFailedOrCancelled(
                    id = record.id,
                    status = DownloadStatus.CANCELLED.name,
                    errorMessage = "Cancelled by user"
                )
            } catch (e: Exception) {
                cleanupFailedTarget(pendingUri, legacyFile)
                downloadDao.markFailedOrCancelled(
                    id = record.id,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = e.localizedMessage ?: "Download interrupted"
                )
            } finally {
                activeJobs.remove(record.id)
            }
        }
        activeJobs[record.id] = job
    }

    /**
     * Play-policy compliant WhatsApp / Device folder scanner using Storage Access Framework (OpenDocumentTree).
     * Never requests broad READ_EXTERNAL_STORAGE or READ_MEDIA_* permissions.
     */
    suspend fun scanSafFolderForStatuses(treeUri: Uri): List<WhatsAppStatusItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<WhatsAppStatusItem>()
        try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    val childId = cursor.getString(idIdx) ?: continue
                    val name = cursor.getString(nameIdx) ?: "status_media"
                    val mime = cursor.getString(mimeIdx)?.lowercase(Locale.US).orEmpty()
                    val size = cursor.getLong(sizeIdx)
                    val modified = cursor.getLong(modIdx)

                    val type = when {
                        mime.startsWith("video/") -> MediaType.VIDEO
                        mime.startsWith("image/") -> MediaType.IMAGE
                        mime.startsWith("audio/") -> MediaType.AUDIO
                        else -> continue
                    }
                    if (name.startsWith(".nomedia")) continue
                    val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    items.add(
                        WhatsAppStatusItem(
                            uri = childUri,
                            name = name,
                            mediaType = type,
                            sizeBytes = size,
                            lastModified = modified
                        )
                    )
                }
            }
        } catch (_: Exception) {
            return@withContext emptyList()
        }
        items.sortedByDescending { it.lastModified }
    }

    /**
     * Copies a user-selected media URI (from SAF Status folder or Android Photo Picker) into MediaStore
     * and records it in the Ezee Downloader Library.
     */
    suspend fun saveLocalStatusUriToGallery(
        sourceUri: Uri,
        displayName: String,
        mediaType: MediaType
    ): Result<DownloadRecordEntity> = withContext(Dispatchers.IO) {
        try {
            val mime = context.contentResolver.getType(sourceUri) ?: when (mediaType) {
                MediaType.VIDEO -> "video/mp4"
                MediaType.AUDIO -> "audio/mpeg"
                MediaType.IMAGE -> "image/jpeg"
            }
            val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US).ifBlank {
                when (mediaType) {
                    MediaType.VIDEO -> "mp4"
                    MediaType.AUDIO -> "mp3"
                    MediaType.IMAGE -> "jpg"
                }
            }
            val safeFileName = buildSafeFilename(displayName.substringBeforeLast('.'), ext)
            val target = openOutputTarget(safeFileName, mime, mediaType)

            var copied = 0L
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                target.outputStream.use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val r = input.read(buffer)
                        if (r == -1) break
                        output.write(buffer, 0, r)
                        copied += r
                    }
                    output.flush()
                }
            } ?: throw IllegalStateException("Cannot read selected status file")

            val finalUri = finalizeOutputTarget(target)
            val record = DownloadRecordEntity(
                id = "wa_${UUID.randomUUID().toString().replace("-", "").take(16)}",
                title = displayName.substringBeforeLast('.').ifBlank { "WhatsApp Status" },
                sourceUrl = "https://whatsapp.com/status/$safeFileName",
                downloadUrl = sourceUri.toString(),
                platform = SocialPlatform.WHATSAPP.name,
                mediaType = mediaType.name,
                qualityLabel = "Original Status",
                mimeType = mime,
                extension = ext,
                fileSizeBytes = copied,
                downloadedBytes = copied,
                speedBytesPerSec = 0L,
                status = DownloadStatus.COMPLETED.name,
                localUri = finalUri,
                thumbnailUrl = null,
                favorite = false,
                createdAt = System.currentTimeMillis()
            )
            downloadDao.upsert(record)
            runCatching { onDownloadCompleted(record) }
            Result.success(record)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private data class OutputTarget(
        val outputStream: OutputStream,
        val mediaStoreUri: Uri?,
        val legacyFile: File?
    )

    private fun openOutputTarget(
        fileName: String,
        mimeType: String,
        mediaType: MediaType
    ): OutputTarget {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when (mediaType) {
                MediaType.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaType.AUDIO -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaType.IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val relativeDir = when (mediaType) {
                MediaType.VIDEO -> "${Environment.DIRECTORY_MOVIES}/EzeeDownloader"
                MediaType.AUDIO -> "${Environment.DIRECTORY_MUSIC}/EzeeDownloader"
                MediaType.IMAGE -> "${Environment.DIRECTORY_PICTURES}/EzeeDownloader"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(collection, values)
                ?: throw IllegalStateException("Failed to create MediaStore entry")
            val stream = context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Failed to open MediaStore stream")
            return OutputTarget(outputStream = stream, mediaStoreUri = uri, legacyFile = null)
        } else {
            val baseDir = when (mediaType) {
                MediaType.VIDEO -> context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                MediaType.AUDIO -> context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
                MediaType.IMAGE -> context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            } ?: context.filesDir
            val folder = File(baseDir, "EzeeDownloader").apply { mkdirs() }
            val file = File(folder, fileName)
            return OutputTarget(
                outputStream = FileOutputStream(file),
                mediaStoreUri = null,
                legacyFile = file
            )
        }
    }

    private fun finalizeOutputTarget(target: OutputTarget): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && target.mediaStoreUri != null) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            context.contentResolver.update(target.mediaStoreUri, values, null, null)
            return target.mediaStoreUri.toString()
        }
        return Uri.fromFile(target.legacyFile!!).toString()
    }

    private fun cleanupFailedTarget(uri: Uri?, legacyFile: File?) {
        if (uri != null) {
            runCatching { context.contentResolver.delete(uri, null, null) }
        }
        if (legacyFile != null && legacyFile.exists()) {
            runCatching { legacyFile.delete() }
        }
    }

    private fun buildSafeFilename(title: String, extension: String): String {
        val cleanTitle = title.replace(Regex("[^a-zA-Z0-9\\-_ ]"), "")
            .trim()
            .replace(Regex("\\s+"), "_")
            .take(50)
            .ifBlank { "ezee_media" }
        val cleanExt = extension.replace(Regex("[^a-zA-Z0-9]"), "").ifBlank { "mp4" }
        return "${cleanTitle}_${System.currentTimeMillis() % 100000}.$cleanExt"
    }
}
