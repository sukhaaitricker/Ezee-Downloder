package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.model.DownloadStatus
import com.example.model.MediaType
import com.example.model.SocialPlatform

@Entity(tableName = "download_records")
data class DownloadRecordEntity(
    @PrimaryKey val id: String,
    val title: String,
    val sourceUrl: String,
    val downloadUrl: String,
    val platform: String = SocialPlatform.DIRECT.name,
    val mediaType: String = MediaType.VIDEO.name,
    val qualityLabel: String = "Original",
    val mimeType: String = "video/mp4",
    val extension: String = "mp4",
    val fileSizeBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val status: String = DownloadStatus.QUEUED.name,
    val localUri: String? = null,
    val thumbnailUrl: String? = null,
    val errorMessage: String? = null,
    val favorite: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "bookmarks")
data class BookmarkEntity(
    @PrimaryKey val id: String,
    val title: String,
    val url: String,
    val platform: String = SocialPlatform.DIRECT.name,
    val preferredMediaType: String = MediaType.VIDEO.name,
    val createdAt: Long = System.currentTimeMillis()
)
