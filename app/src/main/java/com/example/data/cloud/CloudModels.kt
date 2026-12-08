package com.example.data.cloud

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class CloudDownloadRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val sourceUrl: String = "",
    val platform: String = "DIRECT",
    val mediaType: String = "VIDEO",
    val qualityLabel: String = "Original",
    val fileSizeBytes: Long = 0L,
    val favorite: Boolean = false,
    val thumbnailUrl: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudBookmark(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val url: String = "",
    val platform: String = "DIRECT",
    val preferredMediaType: String = "VIDEO",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudPreferences(
    @DocumentId val id: String = "",
    val userId: String = "",
    val defaultQuality: String = "HD_1080",
    val wifiOnly: Boolean = false,
    val themeMode: String = "SYSTEM",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)
