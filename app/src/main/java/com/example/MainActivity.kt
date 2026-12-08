package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.cloud.attemptSilentGoogleSignIn
import com.example.data.cloud.launchInteractiveGoogleSignIn
import com.example.data.cloud.signOutGoogleAccount
import com.example.model.DownloadStatus
import com.example.model.UiState
import com.example.ui.screens.AccountSettingsScreen
import com.example.ui.screens.DownloadHubScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.theme.EzeeDownloaderTheme
import com.example.viewmodel.EzeeViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private enum class EzeeTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    DOWNLOAD("download_hub", R.string.nav_download, Icons.Filled.Download, Icons.Outlined.Download),
    LIBRARY("media_library", R.string.nav_library, Icons.Filled.Folder, Icons.Outlined.Folder),
    ACCOUNT("account_settings", R.string.nav_account, Icons.Filled.Person, Icons.Outlined.Person)
}

class MainActivity : ComponentActivity() {

    private val incomingSharedLink = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        extractSharedText(intent)?.let { incomingSharedLink.value = it }

        setContent {
            val sharedUrl by incomingSharedLink.asStateFlow().collectAsStateWithLifecycle()
            EzeeDownloaderRoot(
                sharedUrl = sharedUrl,
                onConsumeSharedUrl = { incomingSharedLink.value = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedText(intent)?.let { incomingSharedLink.value = it }
    }

    private fun extractSharedText(intent: Intent?): String? {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            return intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }
        }
        return null
    }
}

@Composable
private fun EzeeDownloaderRoot(
    sharedUrl: String?,
    onConsumeSharedUrl: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    var currentUser by remember { mutableStateOf<FirebaseUser?>(Firebase.auth.currentUser) }
    var isAuthLoading by remember { mutableStateOf(false) }
    var authErrorMessage by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    // Attempt silent sign-in only for already-authorized accounts; never blocks Guest Mode
    LaunchedEffect(Unit) {
        attemptSilentGoogleSignIn(
            context = context,
            credentialManager = credentialManager,
            scope = scope,
            onSignedIn = { currentUser = Firebase.auth.currentUser },
            onContinueAsGuest = { /* Guest mode works immediately */ }
        )
    }

    val sessionKey = currentUser?.uid?.takeIf { it.isNotBlank() } ?: "guest_session"

    key(sessionKey) {
        val viewModel: EzeeViewModel = viewModel(
            key = sessionKey,
            factory = EzeeViewModel.provideFactory(context, currentUser?.uid)
        )
        val preferences by viewModel.preferences.collectAsStateWithLifecycle()

        EzeeDownloaderTheme(themeMode = preferences.themeMode) {
            EzeeMainShell(
                viewModel = viewModel,
                currentUser = currentUser,
                isAuthLoading = isAuthLoading,
                authErrorMessage = authErrorMessage,
                sharedUrl = sharedUrl,
                onConsumeSharedUrl = onConsumeSharedUrl,
                onSignInWithGoogle = {
                    isAuthLoading = true
                    authErrorMessage = null
                    launchInteractiveGoogleSignIn(
                        context = context,
                        credentialManager = credentialManager,
                        scope = scope,
                        onAuthSuccess = {
                            isAuthLoading = false
                            currentUser = Firebase.auth.currentUser
                        },
                        onAuthCancelled = {
                            isAuthLoading = false
                        },
                        onAuthError = { msg ->
                            isAuthLoading = false
                            authErrorMessage = msg
                        }
                    )
                },
                onSignOut = {
                    signOutGoogleAccount(
                        credentialManager = credentialManager,
                        scope = scope,
                        onSignOutComplete = {
                            currentUser = null
                        }
                    )
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EzeeMainShell(
    viewModel: EzeeViewModel,
    currentUser: FirebaseUser?,
    isAuthLoading: Boolean,
    authErrorMessage: String?,
    sharedUrl: String?,
    onConsumeSharedUrl: () -> Unit,
    onSignInWithGoogle: () -> Unit,
    onSignOut: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var activeTab by remember { mutableStateOf(EzeeTab.DOWNLOAD) }

    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val localDownloads by viewModel.localDownloads.collectAsStateWithLifecycle()
    val localBookmarks by viewModel.localBookmarks.collectAsStateWithLifecycle()
    val cloudHistoryState by viewModel.cloudHistoryState.collectAsStateWithLifecycle()
    val cloudBookmarksState by viewModel.cloudBookmarksState.collectAsStateWithLifecycle()
    val urlInput by viewModel.urlInput.collectAsStateWithLifecycle()
    val analyzeUiState by viewModel.analyzeUiState.collectAsStateWithLifecycle()
    val whatsAppStatuses by viewModel.whatsAppStatuses.collectAsStateWithLifecycle()
    val isScanningStatuses by viewModel.isScanningStatuses.collectAsStateWithLifecycle()
    val audioPlayback by viewModel.audioPlayback.collectAsStateWithLifecycle()

    val activeDownloads = remember(localDownloads) {
        localDownloads.filter {
            it.status == DownloadStatus.QUEUED.name || it.status == DownloadStatus.DOWNLOADING.name
        }
    }
    val cloudBookmarks = (cloudBookmarksState as? UiState.Success)?.data.orEmpty()
    val cloudHistoryCount = (cloudHistoryState as? UiState.Success)?.data?.size ?: 0

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    LaunchedEffect(sharedUrl) {
        if (!sharedUrl.isNullOrBlank()) {
            activeTab = EzeeTab.DOWNLOAD
            viewModel.analyzeCurrentUrl(sharedUrl)
            onConsumeSharedUrl()
        }
    }

    // Back gesture on secondary tabs returns cleanly to Download Hub
    BackHandler(enabled = activeTab != EzeeTab.DOWNLOAD) {
        activeTab = EzeeTab.DOWNLOAD
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    actions = {
                        Surface(
                            color = if (currentUser != null) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { activeTab = EzeeTab.ACCOUNT }
                                .testTag("top_bar_account_badge")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = if (currentUser != null) Icons.Filled.CloudDone else Icons.Outlined.Person,
                                    contentDescription = if (currentUser != null) "Signed in" else "Guest mode",
                                    tint = if (currentUser != null) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = if (currentUser != null) "Synced" else "Guest",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (currentUser != null) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        EzeeTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { activeTab = tab },
                                icon = {
                                    TabIconWithBadge(
                                        tab = tab,
                                        selected = selected,
                                        activeDownloadCount = activeDownloads.size
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("nav_tab_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(MaterialTheme.colorScheme.background)
            ) {
                if (useNavigationRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        Spacer(Modifier.weight(1f))
                        EzeeTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { activeTab = tab },
                                icon = {
                                    TabIconWithBadge(
                                        tab = tab,
                                        selected = selected,
                                        activeDownloadCount = activeDownloads.size
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("rail_tab_${tab.route}")
                            )
                        }
                        Spacer(Modifier.weight(1f))
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    when (activeTab) {
                        EzeeTab.DOWNLOAD -> DownloadHubScreen(
                            urlInput = urlInput,
                            analyzeUiState = analyzeUiState,
                            activeDownloads = activeDownloads,
                            localBookmarks = localBookmarks,
                            cloudBookmarks = cloudBookmarks,
                            whatsAppStatuses = whatsAppStatuses,
                            isScanningStatuses = isScanningStatuses,
                            preferences = preferences,
                            isSignedIn = currentUser != null,
                            onUrlChange = viewModel::updateUrlInput,
                            onAnalyzeClick = viewModel::analyzeCurrentUrl,
                            onSelectFormatOption = viewModel::selectFormatOption,
                            onDownloadSelected = viewModel::downloadSelectedOption,
                            onDismissAnalyzeSheet = viewModel::clearAnalyzeSheet,
                            onCancelDownload = viewModel::cancelDownload,
                            onSaveBookmark = viewModel::saveBookmark,
                            onDeleteBookmark = viewModel::deleteBookmark,
                            onWhatsAppFolderPicked = viewModel::onWhatsAppFolderSelected,
                            onSaveWhatsAppStatus = viewModel::saveWhatsAppStatus,
                            onImportVisualMedia = viewModel::importPickedVisualMedia,
                            onOpenLibraryTab = { activeTab = EzeeTab.LIBRARY },
                            onOpenExtractorSettings = { activeTab = EzeeTab.ACCOUNT },
                            onOpenProSettings = { activeTab = EzeeTab.ACCOUNT }
                        )

                        EzeeTab.LIBRARY -> LibraryScreen(
                            localDownloads = localDownloads,
                            cloudHistoryState = cloudHistoryState,
                            audioPlayback = audioPlayback,
                            preferences = preferences,
                            isSignedIn = currentUser != null,
                            onCancelDownload = viewModel::cancelDownload,
                            onRetryDownload = viewModel::retryDownload,
                            onToggleFavorite = viewModel::toggleFavorite,
                            onDeleteLocal = viewModel::deleteDownload,
                            onDeleteCloud = viewModel::deleteCloudHistoryRecord,
                            onToggleAudioPlayback = viewModel::toggleAudioPlayback,
                            onStopAudioPlayback = viewModel::stopAudioPlayback,
                            onAnalyzeUrlAgain = { url ->
                                activeTab = EzeeTab.DOWNLOAD
                                viewModel.analyzeCurrentUrl(url)
                            },
                            onGoToDownloadHub = { activeTab = EzeeTab.DOWNLOAD },
                            onOpenProSettings = { activeTab = EzeeTab.ACCOUNT }
                        )

                        EzeeTab.ACCOUNT -> AccountSettingsScreen(
                            currentUser = currentUser,
                            isAuthLoading = isAuthLoading,
                            authErrorMessage = authErrorMessage,
                            preferences = preferences,
                            localDownloadCount = localDownloads.size,
                            cloudHistoryCount = cloudHistoryCount,
                            onSignInWithGoogle = onSignInWithGoogle,
                            onSignOut = onSignOut,
                            onSetDefaultQuality = viewModel::setDefaultQuality,
                            onSetWifiOnly = viewModel::setWifiOnly,
                            onSetThemeMode = viewModel::setThemeMode,
                            onSaveExtractorConfig = viewModel::saveExtractorConfig,
                            onSaveMonetizationConfig = viewModel::saveMonetizationConfig,
                            onToggleProPreview = viewModel::setProPreviewActive,
                            onClearCompletedLocal = viewModel::clearCompletedDownloads
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabIconWithBadge(
    tab: EzeeTab,
    selected: Boolean,
    activeDownloadCount: Int
) {
    val icon = if (selected) tab.selectedIcon else tab.unselectedIcon
    if (tab == EzeeTab.LIBRARY && activeDownloadCount > 0) {
        BadgedBox(
            badge = {
                Badge { Text(activeDownloadCount.toString()) }
            }
        ) {
            Icon(imageVector = icon, contentDescription = stringResource(tab.labelRes))
        }
    } else {
        Icon(imageVector = icon, contentDescription = stringResource(tab.labelRes))
    }
}
