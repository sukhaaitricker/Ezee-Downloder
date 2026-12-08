package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.example.R
import com.example.data.cloud.CloudDownloadRecord
import com.example.data.local.DownloadRecordEntity
import com.example.data.local.UserPreferences
import com.example.model.DownloadStatus
import com.example.model.MediaType
import com.example.model.SocialPlatform
import com.example.model.UiState
import com.example.model.formatFileSize
import com.example.model.formatTransferSpeed
import com.example.ui.components.AdBannerSlot
import com.example.ui.components.PlatformPillBadge
import com.example.ui.components.mediaTypeIcon
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.viewmodel.AudioPlaybackState

private enum class LibraryFilter(val label: String) {
    ALL("All"),
    VIDEO("Video"),
    AUDIO("Audio"),
    IMAGE("Photo"),
    FAVORITES("Favorites"),
    CLOUD("Cloud Sync")
}

@Composable
fun LibraryScreen(
    localDownloads: List<DownloadRecordEntity>,
    cloudHistoryState: UiState<List<CloudDownloadRecord>>,
    audioPlayback: AudioPlaybackState,
    preferences: UserPreferences,
    isSignedIn: Boolean,
    onCancelDownload: (String) -> Unit,
    onRetryDownload: (String) -> Unit,
    onToggleFavorite: (DownloadRecordEntity) -> Unit,
    onDeleteLocal: (DownloadRecordEntity) -> Unit,
    onDeleteCloud: (String) -> Unit,
    onToggleAudioPlayback: (DownloadRecordEntity) -> Unit,
    onStopAudioPlayback: () -> Unit,
    onAnalyzeUrlAgain: (String) -> Unit,
    onGoToDownloadHub: () -> Unit,
    onOpenProSettings: () -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(LibraryFilter.ALL) }
    var previewPhotoRecord by remember { mutableStateOf<DownloadRecordEntity?>(null) }

    val availableFilters = remember(isSignedIn) {
        if (isSignedIn) LibraryFilter.entries else LibraryFilter.entries.filter { it != LibraryFilter.CLOUD }
    }

    val filteredLocal = remember(localDownloads, searchQuery, activeFilter) {
        localDownloads.filter { item ->
            val matchesQuery = searchQuery.isBlank() ||
                item.title.contains(searchQuery, ignoreCase = true) ||
                item.platform.contains(searchQuery, ignoreCase = true) ||
                item.qualityLabel.contains(searchQuery, ignoreCase = true)
            val matchesFilter = when (activeFilter) {
                LibraryFilter.ALL -> true
                LibraryFilter.VIDEO -> item.mediaType == MediaType.VIDEO.name
                LibraryFilter.AUDIO -> item.mediaType == MediaType.AUDIO.name
                LibraryFilter.IMAGE -> item.mediaType == MediaType.IMAGE.name
                LibraryFilter.FAVORITES -> item.favorite
                LibraryFilter.CLOUD -> false
            }
            matchesQuery && matchesFilter
        }
    }

    // Full-screen photo preview dialog
    previewPhotoRecord?.let { photo ->
        Dialog(onDismissRequest = { previewPhotoRecord = null }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = photo.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { previewPhotoRecord = null }) {
                            Icon(Icons.Filled.Close, contentDescription = "Close preview")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    AsyncImage(
                        model = photo.localUri?.let { Uri.parse(it) } ?: photo.thumbnailUrl,
                        contentDescription = photo.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${photo.qualityLabel} • ${formatFileSize(photo.fileSizeBytes)}",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(
                            onClick = {
                                shareLocalMedia(context, photo)
                            }
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share")
                        }
                    }
                }
            }
        }
    }

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
        ) {
            // Search & Filter Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search downloads, platform, or quality...") },
                    leadingIcon = {
                        Icon(Icons.Filled.Search, contentDescription = "Search")
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("library_search_input")
                )

                Spacer(Modifier.height(10.dp))

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(availableFilters) { filter ->
                        FilterChip(
                            selected = activeFilter == filter,
                            onClick = { activeFilter = filter },
                            label = { Text(filter.label) },
                            leadingIcon = if (filter == LibraryFilter.CLOUD) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Cloud,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            modifier = Modifier.testTag("library_filter_${filter.name.lowercase()}")
                        )
                    }
                }
            }

            if (activeFilter == LibraryFilter.CLOUD) {
                CloudHistoryContent(
                    cloudHistoryState = cloudHistoryState,
                    onReDownload = onAnalyzeUrlAgain,
                    onDeleteCloud = onDeleteCloud,
                    modifier = Modifier.weight(1f)
                )
            } else if (filteredLocal.isEmpty()) {
                LibraryEmptyState(
                    isFiltered = searchQuery.isNotBlank() || activeFilter != LibraryFilter.ALL,
                    onGoToDownloadHub = onGoToDownloadHub,
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(filteredLocal, key = { it.id }) { record ->
                        DownloadLibraryCard(
                            record = record,
                            isPlayingAudio = audioPlayback.playingRecordId == record.id && audioPlayback.isPlaying,
                            onCancel = { onCancelDownload(record.id) },
                            onRetry = { onRetryDownload(record.id) },
                            onToggleFavorite = { onToggleFavorite(record) },
                            onDelete = { onDeleteLocal(record) },
                            onShare = { shareLocalMedia(context, record) },
                            onOpen = {
                                when (MediaType.safeValueOf(record.mediaType)) {
                                    MediaType.AUDIO -> onToggleAudioPlayback(record)
                                    MediaType.IMAGE -> previewPhotoRecord = record
                                    MediaType.VIDEO -> openLocalMediaExternally(context, record)
                                }
                            }
                        )
                    }
                    item {
                        Spacer(Modifier.height(6.dp))
                        AdBannerSlot(
                            visible = preferences.showAdSlotPreviews && !preferences.proPreviewActive,
                            bannerUnitId = preferences.adMobBannerUnitId,
                            onUpgradeOrConfigureClick = onOpenProSettings
                        )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }

            // Inline Audio Mini-Player Bar
            if (audioPlayback.playingRecordId != null) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("inline_audio_player")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MusicNote,
                            contentDescription = "Audio player",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = audioPlayback.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        val activeRecord = localDownloads.firstOrNull { it.id == audioPlayback.playingRecordId }
                        IconButton(
                            onClick = { activeRecord?.let(onToggleAudioPlayback) }
                        ) {
                            Icon(
                                imageVector = if (audioPlayback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (audioPlayback.isPlaying) "Pause" else "Play"
                            )
                        }
                        IconButton(onClick = onStopAudioPlayback) {
                            Icon(Icons.Filled.Close, contentDescription = "Stop audio")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadLibraryCard(
    record: DownloadRecordEntity,
    isPlayingAudio: Boolean,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
    onShare: () -> Unit,
    onOpen: () -> Unit
) {
    val status = DownloadStatus.safeValueOf(record.status)
    val mediaType = MediaType.safeValueOf(record.mediaType)
    val platform = SocialPlatform.safeValueOf(record.platform)
    val isActive = status == DownloadStatus.QUEUED || status == DownloadStatus.DOWNLOADING
    val isCompleted = status == DownloadStatus.COMPLETED

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = isCompleted, onClick = onOpen)
            .testTag("download_card_${record.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    val thumbModel: Any? = when {
                        mediaType == MediaType.IMAGE && !record.localUri.isNullOrBlank() -> Uri.parse(record.localUri)
                        !record.thumbnailUrl.isNullOrBlank() -> record.thumbnailUrl
                        else -> null
                    }
                    if (thumbModel != null) {
                        AsyncImage(
                            model = thumbModel,
                            contentDescription = record.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    } else {
                        Icon(
                            imageVector = mediaTypeIcon(mediaType),
                            contentDescription = mediaType.displayName,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = record.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PlatformPillBadge(platform = platform)
                        Text(
                            text = record.qualityLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = when (status) {
                            DownloadStatus.DOWNLOADING ->
                                "${formatFileSize(record.downloadedBytes)} / ${formatFileSize(record.fileSizeBytes)} • ${formatTransferSpeed(record.speedBytesPerSec)}"
                            DownloadStatus.QUEUED -> "Queued..."
                            DownloadStatus.COMPLETED ->
                                "${mediaType.displayName} • ${formatFileSize(record.fileSizeBytes)}"
                            DownloadStatus.FAILED -> record.errorMessage ?: "Download failed"
                            DownloadStatus.CANCELLED -> "Cancelled"
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (status == DownloadStatus.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isCompleted) {
                    IconButton(
                        onClick = onToggleFavorite,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = if (record.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            contentDescription = if (record.favorite) "Remove favorite" else "Add favorite",
                            tint = if (record.favorite) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (isActive) {
                Spacer(Modifier.height(10.dp))
                val progress = if (record.fileSizeBytes > 0) {
                    (record.downloadedBytes.toFloat() / record.fileSizeBytes.toFloat()).coerceIn(0f, 1f)
                } else 0f
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .weight(1f)
                            .height(7.dp)
                            .clip(RoundedCornerShape(99.dp))
                    )
                    TextButton(onClick = onCancel) {
                        Text("Cancel")
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (status == DownloadStatus.FAILED || status == DownloadStatus.CANCELLED) {
                        TextButton(onClick = onRetry) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Retry")
                        }
                    }
                    if (isCompleted) {
                        TextButton(onClick = onOpen) {
                            Icon(
                                imageVector = when {
                                    mediaType == MediaType.AUDIO && isPlayingAudio -> Icons.Filled.Pause
                                    mediaType == MediaType.AUDIO -> Icons.Filled.PlayArrow
                                    else -> Icons.Filled.OpenInNew
                                },
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                when {
                                    mediaType == MediaType.AUDIO && isPlayingAudio -> "Pause"
                                    mediaType == MediaType.AUDIO -> "Play"
                                    mediaType == MediaType.IMAGE -> "Preview"
                                    else -> "Open"
                                }
                            )
                        }
                        TextButton(onClick = onShare) {
                            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Share")
                        }
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = "Delete record",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudHistoryContent(
    cloudHistoryState: UiState<List<CloudDownloadRecord>>,
    onReDownload: (String) -> Unit,
    onDeleteCloud: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    when (cloudHistoryState) {
        is UiState.Loading -> {
            Box(contentAlignment = Alignment.Center, modifier = modifier.fillMaxWidth()) {
                Text("Syncing cloud history...")
            }
        }
        is UiState.Error -> {
            Box(
                contentAlignment = Alignment.Center,
                modifier = modifier
                    .fillMaxWidth()
                    .padding(24.dp)
            ) {
                Text(
                    text = cloudHistoryState.message,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            }
        }
        is UiState.Success -> {
            val records = cloudHistoryState.data
            if (records.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(24.dp)
                ) {
                    Text(
                        text = "No cloud-synced downloads yet. Completed downloads automatically sync to your Google account.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = modifier.fillMaxWidth()
                ) {
                    items(records, key = { it.id }) { item ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(14.dp)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer)
                                ) {
                                    Icon(
                                        imageVector = mediaTypeIcon(MediaType.safeValueOf(item.mediaType)),
                                        contentDescription = item.mediaType,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${item.qualityLabel} • ${formatFileSize(item.fileSizeBytes)}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { onReDownload(item.sourceUrl) }) {
                                    Icon(Icons.Filled.Download, contentDescription = "Re-download")
                                }
                                IconButton(onClick = { onDeleteCloud(item.id) }) {
                                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove from cloud")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryEmptyState(
    isFiltered: Boolean,
    onGoToDownloadHub: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(28.dp)
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_empty_library_1796755275888),
            contentDescription = "Empty media library illustration",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth(0.78f)
                .height(170.dp)
                .clip(RoundedCornerShape(22.dp))
        )
        Spacer(Modifier.height(18.dp))
        Text(
            text = if (isFiltered) "No matching downloads" else "Your Media Library is Empty",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isFiltered) {
                "Try another filter chip or clear your search query."
            } else {
                "Paste any video, photo, or audio link in the Download tab or save WhatsApp statuses to see them organized here."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (!isFiltered) {
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onGoToDownloadHub,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.height(48.dp)
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Start Downloading")
            }
        }
    }
}

private fun shareLocalMedia(context: android.content.Context, record: DownloadRecordEntity) {
    val uriStr = record.localUri ?: return
    runCatching {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = record.mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Share ${record.title}"))
    }
}

private fun openLocalMediaExternally(context: android.content.Context, record: DownloadRecordEntity) {
    val uriStr = record.localUri ?: return
    runCatching {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uriStr), record.mimeType.ifBlank { "video/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(viewIntent)
    }
}
