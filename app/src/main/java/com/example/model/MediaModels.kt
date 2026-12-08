package com.example.model

import android.net.Uri
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow

enum class SocialPlatform(val displayName: String, val hostHints: List<String>) {
    INSTAGRAM("Instagram", listOf("instagram.com", "instagr.am")),
    FACEBOOK("Facebook", listOf("facebook.com", "fb.watch", "fb.com")),
    YOUTUBE("YouTube", listOf("youtube.com", "youtu.be", "music.youtube.com")),
    TIKTOK("TikTok", listOf("tiktok.com", "vm.tiktok.com", "vt.tiktok.com")),
    WHATSAPP("WhatsApp", listOf("whatsapp.com", "wa.me")),
    THREADS("Threads", listOf("threads.net", "threads.com")),
    SNAPCHAT("Snapchat", listOf("snapchat.com", "t.snapchat.com")),
    DIRECT("Direct Link", emptyList());

    companion object {
        fun detectFromUrl(rawUrl: String): SocialPlatform {
            val lower = rawUrl.trim().lowercase(Locale.US)
            return entries.firstOrNull { platform ->
                platform.hostHints.any { hint -> lower.contains(hint) }
            } ?: DIRECT
        }

        fun safeValueOf(raw: String?): SocialPlatform =
            entries.firstOrNull { it.name == raw } ?: DIRECT
    }
}

enum class MediaType(val displayName: String) {
    VIDEO("Video"),
    AUDIO("Audio"),
    IMAGE("Photo");

    companion object {
        fun safeValueOf(raw: String?): MediaType =
            entries.firstOrNull { it.name == raw } ?: VIDEO
    }
}

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    FAILED,
    CANCELLED;

    companion object {
        fun safeValueOf(raw: String?): DownloadStatus =
            entries.firstOrNull { it.name == raw } ?: FAILED
    }
}

enum class DefaultQualityPreset(val label: String) {
    BEST("Best Available"),
    HD_1080("1080p Full HD"),
    HD_720("720p HD"),
    SD_480("480p Data Saver"),
    AUDIO_HIGH("Audio Only (High)");

    companion object {
        fun safeValueOf(raw: String?): DefaultQualityPreset =
            entries.firstOrNull { it.name == raw } ?: HD_1080
    }
}

data class MediaFormatOption(
    val id: String,
    val mediaType: MediaType,
    val qualityLabel: String,
    val subtitle: String,
    val mimeType: String,
    val extension: String,
    val fileSizeBytes: Long?,
    val downloadUrl: String,
    val isHd: Boolean = false
)

data class ResolvedMedia(
    val sourceUrl: String,
    val platform: SocialPlatform,
    val title: String,
    val thumbnailUrl: String? = null,
    val author: String? = null,
    val options: List<MediaFormatOption>
)

data class WhatsAppStatusItem(
    val uri: Uri,
    val name: String,
    val mediaType: MediaType,
    val sizeBytes: Long,
    val lastModified: Long
)

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

fun formatFileSize(bytes: Long?): String {
    if (bytes == null || bytes <= 0L) return "Size unknown"
    val units = arrayOf("B", "KB", "MB", "GB")
    val digitGroups = (log10(bytes.toDouble()) / log10(1024.0)).toInt().coerceIn(0, units.lastIndex)
    val value = bytes / 1024.0.pow(digitGroups.toDouble())
    return if (digitGroups == 0) {
        "$bytes B"
    } else {
        String.format(Locale.US, "%.1f %s", value, units[digitGroups])
    }
}

fun formatTransferSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "0 KB/s"
    return "${formatFileSize(bytesPerSec)}/s"
}
