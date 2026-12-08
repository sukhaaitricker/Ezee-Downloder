package com.example.viewmodel

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.cloud.CloudBookmark
import com.example.data.cloud.CloudDownloadRecord
import com.example.data.cloud.CloudSyncRepository
import com.example.data.local.BookmarkEntity
import com.example.data.local.DownloadRecordEntity
import com.example.data.local.EzeeDatabase
import com.example.data.local.UserPreferences
import com.example.data.local.UserPreferencesRepository
import com.example.data.media.AnalyzeResult
import com.example.data.media.MediaDownloadEngine
import com.example.data.media.MediaResolverRepository
import com.example.model.DefaultQualityPreset
import com.example.model.MediaFormatOption
import com.example.model.MediaType
import com.example.model.ResolvedMedia
import com.example.model.SocialPlatform
import com.example.model.UiState
import com.example.model.WhatsAppStatusItem
import com.example.ui.theme.AppThemeMode
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

sealed interface AnalyzeUiState {
    data object Idle : AnalyzeUiState
    data object Loading : AnalyzeUiState
    data class Resolved(
        val media: ResolvedMedia,
        val selectedOptionId: String
    ) : AnalyzeUiState
    data class NeedsExtractor(
        val url: String,
        val platform: SocialPlatform,
        val title: String?,
        val thumbnailUrl: String?,
        val reason: String
    ) : AnalyzeUiState
    data class Error(val message: String) : AnalyzeUiState
}

data class AudioPlaybackState(
    val playingRecordId: String? = null,
    val title: String = "",
    val isPlaying: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
class EzeeViewModel(
    private val appContext: Context,
    private val database: EzeeDatabase,
    private val preferencesRepository: UserPreferencesRepository,
    private val cloudSyncRepository: CloudSyncRepository,
    private val mediaResolver: MediaResolverRepository,
    initialUserId: String?
) : ViewModel() {

    private val currentUidFlow = MutableStateFlow(initialUserId?.takeIf { it.isNotBlank() })

    private val downloadEngine = MediaDownloadEngine(
        context = appContext,
        downloadDao = database.downloadDao(),
        onDownloadCompleted = { completed ->
            if (!currentUidFlow.value.isNullOrBlank() && Firebase.auth.currentUser != null) {
                cloudSyncRepository.syncDownloadRecord(completed)
            }
        }
    )

    val preferences: StateFlow<UserPreferences> = preferencesRepository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UserPreferences())

    val localDownloads: StateFlow<List<DownloadRecordEntity>> = database.downloadDao()
        .observeAllDownloads()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val localBookmarks: StateFlow<List<BookmarkEntity>> = database.bookmarkDao()
        .observeAllBookmarks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val cloudHistoryState: StateFlow<UiState<List<CloudDownloadRecord>>> = currentUidFlow
        .flatMapLatest { uid ->
            if (uid.isNullOrBlank() || Firebase.auth.currentUser?.uid != uid) {
                flowOf(UiState.Success(emptyList()))
            } else {
                cloudSyncRepository.observeCloudHistory(uid)
                    .map<List<CloudDownloadRecord>, UiState<List<CloudDownloadRecord>>> { UiState.Success(it) }
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        val rootError = firestoreError ?: error
                        emit(UiState.Error(rootError.message ?: "Unable to sync cloud history"))
                    }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UiState.Success(emptyList()))

    val cloudBookmarksState: StateFlow<UiState<List<CloudBookmark>>> = currentUidFlow
        .flatMapLatest { uid ->
            if (uid.isNullOrBlank() || Firebase.auth.currentUser?.uid != uid) {
                flowOf(UiState.Success(emptyList()))
            } else {
                cloudSyncRepository.observeCloudBookmarks(uid)
                    .map<List<CloudBookmark>, UiState<List<CloudBookmark>>> { UiState.Success(it) }
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        val rootError = firestoreError ?: error
                        emit(UiState.Error(rootError.message ?: "Unable to sync cloud bookmarks"))
                    }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UiState.Success(emptyList()))

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

    private val _analyzeUiState = MutableStateFlow<AnalyzeUiState>(AnalyzeUiState.Idle)
    val analyzeUiState: StateFlow<AnalyzeUiState> = _analyzeUiState.asStateFlow()

    private val _whatsAppStatuses = MutableStateFlow<List<WhatsAppStatusItem>>(emptyList())
    val whatsAppStatuses: StateFlow<List<WhatsAppStatusItem>> = _whatsAppStatuses.asStateFlow()

    private val _isScanningStatuses = MutableStateFlow(false)
    val isScanningStatuses: StateFlow<Boolean> = _isScanningStatuses.asStateFlow()

    private val _audioPlayback = MutableStateFlow(AudioPlaybackState())
    val audioPlayback: StateFlow<AudioPlaybackState> = _audioPlayback.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private var mediaPlayer: MediaPlayer? = null

    init {
        viewModelScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                if (prefs.savedWhatsAppTreeUri.isNotBlank() && _whatsAppStatuses.value.isEmpty()) {
                    runCatching {
                        val uri = Uri.parse(prefs.savedWhatsAppTreeUri)
                        val found = downloadEngine.scanSafFolderForStatuses(uri)
                        _whatsAppStatuses.value = found
                    }
                }
            }
        }
    }

    fun updateUrlInput(value: String) {
        _urlInput.value = value
        if (_analyzeUiState.value is AnalyzeUiState.Error) {
            _analyzeUiState.value = AnalyzeUiState.Idle
        }
    }

    fun clearAnalyzeSheet() {
        _analyzeUiState.value = AnalyzeUiState.Idle
    }

    fun analyzeCurrentUrl(overrideUrl: String? = null) {
        val target = (overrideUrl ?: _urlInput.value).trim()
        if (target.isEmpty()) {
            _analyzeUiState.value = AnalyzeUiState.Error("Paste a video, audio, or photo URL first.")
            return
        }
        _urlInput.value = target
        viewModelScope.launch {
            _analyzeUiState.value = AnalyzeUiState.Loading
            val prefs = preferences.value
            when (
                val result = mediaResolver.analyzeUrl(
                    rawInput = target,
                    customExtractorBaseUrl = prefs.customExtractorBaseUrl,
                    customExtractorApiKey = prefs.customExtractorApiKey
                )
            ) {
                is AnalyzeResult.Success -> {
                    val defaultOption = pickPreferredOption(result.media.options, prefs.defaultQuality)
                    _analyzeUiState.value = AnalyzeUiState.Resolved(
                        media = result.media,
                        selectedOptionId = defaultOption.id
                    )
                }
                is AnalyzeResult.NeedsExtractorSetup -> {
                    _analyzeUiState.value = AnalyzeUiState.NeedsExtractor(
                        url = result.url,
                        platform = result.platform,
                        title = result.title,
                        thumbnailUrl = result.thumbnailUrl,
                        reason = result.reason
                    )
                }
                is AnalyzeResult.Error -> {
                    _analyzeUiState.value = AnalyzeUiState.Error(result.message)
                }
            }
        }
    }

    fun selectFormatOption(optionId: String) {
        val current = _analyzeUiState.value
        if (current is AnalyzeUiState.Resolved) {
            _analyzeUiState.value = current.copy(selectedOptionId = optionId)
        }
    }

    fun downloadSelectedOption() {
        val current = _analyzeUiState.value
        if (current !is AnalyzeUiState.Resolved) return
        val option = current.media.options.firstOrNull { it.id == current.selectedOptionId }
            ?: current.media.options.firstOrNull()
            ?: return

        viewModelScope.launch {
            val result = downloadEngine.enqueueDownload(
                media = current.media,
                option = option,
                wifiOnly = preferences.value.wifiOnlyDownloads
            )
            result.fold(
                onSuccess = {
                    _analyzeUiState.value = AnalyzeUiState.Idle
                    _snackbarEvents.tryEmit("Downloading ${option.qualityLabel} to Ezee Library")
                },
                onFailure = { error ->
                    _snackbarEvents.tryEmit(error.message ?: "Unable to start download")
                }
            )
        }
    }

    fun retryDownload(recordId: String) {
        viewModelScope.launch {
            val res = downloadEngine.retryDownload(recordId, preferences.value.wifiOnlyDownloads)
            res.onFailure { _snackbarEvents.tryEmit(it.message ?: "Retry failed") }
        }
    }

    fun cancelDownload(recordId: String) {
        downloadEngine.cancelDownload(recordId)
        _snackbarEvents.tryEmit("Download cancelled")
    }

    fun toggleFavorite(record: DownloadRecordEntity) {
        viewModelScope.launch {
            val newValue = !record.favorite
            database.downloadDao().setFavorite(record.id, newValue)
            if (!currentUidFlow.value.isNullOrBlank() && Firebase.auth.currentUser != null) {
                cloudSyncRepository.updateHistoryFavorite(record.id, newValue)
            }
        }
    }

    fun deleteDownload(record: DownloadRecordEntity) {
        viewModelScope.launch {
            if (_audioPlayback.value.playingRecordId == record.id) {
                stopAudioPlayback()
            }
            database.downloadDao().deleteById(record.id)
            if (!currentUidFlow.value.isNullOrBlank() && Firebase.auth.currentUser != null) {
                cloudSyncRepository.deleteHistoryRecord(record.id)
            }
            _snackbarEvents.tryEmit("Removed from library")
        }
    }

    fun deleteCloudHistoryRecord(recordId: String) {
        viewModelScope.launch {
            if (!currentUidFlow.value.isNullOrBlank() && Firebase.auth.currentUser != null) {
                cloudSyncRepository.deleteHistoryRecord(recordId)
                    .onSuccess { _snackbarEvents.tryEmit("Removed from cloud history") }
                    .onFailure { _snackbarEvents.tryEmit(it.message ?: "Unable to remove cloud record") }
            }
        }
    }

    fun clearCompletedDownloads() {
        viewModelScope.launch {
            database.downloadDao().clearCompleted()
            _snackbarEvents.tryEmit("Cleared completed local records")
        }
    }

    fun saveBookmark(
        url: String,
        title: String? = null,
        preferredMediaType: MediaType = MediaType.VIDEO
    ) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) {
            _snackbarEvents.tryEmit("Enter a link to bookmark")
            return
        }
        viewModelScope.launch {
            val platform = SocialPlatform.detectFromUrl(cleanUrl)
            val id = "bm_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val safeTitle = title?.trim()?.takeIf { it.isNotBlank() } ?: "${platform.displayName} Saved Link"
            database.bookmarkDao().upsert(
                BookmarkEntity(
                    id = id,
                    title = safeTitle,
                    url = cleanUrl,
                    platform = platform.name,
                    preferredMediaType = preferredMediaType.name
                )
            )
            if (!currentUidFlow.value.isNullOrBlank() && Firebase.auth.currentUser != null) {
                cloudSyncRepository.saveBookmark(id, safeTitle, cleanUrl, platform, preferredMediaType)
            }
            _snackbarEvents.tryEmit("Saved link to Bookmarks")
        }
    }

    fun deleteBookmark(bookmarkId: String) {
        viewModelScope.launch {
            database.bookmarkDao().deleteById(bookmarkId)
            if (!currentUidFlow.value.isNullOrBlank() && Firebase.auth.currentUser != null) {
                cloudSyncRepository.deleteBookmark(bookmarkId)
            }
            _snackbarEvents.tryEmit("Bookmark removed")
        }
    }

    fun onWhatsAppFolderSelected(treeUri: Uri) {
        viewModelScope.launch {
            _isScanningStatuses.value = true
            preferencesRepository.saveWhatsAppTreeUri(treeUri.toString())
            val found = downloadEngine.scanSafFolderForStatuses(treeUri)
            _whatsAppStatuses.value = found
            _isScanningStatuses.value = false
            if (found.isEmpty()) {
                _snackbarEvents.tryEmit("No photo or video statuses found in that folder")
            } else {
                _snackbarEvents.tryEmit("Found ${found.size} status items")
            }
        }
    }

    fun saveWhatsAppStatus(item: WhatsAppStatusItem) {
        viewModelScope.launch {
            val result = downloadEngine.saveLocalStatusUriToGallery(
                sourceUri = item.uri,
                displayName = item.name,
                mediaType = item.mediaType
            )
            result.fold(
                onSuccess = { _snackbarEvents.tryEmit("Saved ${item.name} to Ezee Gallery") },
                onFailure = { _snackbarEvents.tryEmit(it.message ?: "Could not save status") }
            )
        }
    }

    fun importPickedVisualMedia(uri: Uri) {
        viewModelScope.launch {
            val mime = appContext.contentResolver.getType(uri).orEmpty()
            val mediaType = if (mime.startsWith("video/")) MediaType.VIDEO else MediaType.IMAGE
            val ext = if (mediaType == MediaType.VIDEO) "mp4" else "jpg"
            val name = "Status_${System.currentTimeMillis() % 10000}.$ext"
            val result = downloadEngine.saveLocalStatusUriToGallery(uri, name, mediaType)
            result.fold(
                onSuccess = { _snackbarEvents.tryEmit("Saved copy to Ezee Library") },
                onFailure = { _snackbarEvents.tryEmit(it.message ?: "Import failed") }
            )
        }
    }

    fun toggleAudioPlayback(record: DownloadRecordEntity) {
        val localUriStr = record.localUri
        if (localUriStr.isNullOrBlank()) {
            _snackbarEvents.tryEmit("Audio file is not available locally")
            return
        }
        val current = _audioPlayback.value
        if (current.playingRecordId == record.id && mediaPlayer != null) {
            if (mediaPlayer!!.isPlaying) {
                mediaPlayer!!.pause()
                _audioPlayback.value = current.copy(isPlaying = false)
            } else {
                mediaPlayer!!.start()
                _audioPlayback.value = current.copy(isPlaying = true)
            }
            return
        }
        stopAudioPlayback()
        runCatching {
            val player = MediaPlayer().apply {
                setDataSource(appContext, Uri.parse(localUriStr))
                setOnCompletionListener {
                    _audioPlayback.value = AudioPlaybackState()
                }
                prepare()
                start()
            }
            mediaPlayer = player
            _audioPlayback.value = AudioPlaybackState(
                playingRecordId = record.id,
                title = record.title,
                isPlaying = true
            )
        }.onFailure {
            _snackbarEvents.tryEmit("Unable to play this audio file")
            stopAudioPlayback()
        }
    }

    fun stopAudioPlayback() {
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        _audioPlayback.value = AudioPlaybackState()
    }

    fun setDefaultQuality(preset: DefaultQualityPreset) {
        viewModelScope.launch {
            preferencesRepository.setDefaultQuality(preset)
            syncPreferencesIfSignedIn(
                defaultQuality = preset,
                wifiOnly = preferences.value.wifiOnlyDownloads,
                themeMode = preferences.value.themeMode
            )
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setWifiOnly(enabled)
            syncPreferencesIfSignedIn(
                defaultQuality = preferences.value.defaultQuality,
                wifiOnly = enabled,
                themeMode = preferences.value.themeMode
            )
        }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            preferencesRepository.setThemeMode(mode)
            syncPreferencesIfSignedIn(
                defaultQuality = preferences.value.defaultQuality,
                wifiOnly = preferences.value.wifiOnlyDownloads,
                themeMode = mode
            )
        }
    }

    fun saveExtractorConfig(baseUrl: String, apiKey: String) {
        viewModelScope.launch {
            preferencesRepository.saveExtractorConfig(baseUrl, apiKey)
            _snackbarEvents.tryEmit(
                if (baseUrl.isBlank()) "Cleared custom extractor endpoint"
                else "Saved Extractor API configuration"
            )
        }
    }

    fun saveMonetizationConfig(
        showAdSlotPreviews: Boolean,
        bannerUnitId: String,
        rewardedUnitId: String,
        proPreviewActive: Boolean
    ) {
        viewModelScope.launch {
            preferencesRepository.saveMonetizationConfig(
                showAdSlotPreviews = showAdSlotPreviews,
                bannerUnitId = bannerUnitId,
                rewardedUnitId = rewardedUnitId,
                proPreviewActive = proPreviewActive
            )
            _snackbarEvents.tryEmit("Updated Monetization & Ad Slot settings")
        }
    }

    fun setProPreviewActive(active: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setProPreviewActive(active)
            _snackbarEvents.tryEmit(
                if (active) "Ezee Pro Preview enabled (Ad slots hidden)"
                else "Standard Ad-Supported layout active"
            )
        }
    }

    private suspend fun syncPreferencesIfSignedIn(
        defaultQuality: DefaultQualityPreset,
        wifiOnly: Boolean,
        themeMode: AppThemeMode
    ) {
        if (!currentUidFlow.value.isNullOrBlank() && Firebase.auth.currentUser != null) {
            cloudSyncRepository.savePreferences(defaultQuality, wifiOnly, themeMode)
        }
    }

    private fun pickPreferredOption(
        options: List<MediaFormatOption>,
        preset: DefaultQualityPreset
    ): MediaFormatOption {
        return when (preset) {
            DefaultQualityPreset.AUDIO_HIGH -> options.firstOrNull { it.mediaType == MediaType.AUDIO }
            DefaultQualityPreset.HD_1080 -> options.firstOrNull { it.qualityLabel.contains("1080") }
            DefaultQualityPreset.HD_720 -> options.firstOrNull { it.qualityLabel.contains("720") }
            DefaultQualityPreset.SD_480 -> options.firstOrNull { it.qualityLabel.contains("480") }
            DefaultQualityPreset.BEST -> options.firstOrNull()
        } ?: options.first()
    }

    override fun onCleared() {
        stopAudioPlayback()
        super.onCleared()
    }

    companion object {
        fun provideFactory(
            context: Context,
            userId: String?
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val appCtx = context.applicationContext
                EzeeViewModel(
                    appContext = appCtx,
                    database = EzeeDatabase.getInstance(appCtx),
                    preferencesRepository = UserPreferencesRepository(appCtx),
                    cloudSyncRepository = CloudSyncRepository(appCtx),
                    mediaResolver = MediaResolverRepository(),
                    initialUserId = userId
                )
            }
        }
    }
}
