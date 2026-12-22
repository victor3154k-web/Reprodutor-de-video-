package com.example

import android.Manifest
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Activity principal redesenhada em estética Samsung One UI 6/7 (Views/XML, sem Jetpack Compose).
 * Preserva todos os motores (Automático, Hardware, FFmpeg e Software),
 * abertura externa no Chrome via Content / IntentDispatcher (fallback HTTP Range 206),
 * Multi-PiP em segundo plano, gerenciador embutido e detecção binária de vídeos.
 */
class MainActivity : ComponentActivity() {

    enum class MainTab { VIDEOS, FOLDERS, FAVORITES }

    // Shell e navegação inferior
    private lateinit var mainShell: LinearLayout
    private lateinit var bottomNavBar: LinearLayout
    private lateinit var tabVideosContainer: LinearLayout
    private lateinit var tabFavoritesContainer: ScrollView
    private lateinit var fileManagerRoot: View

    private lateinit var navTabVideos: LinearLayout
    private lateinit var navPillVideos: FrameLayout
    private lateinit var navIconVideos: ImageView
    private lateinit var navLabelVideos: TextView

    private lateinit var navTabFolders: LinearLayout
    private lateinit var navPillFolders: FrameLayout
    private lateinit var navIconFolders: ImageView
    private lateinit var navLabelFolders: TextView

    private lateinit var navTabFavorites: LinearLayout
    private lateinit var navPillFavorites: FrameLayout
    private lateinit var navIconFavorites: ImageView
    private lateinit var navLabelFavorites: TextView

    // Aba Vídeos
    private lateinit var videosHeader: LinearLayout
    private lateinit var tvVideosSubtitle: TextView
    private lateinit var btnSearchToggle: ImageButton
    private lateinit var btnHistory: ImageButton
    private lateinit var btnViewModeToggle: ImageButton
    private lateinit var btnSortMenu: ImageButton
    private lateinit var btnRefreshLibrary: ImageButton
    private lateinit var btnSettings: ImageButton
    private lateinit var searchBarContainer: LinearLayout
    private lateinit var etSearchVideos: EditText
    private lateinit var btnSearchClear: ImageButton
    private lateinit var selectionBar: LinearLayout
    private lateinit var btnCancelSelection: ImageButton
    private lateinit var tvSelectionCount: TextView
    private lateinit var btnSelectionQueue: TextView
    private lateinit var btnSelectionPip: TextView
    private lateinit var btnSelectionFav: ImageButton
    private lateinit var btnSelectVideo: LinearLayout
    private lateinit var btnEmptyMultiPip: LinearLayout
    private lateinit var btnOverlayPermissionBanner: LinearLayout
    private lateinit var btnEmptyCloseAllPip: LinearLayout
    private lateinit var tvEmptyCloseAllPip: TextView
    private lateinit var btnAllFilesHintBanner: LinearLayout
    private lateinit var btnDoubleSecurity: LinearLayout
    private lateinit var ivDoubleSecurityIcon: ImageView
    private lateinit var tvDoubleSecurityLabel: TextView
    private lateinit var securityLockOverlay: View
    private lateinit var videosProgress: ProgressBar
    private lateinit var videosGridView: GridView
    private lateinit var videosEmptyState: LinearLayout
    private lateinit var tvVideosEmptyTitle: TextView
    private lateinit var tvVideosEmptyDesc: TextView
    private lateinit var btnVideosEmptyPrimary: LinearLayout
    private lateinit var tvVideosEmptyPrimary: TextView
    private lateinit var btnVideosEmptySecondary: LinearLayout

    // Aba Favoritos (separada de Histórico)
    private lateinit var btnFavSettings: ImageButton
    private lateinit var sectionFavoritesList: LinearLayout
    private lateinit var favoritesListContainer: LinearLayout
    private lateinit var favoritesEmptyState: LinearLayout
    private lateinit var btnExploreVideos: LinearLayout

    // Tela independente de Histórico
    private lateinit var historyScreenContainer: ScrollView
    private lateinit var btnHistoryBack: ImageButton
    private lateinit var btnClearHistory: TextView
    private lateinit var sectionContinueWatching: LinearLayout
    private lateinit var continueWatchingContainer: LinearLayout
    private lateinit var sectionRecentHistory: LinearLayout
    private lateinit var recentHistoryContainer: LinearLayout
    private lateinit var historyEmptyState: LinearLayout
    private lateinit var btnHistoryExploreVideos: LinearLayout

    // Player escuro One UI
    private lateinit var playerContainer: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var playerTopBar: LinearLayout
    private lateinit var playerBottomBar: LinearLayout
    private lateinit var btnPlayerBack: ImageButton
    private lateinit var tvPlayerVideoTitle: TextView
    private lateinit var tvPlayerEngineBadge: TextView
    private lateinit var btnPlayerLock: ImageButton
    private lateinit var btnPlayerUnlock: ImageButton
    private lateinit var btnPlayerLoop: ImageButton
    private lateinit var btnFloatCurrentPip: ImageButton
    private lateinit var btnPlayerMore: ImageButton
    private lateinit var btnPlayerPrev: ImageButton
    private lateinit var btnPlayerPlayPause: ImageButton
    private lateinit var btnPlayerNext: ImageButton
    private lateinit var tvPlayerPosition: TextView
    private lateinit var tvPlayerDuration: TextView
    private lateinit var playerSeekBar: SeekBar
    private lateinit var chipPlayerQueue: TextView
    private lateinit var chipPlayerSpeed: TextView
    private lateinit var chipPlayerAb: TextView
    private lateinit var chipPlayerAspect: TextView
    private lateinit var chipPlayerRotate: TextView
    private lateinit var chipPlayerSubtitles: TextView
    private lateinit var chipPlayerAudio: TextView
    private lateinit var chipPlayerPipMode: TextView
    private lateinit var chipPlayerClosePip: TextView

    // Multi-PiP fallback
    private lateinit var multiPipContainer: FrameLayout

    // Controladores e repositórios
    private lateinit var prefs: PlaybackPrefsStore
    private lateinit var libraryRepository: VideoLibraryRepository
    private lateinit var videoAdapter: VideoListAdapter
    private lateinit var fileManagerController: EmbeddedFileManagerController
    private lateinit var playerGestureController: PlayerGestureController
    private lateinit var multiPipManager: MultiPipManager
    private lateinit var localVideoServer: LocalHttpVideoServer
    private lateinit var securityStore: DoubleSecurityStore
    private lateinit var securityLockController: DoubleSecurityUiHelper.SecurityLockController

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueManager = PlaybackQueueManager()
    private val externalSubtitlesByUri = mutableMapOf<String, MutableList<ExternalSubtitleHelper.SubtitleEntry>>()
    private val activeSubtitleByUri = mutableMapOf<String, ExternalSubtitleHelper.SubtitleEntry>()
    private var metadataJob: Job? = null
    private var subtitleScanJob: Job? = null

    // Estado
    private var currentTab: MainTab = MainTab.VIDEOS
    private var allLibraryVideos: List<VideoLibraryRepository.VideoItem> = emptyList()
    private var visibleLibraryVideos: List<VideoLibraryRepository.VideoItem> = emptyList()
    private var selectedUris: MutableSet<String> = mutableSetOf()
    private var searchQuery: String = ""
    private var isHistoryOpen: Boolean = false
    private var lastKnownAllFilesAccess: Boolean = false
    private var isSessionUnlocked: Boolean = false
    private var pendingLaunchIntent: Intent? = null
    private var isPlayerOpen: Boolean = false
    private var currentVideoUri: Uri? = null
    private var currentVideoName: String = ""
    private var currentVideoMimeType: String? = null
    private var currentResizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT
    private var currentPlaybackSpeed: Float = 1.0f
    private var isLoopEnabled: Boolean = false
    private var exoPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var currentDecoderMode: AdaptivePlaybackSupport.DecoderMode = AdaptivePlaybackSupport.DecoderMode.HARDWARE_FIRST
    private var pendingExternalManagerForPip: Boolean = false
    private var pendingEmbeddedManagerForPip: Boolean = false
    private var pendingOverlayAction: (() -> Unit)? = null
    private var savedBarsLeft = 0
    private var savedBarsTop = 0
    private var savedBarsRight = 0
    private var savedBarsBottom = 0

    // Activity Result Launchers
    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
            if (uri != null) {
                inspectAndPlayUri(uri, hintMimeType = null, showDetectionToast = false)
            }
        }

    private val pickMultipleVideosLauncher =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris: List<Uri> ->
            if (uris.isNotEmpty()) {
                openMultipleInPip(
                    items = uris.map { it to null },
                    preferFfmpeg = prefs.enginePreference == PlaybackPrefsStore.EnginePreference.FFMPEG
                )
            }
        }

    private val pickSubtitleLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            handleManualSubtitlePicked(uri)
        }

    private val legacyStoragePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            refreshLibrary(force = true)
            fileManagerController.onPermissionUpdated()
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            updateOverlayBannerVisibility()
            val action = pendingOverlayAction
            pendingOverlayAction = null
            action?.invoke()
        }

    private val allFilesPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshLibrary(force = true)
            fileManagerController.onPermissionUpdated()
        }

    private val openExternalFileManagerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val targetMultiPip = pendingExternalManagerForPip
            pendingExternalManagerForPip = false
            val data = result.data ?: return@registerForActivityResult
            val uris = buildList {
                val clip = data.clipData
                if (clip != null && clip.itemCount > 0) {
                    for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { add(it) }
                } else {
                    data.data?.let { add(it) }
                }
            }
            if (uris.isEmpty()) {
                Toast.makeText(this, R.string.error_no_video_uri, Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            if ((data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                uris.forEach { uri ->
                    runCatching {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
            }
            refreshLibrary(force = true)
            if (targetMultiPip) {
                inspectAndOpenInMultiPip(uris)
            } else {
                inspectAndPlayUri(uris.first(), hintMimeType = null, showDetectionToast = true)
            }
        }

    private val backPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            when {
                ::securityLockController.isInitialized && securityLockController.isShowing() -> finish()
                isPlayerOpen -> closePlayer()
                isHistoryOpen -> closeHistoryScreen()
                selectedUris.isNotEmpty() -> clearSelection()
                searchBarContainer.visibility == View.VISIBLE -> closeSearch()
                currentTab == MainTab.FOLDERS && fileManagerController.navigateBack() -> Unit
                currentTab != MainTab.VIDEOS -> selectTab(MainTab.VIDEOS)
                else -> {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        prefs = PlaybackPrefsStore(this)
        securityStore = DoubleSecurityStore(this)
        isLoopEnabled = prefs.loopDefault
        libraryRepository = VideoLibraryRepository(this)
        localVideoServer = LocalHttpVideoServer(contentResolver, ioScope)

        bindViews()
        setupControllers()
        setupWindowInsets()
        bindListeners()
        onBackPressedDispatcher.addCallback(this, backPressedCallback)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                MultiPipOverlayService.windowCountFlow.collect {
                    updatePipCountUi(totalPipCount())
                }
            }
        }

        applySystemBarsAppearance(darkPlayer = false)
        selectTab(MainTab.VIDEOS)
        updateViewModeIcon()
        updateDoubleSecurityButtonUi()
        updateOverlayBannerVisibility()
        updatePipCountUi(totalPipCount())
        lastKnownAllFilesAccess = hasAllFilesAccess()
        refreshLibrary()

        isSessionUnlocked = savedInstanceState?.getBoolean(KEY_SESSION_UNLOCKED, false) ?: false
        if (!isSessionUnlocked && securityStore.shouldLockOnLaunch()) {
            pendingLaunchIntent = intent
            securityLockController.show()
        } else {
            isSessionUnlocked = true
            runPostUnlockLaunchFlow(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(KEY_SESSION_UNLOCKED, isSessionUnlocked)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        updateOverlayBannerVisibility()
        if (::fileManagerController.isInitialized && currentTab == MainTab.FOLDERS) {
            fileManagerController.onPermissionUpdated()
        }
        val currentAllFiles = hasAllFilesAccess()
        val permissionJustChanged = currentAllFiles != lastKnownAllFilesAccess
        lastKnownAllFilesAccess = currentAllFiles
        refreshLibrary(force = permissionJustChanged)
        if (isHistoryOpen) renderHistoryScreen()
        else if (currentTab == MainTab.FAVORITES) renderFavoritesTab()
        updatePipCountUi(totalPipCount())
    }

    override fun onPause() {
        saveCurrentPlaybackPosition()
        val keepPlayingInBackground = !isFinishing &&
            exoPlayer?.isPlaying == true &&
            mediaSession != null
        if (keepPlayingInBackground) {
            MainPlaybackService.updateTitle(this, currentVideoName)
        } else {
            exoPlayer?.pause()
        }
        multiPipManager.pauseAll()
        super.onPause()
    }

    override fun onDestroy() {
        if (::securityLockController.isInitialized) {
            securityLockController.cancelTimers()
        }
        saveCurrentPlaybackPosition()
        playerGestureController.stopTicker()
        releasePlayer()
        multiPipManager.closeAll()
        localVideoServer.stop()
        ioScope.cancel()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!isSessionUnlocked && ::securityLockController.isInitialized && securityLockController.isShowing()) {
            pendingLaunchIntent = intent
            return
        }
        handleIncomingIntent(intent)
    }

    private fun bindViews() {
        mainShell = findViewById(R.id.mainShell)
        bottomNavBar = findViewById(R.id.bottomNavBar)
        tabVideosContainer = findViewById(R.id.tabVideosContainer)
        tabFavoritesContainer = findViewById(R.id.tabFavoritesContainer)
        fileManagerRoot = findViewById(R.id.fileManagerRoot)

        navTabVideos = findViewById(R.id.navTabVideos)
        navPillVideos = findViewById(R.id.navPillVideos)
        navIconVideos = findViewById(R.id.navIconVideos)
        navLabelVideos = findViewById(R.id.navLabelVideos)

        navTabFolders = findViewById(R.id.navTabFolders)
        navPillFolders = findViewById(R.id.navPillFolders)
        navIconFolders = findViewById(R.id.navIconFolders)
        navLabelFolders = findViewById(R.id.navLabelFolders)

        navTabFavorites = findViewById(R.id.navTabFavorites)
        navPillFavorites = findViewById(R.id.navPillFavorites)
        navIconFavorites = findViewById(R.id.navIconFavorites)
        navLabelFavorites = findViewById(R.id.navLabelFavorites)

        videosHeader = findViewById(R.id.videosHeader)
        tvVideosSubtitle = findViewById(R.id.tvVideosSubtitle)
        btnSearchToggle = findViewById(R.id.btnSearchToggle)
        btnHistory = findViewById(R.id.btnHistory)
        btnViewModeToggle = findViewById(R.id.btnViewModeToggle)
        btnSortMenu = findViewById(R.id.btnSortMenu)
        btnRefreshLibrary = findViewById(R.id.btnRefreshLibrary)
        btnSettings = findViewById(R.id.btnSettings)
        searchBarContainer = findViewById(R.id.searchBarContainer)
        etSearchVideos = findViewById(R.id.etSearchVideos)
        btnSearchClear = findViewById(R.id.btnSearchClear)
        selectionBar = findViewById(R.id.selectionBar)
        btnCancelSelection = findViewById(R.id.btnCancelSelection)
        tvSelectionCount = findViewById(R.id.tvSelectionCount)
        btnSelectionQueue = findViewById(R.id.btnSelectionQueue)
        btnSelectionPip = findViewById(R.id.btnSelectionPip)
        btnSelectionFav = findViewById(R.id.btnSelectionFav)
        btnSelectVideo = findViewById(R.id.btnSelectVideo)
        btnEmptyMultiPip = findViewById(R.id.btnEmptyMultiPip)
        btnOverlayPermissionBanner = findViewById(R.id.btnOverlayPermissionBanner)
        btnEmptyCloseAllPip = findViewById(R.id.btnEmptyCloseAllPip)
        tvEmptyCloseAllPip = findViewById(R.id.tvEmptyCloseAllPip)
        btnAllFilesHintBanner = findViewById(R.id.btnAllFilesHintBanner)
        btnDoubleSecurity = findViewById(R.id.btnDoubleSecurity)
        ivDoubleSecurityIcon = findViewById(R.id.ivDoubleSecurityIcon)
        tvDoubleSecurityLabel = findViewById(R.id.tvDoubleSecurityLabel)
        securityLockOverlay = findViewById(R.id.securityLockOverlay)
        videosProgress = findViewById(R.id.videosProgress)
        videosGridView = findViewById(R.id.videosGridView)
        videosEmptyState = findViewById(R.id.videosEmptyState)
        tvVideosEmptyTitle = findViewById(R.id.tvVideosEmptyTitle)
        tvVideosEmptyDesc = findViewById(R.id.tvVideosEmptyDesc)
        btnVideosEmptyPrimary = findViewById(R.id.btnVideosEmptyPrimary)
        tvVideosEmptyPrimary = findViewById(R.id.tvVideosEmptyPrimary)
        btnVideosEmptySecondary = findViewById(R.id.btnVideosEmptySecondary)

        btnFavSettings = findViewById(R.id.btnFavSettings)
        sectionFavoritesList = findViewById(R.id.sectionFavoritesList)
        favoritesListContainer = findViewById(R.id.favoritesListContainer)
        favoritesEmptyState = findViewById(R.id.favoritesEmptyState)
        btnExploreVideos = findViewById(R.id.btnExploreVideos)

        historyScreenContainer = findViewById(R.id.historyScreenContainer)
        btnHistoryBack = findViewById(R.id.btnHistoryBack)
        btnClearHistory = findViewById(R.id.btnClearHistory)
        sectionContinueWatching = findViewById(R.id.sectionContinueWatching)
        continueWatchingContainer = findViewById(R.id.continueWatchingContainer)
        sectionRecentHistory = findViewById(R.id.sectionRecentHistory)
        recentHistoryContainer = findViewById(R.id.recentHistoryContainer)
        historyEmptyState = findViewById(R.id.historyEmptyState)
        btnHistoryExploreVideos = findViewById(R.id.btnHistoryExploreVideos)

        playerContainer = findViewById(R.id.playerContainer)
        playerView = findViewById(R.id.playerView)
        playerTopBar = findViewById(R.id.playerTopBar)
        playerBottomBar = findViewById(R.id.playerBottomBar)
        btnPlayerBack = findViewById(R.id.btnPlayerBack)
        tvPlayerVideoTitle = findViewById(R.id.tvPlayerVideoTitle)
        tvPlayerEngineBadge = findViewById(R.id.tvPlayerEngineBadge)
        btnPlayerLock = findViewById(R.id.btnPlayerLock)
        btnPlayerUnlock = findViewById(R.id.btnPlayerUnlock)
        btnPlayerLoop = findViewById(R.id.btnPlayerLoop)
        btnFloatCurrentPip = findViewById(R.id.btnFloatCurrentPip)
        btnPlayerMore = findViewById(R.id.btnPlayerMore)
        btnPlayerPrev = findViewById(R.id.btnPlayerPrev)
        btnPlayerPlayPause = findViewById(R.id.btnPlayerPlayPause)
        btnPlayerNext = findViewById(R.id.btnPlayerNext)
        tvPlayerPosition = findViewById(R.id.tvPlayerPosition)
        tvPlayerDuration = findViewById(R.id.tvPlayerDuration)
        playerSeekBar = findViewById(R.id.playerSeekBar)
        chipPlayerQueue = findViewById(R.id.chipPlayerQueue)
        chipPlayerSpeed = findViewById(R.id.chipPlayerSpeed)
        chipPlayerAb = findViewById(R.id.chipPlayerAb)
        chipPlayerAspect = findViewById(R.id.chipPlayerAspect)
        chipPlayerRotate = findViewById(R.id.chipPlayerRotate)
        chipPlayerSubtitles = findViewById(R.id.chipPlayerSubtitles)
        chipPlayerAudio = findViewById(R.id.chipPlayerAudio)
        chipPlayerPipMode = findViewById(R.id.chipPlayerPipMode)
        chipPlayerClosePip = findViewById(R.id.chipPlayerClosePip)

        multiPipContainer = findViewById(R.id.multiPipContainer)
    }

    private fun setupControllers() {
        securityLockController = DoubleSecurityUiHelper.SecurityLockController(
            activity = this,
            store = securityStore,
            overlayRoot = securityLockOverlay,
            mainShell = mainShell,
            onUnlocked = {
                isSessionUnlocked = true
                val pending = pendingLaunchIntent
                pendingLaunchIntent = null
                runPostUnlockLaunchFlow(pending)
            }
        )

        multiPipManager = MultiPipManager(
            context = this,
            container = multiPipContainer,
            onWindowCountChanged = { updatePipCountUi(totalPipCount()) },
            onOpenInPlayer = { uri, mime, pos ->
                playVideo(uri, displayNameFromUri(uri), mime, startPositionMs = pos)
            }
        )

        videoAdapter = VideoListAdapter(
            context = this,
            repository = libraryRepository,
            prefs = prefs,
            scope = ioScope,
            onClick = { item ->
                if (selectedUris.isNotEmpty()) {
                    toggleSelection(item.uri.toString())
                } else {
                    val resumePos = prefs.getSavedPosition(item.uri.toString())
                    playVideo(item.uri, item.displayName, item.mimeType, startPositionMs = resumePos)
                }
            },
            onLongClick = { item -> toggleSelection(item.uri.toString()) },
            onToggleFavorite = { item ->
                prefs.toggleFavorite(item.uri.toString())
                videoAdapter.notifyDataSetChanged()
                if (currentTab == MainTab.FAVORITES) renderFavoritesTab()
            },
            onMoreClick = { item ->
                openVideoOptions(item.uri, item.displayName, item.mimeType)
            }
        )
        videosGridView.adapter = videoAdapter

        fileManagerController = EmbeddedFileManagerController(
            context = this,
            rootView = fileManagerRoot,
            scope = ioScope,
            onRequestAllFilesPermission = { requestAllFilesAccess() },
            onRequestOpenExternal = { openExternalFileManager(forMultiPip = pendingEmbeddedManagerForPip) },
            onOpenVideo = { uri, detectedMime, name ->
                if (pendingEmbeddedManagerForPip) {
                    pendingEmbeddedManagerForPip = false
                    openMultipleInPip(
                        items = listOf(uri to detectedMime),
                        preferFfmpeg = prefs.enginePreference == PlaybackPrefsStore.EnginePreference.FFMPEG
                    )
                } else {
                    val resumePos = prefs.getSavedPosition(uri.toString())
                    playVideo(uri, name, detectedMime, startPositionMs = resumePos)
                }
            },
            onOpenVideoInPip = { uri, detectedMime, _ ->
                openMultipleInPip(
                    items = listOf(uri to detectedMime),
                    preferFfmpeg = prefs.enginePreference == PlaybackPrefsStore.EnginePreference.FFMPEG
                )
            },
            onVisibilityChanged = { },
            onOpenFolderQueue = { items, startIndex ->
                val target = items.getOrNull(startIndex)
                val resumePos = if (target != null) prefs.getSavedPosition(target.uri.toString()) else 0L
                playQueue(items, startIndex = startIndex, startPositionMs = resumePos)
            }
        )
        fileManagerController.setEmbeddedTabMode(true)

        playerGestureController = PlayerGestureController(
            activity = this,
            gestureSurface = findViewById(R.id.playerGestureSurface),
            controlsOverlay = findViewById(R.id.playerControlsOverlay),
            btnUnlock = btnPlayerUnlock,
            btnLock = btnPlayerLock,
            btnPlayPause = btnPlayerPlayPause,
            seekBar = playerSeekBar,
            tvPosition = tvPlayerPosition,
            tvDuration = tvPlayerDuration,
            doubleTapLeft = findViewById(R.id.playerDoubleTapLeft),
            doubleTapRight = findViewById(R.id.playerDoubleTapRight),
            tvDoubleTapLeft = findViewById(R.id.tvDoubleTapLeft),
            tvDoubleTapRight = findViewById(R.id.tvDoubleTapRight),
            gestureHud = findViewById(R.id.playerGestureHud),
            ivHudIcon = findViewById(R.id.ivGestureHudIcon),
            tvHudText = findViewById(R.id.tvGestureHudText),
            pbHud = findViewById(R.id.pbGestureHud),
            getPlayer = { exoPlayer },
            onAbStateChanged = { pointA, pointB -> updateAbChipUi(pointA, pointB) }
        )
    }

    private fun setupWindowInsets() {
        val baseNavBottom = bottomNavBar.paddingBottom
        val basePlayerTop = playerTopBar.paddingTop
        val basePlayerBottom = playerBottomBar.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootContainer)) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            savedBarsLeft = bars.left
            savedBarsTop = bars.top
            savedBarsRight = bars.right
            savedBarsBottom = bars.bottom

            mainShell.updatePadding(left = bars.left, top = bars.top, right = bars.right)
            bottomNavBar.updatePadding(bottom = baseNavBottom + bars.bottom)
            playerTopBar.updatePadding(left = bars.left, top = basePlayerTop + bars.top, right = bars.right)
            playerBottomBar.updatePadding(left = bars.left, right = bars.right, bottom = basePlayerBottom + bars.bottom)
            multiPipManager.updateSafeInsets(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun bindListeners() {
        navTabVideos.setOnClickListener { selectTab(MainTab.VIDEOS) }
        navTabFolders.setOnClickListener { selectTab(MainTab.FOLDERS) }
        navTabFavorites.setOnClickListener { selectTab(MainTab.FAVORITES) }

        btnSearchToggle.setOnClickListener {
            searchBarContainer.visibility = View.VISIBLE
            etSearchVideos.requestFocus()
        }
        btnSearchClear.setOnClickListener { closeSearch() }
        etSearchVideos.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty()
                renderLibrary()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        btnViewModeToggle.setOnClickListener {
            prefs.isGridView = !prefs.isGridView
            updateViewModeIcon()
            renderLibrary()
        }

        btnSortMenu.setOnClickListener {
            PlayerSheetsHelper.showSortSheet(this, prefs.sortOrder) { order ->
                prefs.sortOrder = order
                renderLibrary()
            }
        }

        btnHistory.setOnClickListener { openHistoryScreen() }
        btnHistoryBack.setOnClickListener { closeHistoryScreen() }
        btnRefreshLibrary.setOnClickListener { refreshLibrary(force = true) }
        btnSettings.setOnClickListener { openSettingsSheet() }
        btnFavSettings.setOnClickListener { openSettingsSheet() }
        btnExploreVideos.setOnClickListener { selectTab(MainTab.VIDEOS) }
        btnHistoryExploreVideos.setOnClickListener {
            closeHistoryScreen()
            selectTab(MainTab.VIDEOS)
        }
        btnClearHistory.setOnClickListener {
            prefs.clearHistory()
            Toast.makeText(this, R.string.history_cleared_toast, Toast.LENGTH_SHORT).show()
            renderHistoryScreen()
        }

        btnCancelSelection.setOnClickListener { clearSelection() }
        btnSelectionQueue.setOnClickListener {
            val selectedItems = visibleLibraryVideos.filter { selectedUris.contains(it.uri.toString()) }
            clearSelection()
            if (selectedItems.isNotEmpty()) {
                val queueItems = selectedItems.map {
                    PlaybackQueueManager.QueueItem(it.uri, it.displayName, it.mimeType, it.folderName)
                }
                val resumePos = prefs.getSavedPosition(queueItems.first().uri.toString())
                playQueue(queueItems, startIndex = 0, startPositionMs = resumePos)
            }
        }
        btnSelectionPip.setOnClickListener {
            val selectedItems = visibleLibraryVideos.filter { selectedUris.contains(it.uri.toString()) }
            clearSelection()
            if (selectedItems.isNotEmpty()) {
                openMultipleInPip(
                    items = selectedItems.map { it.uri to it.mimeType },
                    preferFfmpeg = prefs.enginePreference == PlaybackPrefsStore.EnginePreference.FFMPEG
                )
            }
        }
        btnSelectionFav.setOnClickListener {
            selectedUris.forEach { prefs.setFavorite(it, true) }
            clearSelection()
            if (currentTab == MainTab.FAVORITES) renderFavoritesTab()
        }

        btnSelectVideo.setOnClickListener { showSourceChooser(isMultiPip = false) }
        btnEmptyMultiPip.setOnClickListener { showSourceChooser(isMultiPip = true) }
        btnOverlayPermissionBanner.setOnClickListener { openOverlayPermissionSettings() }
        btnAllFilesHintBanner.setOnClickListener { requestAllFilesAccess() }
        btnDoubleSecurity.setOnClickListener { openDoubleSecuritySheet() }
        btnEmptyCloseAllPip.setOnClickListener { closeAllPipWindows() }

        btnVideosEmptyPrimary.setOnClickListener {
            if (!hasAllFilesAccess()) {
                requestAllFilesAccess()
            } else {
                showSourceChooser(isMultiPip = false)
            }
        }
        btnVideosEmptySecondary.setOnClickListener { showSourceChooser(isMultiPip = false) }

        // Controles do player
        btnPlayerBack.setOnClickListener { closePlayer() }
        tvPlayerEngineBadge.setOnClickListener { openPlaybackInfoSheet() }
        btnPlayerPlayPause.setOnClickListener {
            val player = exoPlayer ?: return@setOnClickListener
            if (player.isPlaying) player.pause() else player.play()
            playerGestureController.scheduleAutoHide()
        }
        btnPlayerPrev.setOnClickListener { stepPlaylist(-1) }
        btnPlayerNext.setOnClickListener { stepPlaylist(1) }
        btnPlayerLoop.setOnClickListener { toggleLoop() }
        btnFloatCurrentPip.setOnClickListener { floatCurrentVideoToPip() }
        btnPlayerMore.setOnClickListener { openPlayerMoreSheet() }

        chipPlayerQueue.setOnClickListener { openQueueSheet() }
        chipPlayerSpeed.setOnClickListener { openSpeedSheet() }
        chipPlayerAb.setOnClickListener {
            val msg = playerGestureController.cycleAbRepeat()
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            playerGestureController.scheduleAutoHide()
        }
        chipPlayerAspect.setOnClickListener { openAspectSheet() }
        chipPlayerRotate.setOnClickListener { openRotationSheet() }
        chipPlayerSubtitles.setOnClickListener { openSubtitlesSheet() }
        chipPlayerAudio.setOnClickListener {
            PlayerSheetsHelper.showTrackSelectionSheet(this, exoPlayer, C.TRACK_TYPE_AUDIO)
        }
        chipPlayerPipMode.setOnClickListener { openPipModeSheet() }
        chipPlayerClosePip.setOnClickListener { closeAllPipWindows() }
    }

    private fun selectTab(tab: MainTab) {
        isHistoryOpen = false
        historyScreenContainer.visibility = View.GONE
        currentTab = tab
        tabVideosContainer.visibility = if (tab == MainTab.VIDEOS) View.VISIBLE else View.GONE
        tabFavoritesContainer.visibility = if (tab == MainTab.FAVORITES) View.VISIBLE else View.GONE
        if (tab == MainTab.FOLDERS) {
            fileManagerController.setEmbeddedTabMode(true)
            fileManagerController.open()
        } else {
            fileManagerRoot.visibility = View.GONE
        }
        if (tab == MainTab.FAVORITES) renderFavoritesTab()

        updateNavItem(navPillVideos, navIconVideos, navLabelVideos, tab == MainTab.VIDEOS)
        updateNavItem(navPillFolders, navIconFolders, navLabelFolders, tab == MainTab.FOLDERS)
        updateNavItem(
            navPillFavorites,
            navIconFavorites,
            navLabelFavorites,
            tab == MainTab.FAVORITES,
            filledIcon = R.drawable.ic_star_filled,
            outlineIcon = R.drawable.ic_star_outline
        )
    }

    private fun openHistoryScreen() {
        isHistoryOpen = true
        tabVideosContainer.visibility = View.GONE
        tabFavoritesContainer.visibility = View.GONE
        fileManagerRoot.visibility = View.GONE
        historyScreenContainer.visibility = View.VISIBLE
        renderHistoryScreen()
    }

    private fun closeHistoryScreen() {
        isHistoryOpen = false
        historyScreenContainer.visibility = View.GONE
        selectTab(currentTab)
    }

    private fun updateNavItem(
        pill: FrameLayout,
        icon: ImageView,
        label: TextView,
        active: Boolean,
        filledIcon: Int? = null,
        outlineIcon: Int? = null
    ) {
        pill.setBackgroundResource(if (active) R.drawable.bg_nav_active_pill else 0)
        val color = ContextCompat.getColor(
            this,
            if (active) R.color.accent_primary else R.color.text_secondary
        )
        if (filledIcon != null && outlineIcon != null) {
            icon.setImageResource(if (active) filledIcon else outlineIcon)
        }
        icon.setColorFilter(color)
        label.setTextColor(color)
        label.setTypeface(label.typeface, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
    }

    private fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun refreshLibrary(force: Boolean = false) {
        videosProgress.visibility = View.VISIBLE
        val hasAccess = hasAllFilesAccess()
        lastKnownAllFilesAccess = hasAccess
        ioScope.launch {
            val loaded = libraryRepository.loadVideos(
                hasAllFilesAccess = hasAccess,
                force = force,
                onPreliminaryResults = { quickList ->
                    ioScope.launch(Dispatchers.Main) {
                        allLibraryVideos = quickList
                        renderLibrary()
                    }
                }
            )
            withContext(Dispatchers.Main) {
                videosProgress.visibility = View.GONE
                allLibraryVideos = loaded
                renderLibrary()
                if (currentTab == MainTab.FAVORITES) renderFavoritesTab()
            }
            // Completa duração/resolução de vídeos detectados por assinatura binária em background
            metadataJob?.cancel()
            metadataJob = ioScope.launch {
                val updates = libraryRepository.enrichMissingMetadata(loaded)
                if (updates.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        allLibraryVideos = allLibraryVideos.map { item ->
                            val meta = updates[item.uri.toString()] ?: return@map item
                            item.copy(
                                durationMs = if (meta.durationMs > 0L) meta.durationMs else item.durationMs,
                                width = if (meta.width > 0) meta.width else item.width,
                                height = if (meta.height > 0) meta.height else item.height
                            )
                        }
                        renderLibrary()
                    }
                }
            }
        }
    }

    private fun renderLibrary() {
        val filtered = if (searchQuery.isBlank()) {
            allLibraryVideos
        } else {
            val q = searchQuery.trim().lowercase(Locale.ROOT)
            allLibraryVideos.filter {
                it.displayName.lowercase(Locale.ROOT).contains(q) ||
                    it.folderName.lowercase(Locale.ROOT).contains(q) ||
                    it.detectedFormatLabel?.lowercase(Locale.ROOT)?.contains(q) == true ||
                    (q == "bin" && it.isDisguisedBinary)
            }
        }
        visibleLibraryVideos = VideoLibraryRepository.sortVideos(filtered, prefs.sortOrder)

        val count = allLibraryVideos.size
        btnAllFilesHintBanner.visibility = if (!hasAllFilesAccess() && count > 0) View.VISIBLE else View.GONE
        tvVideosSubtitle.text = if (count == 1) {
            getString(R.string.videos_count_format, 1)
        } else {
            getString(R.string.videos_count_plural, count)
        }

        videosGridView.numColumns = if (prefs.isGridView) 2 else 1
        videoAdapter.submit(visibleLibraryVideos, prefs.isGridView, selectedUris)

        if (visibleLibraryVideos.isEmpty()) {
            videosGridView.visibility = View.GONE
            videosEmptyState.visibility = View.VISIBLE
            when {
                searchQuery.isNotBlank() -> {
                    tvVideosEmptyTitle.setText(R.string.library_no_results_title)
                    tvVideosEmptyDesc.setText(R.string.library_no_results_desc)
                    tvVideosEmptyPrimary.setText(R.string.action_open_file)
                    btnVideosEmptySecondary.visibility = View.GONE
                }
                !hasAllFilesAccess() -> {
                    tvVideosEmptyTitle.setText(R.string.library_permission_title)
                    tvVideosEmptyDesc.setText(R.string.library_permission_desc)
                    tvVideosEmptyPrimary.setText(R.string.library_permission_cta)
                    btnVideosEmptySecondary.visibility = View.VISIBLE
                }
                else -> {
                    tvVideosEmptyTitle.setText(R.string.empty_title)
                    tvVideosEmptyDesc.setText(R.string.empty_subtitle)
                    tvVideosEmptyPrimary.setText(R.string.action_open_file)
                    btnVideosEmptySecondary.visibility = View.GONE
                }
            }
        } else {
            videosEmptyState.visibility = View.GONE
            videosGridView.visibility = View.VISIBLE
        }
    }

    private fun renderFavoritesTab() {
        val favUris = prefs.getFavorites()
        val favItems = allLibraryVideos.filter { favUris.contains(it.uri.toString()) }
        val inflater = LayoutInflater.from(this)

        favoritesListContainer.removeAllViews()
        if (favItems.isNotEmpty()) {
            sectionFavoritesList.visibility = View.VISIBLE
            favItems.forEach { item ->
                favoritesListContainer.addView(
                    buildSimpleVideoRow(
                        inflater = inflater,
                        parent = favoritesListContainer,
                        uri = item.uri,
                        name = item.displayName,
                        mime = item.mimeType,
                        durationMs = item.durationMs,
                        sizeBytes = item.sizeBytes,
                        isFav = true,
                        resumeMs = prefs.getSavedPosition(item.uri.toString())
                    )
                )
            }
            favoritesEmptyState.visibility = View.GONE
        } else {
            sectionFavoritesList.visibility = View.GONE
            favoritesEmptyState.visibility = View.VISIBLE
        }
    }

    private fun renderHistoryScreen() {
        val history = prefs.getHistory()
        val continueItems = prefs.getContinueWatchingItems(limit = 10)
        val inflater = LayoutInflater.from(this)

        // Continuar assistindo (valida existência das URIs em background para evitar falhas)
        continueWatchingContainer.removeAllViews()
        if (continueItems.isNotEmpty()) {
            sectionContinueWatching.visibility = View.VISIBLE
            continueItems.forEach { entry ->
                val card = inflater.inflate(R.layout.item_continue_card, continueWatchingContainer, false)
                val ivThumb = card.findViewById<ImageView>(R.id.ivContinueThumb)
                val ivPlace = card.findViewById<ImageView>(R.id.ivContinuePlaceholder)
                val tvTime = card.findViewById<TextView>(R.id.tvContinueTime)
                val pb = card.findViewById<ProgressBar>(R.id.pbContinueProgress)
                val tvTitle = card.findViewById<TextView>(R.id.tvContinueTitle)
                val tvSub = card.findViewById<TextView>(R.id.tvContinueSubtitle)
                val btnRestart = card.findViewById<ImageButton>(R.id.btnContinueRestart)
                val uri = Uri.parse(entry.uriString)
                val pct = PlaybackPrefsStore.computeProgressPercent(entry.lastPositionMs, entry.durationMs)
                tvTitle.text = entry.displayName
                tvTime.text = VideoLibraryRepository.formatDuration(entry.durationMs)
                tvSub.text = if (entry.durationMs > 0L) {
                    getString(
                        R.string.continue_progress_format,
                        VideoLibraryRepository.formatDuration(entry.lastPositionMs),
                        pct
                    )
                } else {
                    getString(R.string.resume_badge_format, VideoLibraryRepository.formatDuration(entry.lastPositionMs))
                }
                pb.progress = pct.coerceIn(0, 100)

                ioScope.launch {
                    val accessible = libraryRepository.isUriAccessible(uri)
                    if (!accessible) {
                        withContext(Dispatchers.Main) {
                            card.alpha = 0.55f
                            tvSub.setText(R.string.continue_unavailable)
                            btnRestart.isEnabled = false
                            card.setOnClickListener {
                                Toast.makeText(this@MainActivity, R.string.continue_unavailable, Toast.LENGTH_SHORT).show()
                            }
                        }
                        return@launch
                    }
                    val bmp = libraryRepository.loadThumbnail(uri, 320, 180, hintDurationMs = entry.durationMs)
                    if (bmp != null) {
                        withContext(Dispatchers.Main) {
                            ivThumb.setImageBitmap(bmp)
                            ivPlace.visibility = View.GONE
                        }
                    }
                }
                card.setOnClickListener {
                    playVideo(uri, entry.displayName, entry.mimeType, startPositionMs = entry.lastPositionMs)
                }
                btnRestart.setOnClickListener {
                    prefs.resetPosition(entry.uriString)
                    Toast.makeText(this, R.string.continue_restart_toast, Toast.LENGTH_SHORT).show()
                    playVideo(uri, entry.displayName, entry.mimeType, startPositionMs = 0L)
                }
                continueWatchingContainer.addView(card)
            }
        } else {
            sectionContinueWatching.visibility = View.GONE
        }

        // Histórico recente
        recentHistoryContainer.removeAllViews()
        if (history.isNotEmpty()) {
            sectionRecentHistory.visibility = View.VISIBLE
            history.take(20).forEach { entry ->
                val uri = Uri.parse(entry.uriString)
                recentHistoryContainer.addView(
                    buildSimpleVideoRow(
                        inflater = inflater,
                        parent = recentHistoryContainer,
                        uri = uri,
                        name = entry.displayName,
                        mime = entry.mimeType,
                        durationMs = entry.durationMs,
                        sizeBytes = entry.sizeBytes,
                        isFav = prefs.isFavorite(entry.uriString),
                        resumeMs = prefs.getSavedPosition(entry.uriString)
                    )
                )
            }
        } else {
            sectionRecentHistory.visibility = View.GONE
        }

        val anyContent = continueItems.isNotEmpty() || history.isNotEmpty()
        btnClearHistory.visibility = if (anyContent) View.VISIBLE else View.GONE
        historyEmptyState.visibility = if (anyContent) View.GONE else View.VISIBLE
    }

    private fun buildSimpleVideoRow(
        inflater: LayoutInflater,
        parent: LinearLayout,
        uri: Uri,
        name: String,
        mime: String?,
        durationMs: Long,
        sizeBytes: Long,
        isFav: Boolean,
        resumeMs: Long = 0L
    ): View {
        val row = inflater.inflate(R.layout.item_video_list, parent, false)
        val ivThumb = row.findViewById<ImageView>(R.id.ivVideoThumb)
        val ivPlace = row.findViewById<ImageView>(R.id.ivVideoThumbPlaceholder)
        val tvTitle = row.findViewById<TextView>(R.id.tvVideoTitle)
        val tvMeta = row.findViewById<TextView>(R.id.tvVideoMeta)
        val tvDur = row.findViewById<TextView>(R.id.tvVideoDuration)
        val tvResume = row.findViewById<TextView>(R.id.tvVideoResume)
        val btnFav = row.findViewById<ImageButton>(R.id.btnVideoFavorite)
        val btnMore = row.findViewById<ImageButton>(R.id.btnVideoMore)

        tvTitle.text = name
        tvMeta.text = VideoLibraryRepository.formatBytes(sizeBytes).ifBlank { getString(R.string.nav_videos) }
        tvDur.text = VideoLibraryRepository.formatDuration(durationMs)
        if (resumeMs > 0L) {
            tvResume.text = getString(R.string.resume_badge_format, VideoLibraryRepository.formatDuration(resumeMs))
            tvResume.visibility = View.VISIBLE
        }
        btnFav.setImageResource(if (isFav) R.drawable.ic_star_filled else R.drawable.ic_star_outline)
        btnFav.setColorFilter(ContextCompat.getColor(this, if (isFav) R.color.accent_primary else R.color.text_secondary))
        btnFav.setOnClickListener {
            prefs.toggleFavorite(uri.toString())
            if (isHistoryOpen) renderHistoryScreen()
            else renderFavoritesTab()
            videoAdapter.notifyDataSetChanged()
        }
        btnMore.setOnClickListener {
            openVideoOptions(uri, name, mime)
        }
        ioScope.launch {
            val bmp = libraryRepository.loadThumbnail(uri, 280, 158, hintDurationMs = durationMs)
            if (bmp != null) {
                withContext(Dispatchers.Main) {
                    ivThumb.setImageBitmap(bmp)
                    ivPlace.visibility = View.GONE
                }
            }
        }
        row.setOnClickListener {
            playVideo(uri, name, mime, startPositionMs = if (resumeMs > 0L) resumeMs else 0L)
        }
        val lp = (row.layoutParams as LinearLayout.LayoutParams).apply {
            bottomMargin = (8 * resources.displayMetrics.density).toInt()
        }
        row.layoutParams = lp
        return row
    }

    private fun openVideoOptions(uri: Uri, displayName: String, mimeType: String?) {
        val key = uri.toString()
        val isFav = prefs.isFavorite(key)
        val savedPos = prefs.getSavedPosition(key)
        PlayerSheetsHelper.showVideoOptionsSheet(
            activity = this,
            displayName = displayName,
            isFavorite = isFav,
            hasSavedProgress = savedPos > 0L,
            onPlay = { playVideo(uri, displayName, mimeType, startPositionMs = savedPos) },
            onOpenInPip = {
                openMultipleInPip(
                    items = listOf(uri to mimeType),
                    preferFfmpeg = prefs.enginePreference == PlaybackPrefsStore.EnginePreference.FFMPEG
                )
            },
            onToggleFavorite = {
                prefs.toggleFavorite(key)
                videoAdapter.notifyDataSetChanged()
                if (isHistoryOpen) renderHistoryScreen()
                else if (currentTab == MainTab.FAVORITES) renderFavoritesTab()
            },
            onRestart = if (savedPos > 0L) {
                {
                    prefs.resetPosition(key)
                    Toast.makeText(this, R.string.continue_restart_toast, Toast.LENGTH_SHORT).show()
                    playVideo(uri, displayName, mimeType, startPositionMs = 0L)
                }
            } else null,
            onOpenInChrome = { openInChromeExternally(uri, mimeType) }
        )
    }

    private fun toggleSelection(uriKey: String) {
        if (selectedUris.contains(uriKey)) selectedUris.remove(uriKey) else selectedUris.add(uriKey)
        updateSelectionUi()
        videoAdapter.submit(visibleLibraryVideos, prefs.isGridView, selectedUris)
    }

    private fun clearSelection() {
        selectedUris.clear()
        updateSelectionUi()
        videoAdapter.submit(visibleLibraryVideos, prefs.isGridView, selectedUris)
    }

    private fun updateSelectionUi() {
        val count = selectedUris.size
        selectionBar.visibility = if (count > 0) View.VISIBLE else View.GONE
        tvSelectionCount.text = if (count == 1) {
            getString(R.string.selected_one)
        } else {
            getString(R.string.selected_count_format, count)
        }
    }

    private fun closeSearch() {
        etSearchVideos.setText("")
        searchQuery = ""
        searchBarContainer.visibility = View.GONE
        renderLibrary()
    }

    private fun updateViewModeIcon() {
        btnViewModeToggle.setImageResource(
            if (prefs.isGridView) R.drawable.ic_list_view else R.drawable.ic_grid_view
        )
    }

    private fun openSettingsSheet() {
        val hasNotif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val securityActive = securityStore.shouldLockOnLaunch()
        val securitySubtitle = when {
            securityActive -> getString(R.string.security_status_active_format, securityStore.activeSteps().size)
            securityStore.activeSteps().isNotEmpty() -> getString(R.string.security_status_ready_off)
            else -> getString(R.string.security_settings_desc_off)
        }
        PlayerSheetsHelper.showSettingsSheet(
            activity = this,
            prefs = prefs,
            hasStorageAccess = hasAllFilesAccess(),
            hasOverlayAccess = MultiPipOverlayService.canDrawOverlays(this),
            hasNotifAccess = hasNotif,
            pipCount = totalPipCount(),
            doubleSecurityActive = securityActive,
            doubleSecuritySubtitle = securitySubtitle,
            onEngineChanged = { engine ->
                prefs.enginePreference = engine
                updatePlayerEngineBadge()
                Toast.makeText(this, PlayerSheetsHelper.engineShortLabel(this, engine), Toast.LENGTH_SHORT).show()
            },
            onRequestStorage = { requestAllFilesAccess() },
            onRequestOverlay = { openOverlayPermissionSettings() },
            onRequestNotifications = { requestNotificationPermissionIfNeeded() },
            onOpenHistory = { openHistoryScreen() },
            onOpenDoubleSecurity = { openDoubleSecuritySheet() }
        )
    }

    private fun openDoubleSecuritySheet() {
        DoubleSecurityUiHelper.showSetupSheet(
            activity = this,
            store = securityStore,
            onStateChanged = {
                updateDoubleSecurityButtonUi()
                if (securityStore.shouldLockOnLaunch()) {
                    // Mantém a sessão atual aberta (bloqueio vale apenas na próxima abertura do app).
                    isSessionUnlocked = true
                }
            }
        )
    }

    private fun updateDoubleSecurityButtonUi() {
        val active = securityStore.shouldLockOnLaunch()
        if (active) {
            btnDoubleSecurity.setBackgroundResource(R.drawable.bg_control_pill_active)
            ivDoubleSecurityIcon.setColorFilter(ContextCompat.getColor(this, R.color.accent_primary))
            tvDoubleSecurityLabel.setTextColor(ContextCompat.getColor(this, R.color.accent_primary))
        } else {
            btnDoubleSecurity.setBackgroundResource(R.drawable.bg_floating_pill)
            ivDoubleSecurityIcon.setColorFilter(ContextCompat.getColor(this, R.color.text_primary))
            tvDoubleSecurityLabel.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun runPostUnlockLaunchFlow(launchIntent: Intent?) {
        val incomingAction = launchIntent?.action
        handleIncomingIntent(launchIntent)
        if (incomingAction == Intent.ACTION_MAIN) {
            restoreSavedQueueWithoutAutoplay()
            maybePromptOverlayOnFirstLaunch()
        }
    }

    private fun showSourceChooser(isMultiPip: Boolean) {
        PlayerSheetsHelper.showSourceChooser(
            activity = this,
            isMultiPip = isMultiPip,
            onGallery = { if (isMultiPip) openMultiPipPicker() else openVideoPicker() },
            onEmbedded = {
                pendingEmbeddedManagerForPip = isMultiPip
                selectTab(MainTab.FOLDERS)
            },
            onExternal = { openExternalFileManager(forMultiPip = isMultiPip) }
        )
    }

    private fun openVideoPicker() {
        try {
            pickVideoLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "Photo Picker indisponível", e)
            Toast.makeText(this, R.string.error_picker_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun openMultiPipPicker() {
        try {
            pickMultipleVideosLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "Seletor múltiplo indisponível", e)
            Toast.makeText(this, R.string.error_picker_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            try {
                allFilesPermissionLauncher.launch(appIntent)
            } catch (_: ActivityNotFoundException) {
                runCatching {
                    allFilesPermissionLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }.onFailure {
                    Toast.makeText(this, R.string.error_external_manager_unavailable, Toast.LENGTH_LONG).show()
                }
            }
        } else {
            legacyStoragePermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun openExternalFileManager(forMultiPip: Boolean) {
        pendingExternalManagerForPip = forMultiPip
        val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (forMultiPip) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        val chooser = Intent.createChooser(getContentIntent, getString(R.string.chooser_external_manager))
        try {
            openExternalFileManagerLauncher.launch(chooser)
        } catch (_: ActivityNotFoundException) {
            val openDocIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                if (forMultiPip) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            runCatching {
                openExternalFileManagerLauncher.launch(openDocIntent)
            }.onFailure {
                pendingExternalManagerForPip = false
                Toast.makeText(this, R.string.error_external_manager_unavailable, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun restoreSavedQueueWithoutAutoplay() {
        val (savedItems, savedIdx) = prefs.loadQueue()
        if (savedItems.isEmpty()) return
        queueManager.replace(savedItems, savedIdx)
        updateQueueChipUi()
        ioScope.launch {
            val accessibleSet = savedItems
                .filter { libraryRepository.isUriAccessible(it.uri) }
                .map { it.uri.toString() }
                .toSet()
            withContext(Dispatchers.Main) {
                val (accessible, skipped) = queueManager.filterAccessible {
                    accessibleSet.contains(it.uri.toString())
                }
                if (accessible.isEmpty()) {
                    prefs.clearSavedQueue()
                    updateQueueChipUi()
                    Toast.makeText(this@MainActivity, R.string.queue_all_inaccessible, Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                prefs.saveQueue(accessible, queueManager.currentIndex)
                updateQueueChipUi()
                if (skipped.isNotEmpty()) {
                    val msg = if (skipped.size == 1) {
                        getString(R.string.queue_skipped_inaccessible_format, 1)
                    } else {
                        getString(R.string.queue_skipped_inaccessible_plural, skipped.size)
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.queue_restored_toast, accessible.size),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun playQueue(
        items: List<PlaybackQueueManager.QueueItem>,
        startIndex: Int = 0,
        startPositionMs: Long = 0L,
        engineOverride: PlaybackPrefsStore.EnginePreference? = null
    ) {
        if (items.isEmpty()) return
        val targetUri = items.getOrNull(startIndex)?.uri
        ioScope.launch {
            val accessible = items.filter { libraryRepository.isUriAccessible(it.uri) }
            val skippedCount = items.size - accessible.size
            withContext(Dispatchers.Main) {
                if (accessible.isEmpty()) {
                    Toast.makeText(this@MainActivity, R.string.queue_all_inaccessible, Toast.LENGTH_LONG).show()
                    return@withContext
                }
                if (skippedCount > 0) {
                    val msg = if (skippedCount == 1) {
                        getString(R.string.queue_skipped_inaccessible_format, 1)
                    } else {
                        getString(R.string.queue_skipped_inaccessible_plural, skippedCount)
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                }
                val resolvedIdx = targetUri?.let { uri -> accessible.indexOfFirst { it.uri == uri } }
                    ?.takeIf { it >= 0 } ?: startIndex.coerceIn(0, accessible.lastIndex)
                val adjustedStartPos = if (accessible[resolvedIdx].uri == targetUri) startPositionMs else 0L
                startQueueInternal(accessible, resolvedIdx, adjustedStartPos, engineOverride)
            }
        }
    }

    private fun startQueueInternal(
        items: List<PlaybackQueueManager.QueueItem>,
        startIndex: Int,
        startPositionMs: Long,
        engineOverride: PlaybackPrefsStore.EnginePreference?
    ) {
        val current = queueManager.replace(items, startIndex) ?: return
        prefs.saveQueue(queueManager.snapshot(), queueManager.currentIndex)
        currentVideoUri = current.uri
        currentVideoName = current.displayName.ifBlank { displayNameFromUri(current.uri) }
        currentVideoMimeType = current.mimeType

        val engine = engineOverride ?: prefs.enginePreference
        val initialDecoderMode = when (engine) {
            PlaybackPrefsStore.EnginePreference.FFMPEG -> AdaptivePlaybackSupport.DecoderMode.FFMPEG_PREFERRED
            PlaybackPrefsStore.EnginePreference.SOFTWARE -> AdaptivePlaybackSupport.DecoderMode.SOFTWARE_FALLBACK
            else -> AdaptivePlaybackSupport.DecoderMode.HARDWARE_FIRST
        }

        discoverMatchingSubtitlesAsync(current.uri)
        startExoPlayer(
            startIndex = queueManager.currentIndex,
            startPositionMs = startPositionMs,
            playWhenReady = true,
            overrideMode = initialDecoderMode,
            notifiedFallback = false
        )
    }

    private fun playVideo(
        uri: Uri,
        displayName: String,
        mimeType: String? = null,
        startPositionMs: Long = 0L,
        engineOverride: PlaybackPrefsStore.EnginePreference? = null
    ) {
        val existingIdx = queueManager.indexOfUri(uri)
        if (existingIdx >= 0 && queueManager.hasQueue()) {
            queueManager.selectIndex(existingIdx)
            val engine = engineOverride ?: prefs.enginePreference
            currentVideoUri = uri
            currentVideoName = displayName.ifBlank { displayNameFromUri(uri) }
            currentVideoMimeType = mimeType
            val initialDecoderMode = when (engine) {
                PlaybackPrefsStore.EnginePreference.FFMPEG -> AdaptivePlaybackSupport.DecoderMode.FFMPEG_PREFERRED
                PlaybackPrefsStore.EnginePreference.SOFTWARE -> AdaptivePlaybackSupport.DecoderMode.SOFTWARE_FALLBACK
                else -> AdaptivePlaybackSupport.DecoderMode.HARDWARE_FIRST
            }
            discoverMatchingSubtitlesAsync(uri)
            startExoPlayer(
                startIndex = existingIdx,
                startPositionMs = startPositionMs,
                playWhenReady = true,
                overrideMode = initialDecoderMode,
                notifiedFallback = false
            )
            return
        }

        val item = PlaybackQueueManager.QueueItem(uri, displayName.ifBlank { displayNameFromUri(uri) }, mimeType)
        playQueue(listOf(item), startIndex = 0, startPositionMs = startPositionMs, engineOverride = engineOverride)
    }

    @OptIn(UnstableApi::class)
    private fun startExoPlayer(
        startIndex: Int,
        startPositionMs: Long,
        playWhenReady: Boolean,
        overrideMode: AdaptivePlaybackSupport.DecoderMode,
        notifiedFallback: Boolean
    ) {
        val current = queueManager.selectIndex(startIndex) ?: return
        currentVideoUri = current.uri
        currentVideoName = current.displayName.ifBlank { displayNameFromUri(current.uri) }
        currentVideoMimeType = current.mimeType
        currentDecoderMode = overrideMode

        PlaybackDiagnostics.clearError()
        PlaybackDiagnostics.onSessionStarted(
            fileName = currentVideoName,
            mimeType = currentVideoMimeType,
            decoderMode = overrideMode.name
        )

        releasePlayer()

        isPlayerOpen = true
        mainShell.visibility = View.GONE
        playerContainer.visibility = View.VISIBLE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applySystemBarsAppearance(darkPlayer = true)
        tvPlayerVideoTitle.text = currentVideoName
        updatePlayerEngineBadge()
        updateQueueChipUi()
        playerView.resizeMode = currentResizeMode
        updateLoopIconUi()
        playerGestureController.resetAbRepeat()

        val subtitleMap = buildActiveSubtitleConfigsMap()
        val mediaItems = queueManager.toMediaItems(subtitleMap)

        val player = AdaptivePlaybackSupport.buildExoPlayer(
            context = this,
            mode = overrideMode,
            isPipWindow = false
        ).apply {
            repeatMode = if (isLoopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            setPlaybackSpeed(currentPlaybackSpeed)
            setMediaItems(mediaItems, startIndex.coerceIn(0, mediaItems.lastIndex), startPositionMs.coerceAtLeast(0L))
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playerGestureController.updatePlayPauseIcon(isPlaying)
                    if (isPlaying) playerGestureController.scheduleAutoHide()
                    if (mediaSession != null) {
                        MainPlaybackService.updateTitle(this@MainActivity, currentVideoName)
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (mediaSession != null && playbackState == Player.STATE_READY) {
                        MainPlaybackService.updateTitle(this@MainActivity, currentVideoName)
                    }
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val idx = currentMediaItemIndex
                    val prevUri = currentVideoUri
                    if (prevUri != null && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                        prefs.upsertHistory(
                            PlaybackPrefsStore.HistoryEntry(
                                uriString = prevUri.toString(),
                                displayName = currentVideoName,
                                mimeType = currentVideoMimeType,
                                durationMs = 0L,
                                sizeBytes = allLibraryVideos.firstOrNull { it.uri == prevUri }?.sizeBytes ?: -1L,
                                lastPositionMs = 0L,
                                lastPlayedAt = System.currentTimeMillis()
                            )
                        )
                    }
                    queueManager.syncCurrentIndex(idx)
                    prefs.saveQueue(queueManager.snapshot(), queueManager.currentIndex)
                    queueManager.currentItem()?.let { nextItem ->
                        currentVideoUri = nextItem.uri
                        currentVideoName = nextItem.displayName
                        currentVideoMimeType = nextItem.mimeType
                        tvPlayerVideoTitle.text = currentVideoName
                        updateQueueChipUi()
                        discoverMatchingSubtitlesAsync(nextItem.uri)
                        if (mediaSession != null) {
                            MainPlaybackService.updateTitle(this@MainActivity, currentVideoName)
                        }
                    }
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    PlaybackDiagnostics.onResolutionChanged(videoSize.width, videoSize.height)
                }

                override fun onPlayerError(error: PlaybackException) {
                    val recoverable = AdaptivePlaybackSupport.isRecoverableDecoderError(error)
                    if (recoverable) {
                        val nextMode = AdaptivePlaybackSupport.nextFallbackMode(overrideMode)
                        if (nextMode != null) {
                            val resumePos = currentPosition.coerceAtLeast(0L)
                            val shouldPlay = this@apply.playWhenReady
                            PlaybackDiagnostics.recordFallback(
                                fromMode = overrideMode.name,
                                toMode = nextMode.name,
                                reasonCode = error.errorCodeName
                            )
                            if (!notifiedFallback) {
                                Toast.makeText(this@MainActivity, R.string.toast_sw_fallback_auto, Toast.LENGTH_SHORT).show()
                            }
                            startExoPlayer(
                                startIndex = currentMediaItemIndex,
                                startPositionMs = resumePos,
                                playWhenReady = shouldPlay,
                                overrideMode = nextMode,
                                notifiedFallback = true
                            )
                            return
                        }
                    }
                    val explanation = when {
                        recoverable -> getString(R.string.diag_err_decoder_limit)
                        error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                            error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION ||
                            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
                            getString(R.string.diag_err_io)
                        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                            getString(R.string.diag_err_format)
                        else -> getString(R.string.diag_err_generic)
                    }
                    val res = videoSize.takeIf { it.width > 0 && it.height > 0 }?.let { "${it.width}x${it.height}" }
                    PlaybackDiagnostics.recordError(
                        errorCodeName = error.errorCodeName,
                        userExplanation = explanation,
                        mimeType = currentVideoMimeType,
                        resolution = res,
                        decoderMode = overrideMode.name
                    )
                    val message = if (recoverable) {
                        getString(R.string.error_codec_exhausted)
                    } else {
                        explanation
                    }
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            })
            this.playWhenReady = playWhenReady
            prepare()
        }

        exoPlayer = player
        playerView.player = player
        attachMainMediaSession(player)
        playerGestureController.startTicker()
    }

    @OptIn(UnstableApi::class)
    private fun attachMainMediaSession(player: ExoPlayer) {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityPi = PendingIntent.getActivity(
            this,
            20,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val session = runCatching {
            MediaSession.Builder(this, player)
                .setId("mediadoc_main")
                .setSessionActivity(sessionActivityPi)
                .build()
        }.getOrElse { err ->
            Log.w(TAG, "Falha ao criar MediaSession principal", err)
            return
        }
        mediaSession = session
        MainPlaybackService.attachAndSync(
            context = this,
            session = session,
            rawTitle = currentVideoName,
            callbacks = object : MainPlaybackService.SessionCallbacks {
                override fun onPlayPause() {
                    val p = exoPlayer ?: return
                    if (p.isPlaying) p.pause() else p.play()
                }

                override fun onPrev() {
                    stepPlaylist(-1)
                }

                override fun onNext() {
                    stepPlaylist(1)
                }

                override fun onStop() {
                    runOnUiThread { closePlayer() }
                }
            }
        )
    }

    private fun closePlayer() {
        saveCurrentPlaybackPosition()
        playerGestureController.stopTicker()
        playerGestureController.setLocked(false)
        releasePlayer()
        isPlayerOpen = false
        playerContainer.visibility = View.GONE
        mainShell.visibility = View.VISIBLE
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        applySystemBarsAppearance(darkPlayer = false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val lp = window.attributes
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
        if (isHistoryOpen) renderHistoryScreen()
        else if (currentTab == MainTab.FAVORITES) renderFavoritesTab()
        else videoAdapter.notifyDataSetChanged()
    }

    private fun saveCurrentPlaybackPosition() {
        val uri = currentVideoUri ?: return
        val player = exoPlayer ?: return
        val pos = player.currentPosition.coerceAtLeast(0L)
        val dur = player.duration.takeIf { it > 0L } ?: 0L
        val sizeBytes = allLibraryVideos.firstOrNull { it.uri == uri }?.sizeBytes ?: querySizeFallback(uri)
        prefs.upsertHistory(
            PlaybackPrefsStore.HistoryEntry(
                uriString = uri.toString(),
                displayName = currentVideoName.ifBlank { displayNameFromUri(uri) },
                mimeType = currentVideoMimeType,
                durationMs = dur,
                sizeBytes = sizeBytes,
                lastPositionMs = pos,
                lastPlayedAt = System.currentTimeMillis()
            )
        )
    }

    private fun stepPlaylist(delta: Int) {
        val player = exoPlayer
        if (queueManager.hasQueue() && player != null) {
            val targetItem = queueManager.moveRelative(delta, wrapAround = true) ?: return
            saveCurrentPlaybackPosition()
            player.seekToDefaultPosition(queueManager.currentIndex)
            player.play()
            currentVideoUri = targetItem.uri
            currentVideoName = targetItem.displayName
            currentVideoMimeType = targetItem.mimeType
            tvPlayerVideoTitle.text = currentVideoName
            updateQueueChipUi()
            return
        }
        val list = visibleLibraryVideos.ifEmpty { allLibraryVideos }
        if (list.isEmpty()) return
        val queueItems = list.map { PlaybackQueueManager.QueueItem(it.uri, it.displayName, it.mimeType, it.folderName) }
        val currentIdx = queueItems.indexOfFirst { it.uri == currentVideoUri }
        val nextIdx = if (currentIdx < 0) 0 else (currentIdx + delta + queueItems.size) % queueItems.size
        saveCurrentPlaybackPosition()
        playQueue(queueItems, startIndex = nextIdx, startPositionMs = 0L)
    }

    private fun updateQueueChipUi() {
        chipPlayerQueue.text = if (queueManager.hasQueue()) {
            getString(
                R.string.queue_chip_count,
                (queueManager.currentIndex + 1).coerceIn(1, queueManager.size()),
                queueManager.size()
            )
        } else {
            getString(R.string.queue_chip_label)
        }
    }

    private fun openQueueSheet() {
        PlayerSheetsHelper.showQueueSheet(
            activity = this,
            getQueue = { queueManager.snapshot() },
            getCurrentIndex = { queueManager.currentIndex },
            onSelectIndex = { idx ->
                val player = exoPlayer
                val item = queueManager.selectIndex(idx) ?: return@showQueueSheet
                prefs.saveQueue(queueManager.snapshot(), queueManager.currentIndex)
                saveCurrentPlaybackPosition()
                if (player != null) {
                    player.seekToDefaultPosition(idx)
                    player.play()
                    currentVideoUri = item.uri
                    currentVideoName = item.displayName
                    currentVideoMimeType = item.mimeType
                    tvPlayerVideoTitle.text = currentVideoName
                    updateQueueChipUi()
                    if (mediaSession != null) {
                        MainPlaybackService.updateTitle(this, currentVideoName)
                    }
                } else {
                    playQueue(queueManager.snapshot(), startIndex = idx, startPositionMs = 0L)
                }
            },
            onMoveItem = { from, to ->
                val moved = queueManager.moveItem(from, to)
                if (moved) {
                    exoPlayer?.moveMediaItem(from, to)
                    prefs.saveQueue(queueManager.snapshot(), queueManager.currentIndex)
                    updateQueueChipUi()
                }
                moved
            },
            onRemoveItem = { idx ->
                val removedCurrent = idx == queueManager.currentIndex
                val removed = queueManager.removeAt(idx) ?: return@showQueueSheet false
                exoPlayer?.removeMediaItem(idx)
                activeSubtitleByUri.remove(removed.uri.toString())
                Toast.makeText(this, R.string.queue_removed_toast, Toast.LENGTH_SHORT).show()
                if (queueManager.size() == 0) {
                    prefs.clearSavedQueue()
                    updateQueueChipUi()
                    if (isPlayerOpen) closePlayer()
                } else {
                    prefs.saveQueue(queueManager.snapshot(), queueManager.currentIndex)
                    if (removedCurrent) {
                        queueManager.currentItem()?.let { next ->
                            currentVideoUri = next.uri
                            currentVideoName = next.displayName
                            currentVideoMimeType = next.mimeType
                            tvPlayerVideoTitle.text = currentVideoName
                            discoverMatchingSubtitlesAsync(next.uri)
                            if (mediaSession != null) {
                                MainPlaybackService.updateTitle(this, currentVideoName)
                            }
                        }
                    }
                    updateQueueChipUi()
                }
                true
            }
        )
    }

    private fun openSubtitlesSheet() {
        val uriKey = currentVideoUri?.toString().orEmpty()
        val extras = externalSubtitlesByUri[uriKey].orEmpty()
        val activeExternal = activeSubtitleByUri[uriKey]
        PlayerSheetsHelper.showSubtitlesSheet(
            activity = this,
            player = exoPlayer,
            externalSubtitles = extras,
            activeExternalSubtitle = activeExternal,
            onAddExternalClick = {
                try {
                    pickSubtitleLauncher.launch(arrayOf("*/*"))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, R.string.error_external_manager_unavailable, Toast.LENGTH_SHORT).show()
                }
            },
            onSelectExternalSubtitle = { entry -> applyExternalSubtitle(entry) },
            onDisableExternalSubtitle = { disableExternalSubtitle() }
        )
    }

    private fun handleManualSubtitlePicked(uri: Uri) {
        val videoUri = currentVideoUri ?: return
        ExternalSubtitleHelper.tryPersistReadPermission(contentResolver, uri)
        val entry = runCatching {
            ExternalSubtitleHelper.buildEntryFromUri(contentResolver, uri, currentVideoName)
        }.getOrElse {
            Toast.makeText(this, R.string.subtitles_read_error, Toast.LENGTH_SHORT).show()
            return
        }
        if (entry == null) {
            Toast.makeText(this, R.string.subtitles_invalid_format, Toast.LENGTH_LONG).show()
            return
        }
        val compatibility = ExternalSubtitleHelper.checkEngineCompatibility(entry.mimeType, prefs.enginePreference)
        when (compatibility) {
            ExternalSubtitleHelper.SubtitleCompatibility.UNSUPPORTED_ENGINE -> {
                Toast.makeText(this, R.string.subtitles_chrome_unsupported, Toast.LENGTH_LONG).show()
                return
            }
            ExternalSubtitleHelper.SubtitleCompatibility.UNSUPPORTED_FORMAT -> {
                Toast.makeText(this, R.string.subtitles_invalid_format, Toast.LENGTH_LONG).show()
                return
            }
            else -> Unit
        }
        val list = externalSubtitlesByUri.getOrPut(videoUri.toString()) { mutableListOf() }
        if (list.none { it.uri == entry.uri }) list.add(0, entry)
        applyExternalSubtitle(entry)
    }

    private fun applyExternalSubtitle(entry: ExternalSubtitleHelper.SubtitleEntry) {
        val videoUri = currentVideoUri ?: return
        when (ExternalSubtitleHelper.checkEngineCompatibility(entry.mimeType, prefs.enginePreference)) {
            ExternalSubtitleHelper.SubtitleCompatibility.UNSUPPORTED_ENGINE -> {
                Toast.makeText(this, R.string.subtitles_chrome_unsupported, Toast.LENGTH_LONG).show()
                return
            }
            ExternalSubtitleHelper.SubtitleCompatibility.UNSUPPORTED_FORMAT -> {
                Toast.makeText(this, R.string.subtitles_invalid_format, Toast.LENGTH_LONG).show()
                return
            }
            ExternalSubtitleHelper.SubtitleCompatibility.PARTIAL -> {
                Toast.makeText(this, R.string.subtitles_ssa_notice, Toast.LENGTH_LONG).show()
            }
            ExternalSubtitleHelper.SubtitleCompatibility.SUPPORTED -> {
                Toast.makeText(this, getString(R.string.subtitles_added_toast, entry.displayName), Toast.LENGTH_SHORT).show()
            }
        }
        activeSubtitleByUri[videoUri.toString()] = entry

        val player = exoPlayer
        if (player != null) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            val shouldPlay = player.playWhenReady
            startExoPlayer(
                startIndex = queueManager.currentIndex.coerceAtLeast(0),
                startPositionMs = pos,
                playWhenReady = shouldPlay,
                overrideMode = currentDecoderMode,
                notifiedFallback = true
            )
            exoPlayer?.let { rebuilt ->
                rebuilt.trackSelectionParameters = rebuilt.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .build()
            }
        }
    }

    private fun disableExternalSubtitle() {
        val videoUri = currentVideoUri ?: return
        val removed = activeSubtitleByUri.remove(videoUri.toString()) ?: return
        Toast.makeText(this, R.string.subtitles_external_disabled_toast, Toast.LENGTH_SHORT).show()
        val list = externalSubtitlesByUri.getOrPut(videoUri.toString()) { mutableListOf() }
        if (list.none { it.uri == removed.uri }) list.add(0, removed)

        val player = exoPlayer
        if (player != null) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            val shouldPlay = player.playWhenReady
            startExoPlayer(
                startIndex = queueManager.currentIndex.coerceAtLeast(0),
                startPositionMs = pos,
                playWhenReady = shouldPlay,
                overrideMode = currentDecoderMode,
                notifiedFallback = true
            )
        }
    }

    private fun discoverMatchingSubtitlesAsync(videoUri: Uri) {
        subtitleScanJob?.cancel()
        if (!videoUri.scheme.equals("file", ignoreCase = true) || videoUri.path.isNullOrBlank()) return
        val file = File(videoUri.path!!)
        subtitleScanJob = ioScope.launch {
            val found = ExternalSubtitleHelper.findMatchingSubtitleFiles(file)
            if (found.isEmpty()) return@launch
            withContext(Dispatchers.Main) {
                val list = externalSubtitlesByUri.getOrPut(videoUri.toString()) { mutableListOf() }
                found.forEach { entry ->
                    if (list.none { it.uri == entry.uri }) list.add(entry)
                }
            }
        }
    }

    private fun buildActiveSubtitleConfigsMap(): Map<String, List<MediaItem.SubtitleConfiguration>> {
        val result = mutableMapOf<String, List<MediaItem.SubtitleConfiguration>>()
        activeSubtitleByUri.forEach { (videoKey, subEntry) ->
            result[videoKey] = listOf(ExternalSubtitleHelper.toMedia3Configuration(subEntry, selectAsDefault = true))
        }
        return result
    }

    private fun openPlaybackInfoSheet() {
        val uri = currentVideoUri ?: return
        PlayerSheetsHelper.showVideoInfoSheet(
            activity = this,
            uri = uri,
            displayName = currentVideoName,
            mimeType = currentVideoMimeType,
            player = exoPlayer,
            engineLabel = PlayerSheetsHelper.engineShortLabel(this, prefs.enginePreference)
        )
    }

    private fun toggleLoop() {
        isLoopEnabled = !isLoopEnabled
        exoPlayer?.repeatMode = if (isLoopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        updateLoopIconUi()
        Toast.makeText(
            this,
            if (isLoopEnabled) R.string.toast_loop_enabled else R.string.toast_loop_disabled,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun updateLoopIconUi() {
        btnPlayerLoop.setColorFilter(
            ContextCompat.getColor(
                this,
                if (isLoopEnabled) R.color.accent_primary else R.color.player_text_primary
            )
        )
    }

    private fun updateAbChipUi(pointA: Long?, pointB: Long?) {
        when {
            pointA != null && pointB != null -> {
                chipPlayerAb.setText(R.string.ab_label_active)
                chipPlayerAb.setBackgroundResource(R.drawable.bg_player_pill_active)
                chipPlayerAb.setTextColor(ContextCompat.getColor(this, R.color.accent_primary))
            }
            pointA != null -> {
                chipPlayerAb.text = getString(R.string.ab_label_a, VideoLibraryRepository.formatDuration(pointA))
                chipPlayerAb.setBackgroundResource(R.drawable.bg_player_pill_active)
                chipPlayerAb.setTextColor(ContextCompat.getColor(this, R.color.accent_primary))
            }
            else -> {
                chipPlayerAb.setText(R.string.ab_label_off)
                chipPlayerAb.setBackgroundResource(R.drawable.bg_player_pill)
                chipPlayerAb.setTextColor(ContextCompat.getColor(this, R.color.player_text_primary))
            }
        }
    }

    private fun updatePlayerEngineBadge() {
        tvPlayerEngineBadge.text = PlayerSheetsHelper.engineShortLabel(this, prefs.enginePreference)
    }

    private fun openSpeedSheet() {
        PlayerSheetsHelper.showSpeedSheet(this, currentPlaybackSpeed) { speed ->
            currentPlaybackSpeed = speed
            exoPlayer?.setPlaybackSpeed(speed)
            chipPlayerSpeed.text = "${speed}x"
        }
    }

    @OptIn(UnstableApi::class)
    private fun openAspectSheet() {
        PlayerSheetsHelper.showAspectSheet(this, currentResizeMode) { mode, label ->
            currentResizeMode = mode
            playerView.resizeMode = mode
            chipPlayerAspect.text = label
        }
    }

    private fun openRotationSheet() {
        PlayerSheetsHelper.showRotationSheet(this, requestedOrientation) { orientation ->
            requestedOrientation = orientation
        }
    }

    private fun openPipModeSheet() {
        PlayerSheetsHelper.showPipModeSheet(
            activity = this,
            openPipCount = totalPipCount(),
            onFloatCurrent = { floatCurrentVideoToPip() },
            onAddMulti = { showSourceChooser(isMultiPip = true) },
            onCloseAll = { closeAllPipWindows() }
        )
    }

    private fun openPlayerMoreSheet() {
        val canOpenInChrome = currentVideoUri != null && !queueManager.hasQueue()
        PlayerSheetsHelper.showPlayerMoreSheet(
            activity = this,
            prefs = prefs,
            canOpenInChrome = canOpenInChrome,
            onQueue = { openQueueSheet() },
            onSpeed = { openSpeedSheet() },
            onAspect = { openAspectSheet() },
            onRotation = { openRotationSheet() },
            onSubtitles = { openSubtitlesSheet() },
            onAudio = { PlayerSheetsHelper.showTrackSelectionSheet(this, exoPlayer, C.TRACK_TYPE_AUDIO) },
            onLoop = {
                PlayerSheetsHelper.showLoopSheet(
                    activity = this,
                    isLooping = isLoopEnabled,
                    hasAbActive = playerGestureController.abPointA != null,
                    onDisableAll = {
                        isLoopEnabled = false
                        exoPlayer?.repeatMode = Player.REPEAT_MODE_OFF
                        playerGestureController.resetAbRepeat()
                        updateLoopIconUi()
                    },
                    onLoopOne = {
                        isLoopEnabled = true
                        exoPlayer?.repeatMode = Player.REPEAT_MODE_ONE
                        updateLoopIconUi()
                    },
                    onCycleAb = {
                        Toast.makeText(this, playerGestureController.cycleAbRepeat(), Toast.LENGTH_SHORT).show()
                    }
                )
            },
            onPip = { openPipModeSheet() },
            onEngine = {
                PlayerSheetsHelper.showEngineSheet(this, prefs, darkSurface = true) { engine ->
                    prefs.enginePreference = engine
                    val uri = currentVideoUri ?: return@showEngineSheet
                    val pos = exoPlayer?.currentPosition ?: 0L
                    playVideo(uri, currentVideoName, currentVideoMimeType, startPositionMs = pos, engineOverride = engine)
                }
            },
            onOpenInChrome = {
                val uri = currentVideoUri ?: return@showPlayerMoreSheet
                openInChromeExternally(uri, currentVideoMimeType)
            },
            onInfo = { openPlaybackInfoSheet() }
        )
    }

    /**
     * Abre um vídeo individual externamente no Chrome priorizando `Content / IntentDispatcher`
     * (converte `file://` para `content://` via FileProvider quando necessário), mantendo
     * o servidor HTTP Range 206 apenas como fallback secundário.
     * Não libera nem interrompe o player atual se o Chrome não estiver disponível ou se o lançamento falhar.
     */
    private fun openInChromeExternally(uri: Uri, hintMimeType: String? = null) {
        val chromeInstalled = runCatching {
            packageManager.getPackageInfo(ChromeIntentHelper.CHROME_PACKAGE, 0)
            true
        }.getOrDefault(false)

        if (tryLaunchChromeIntentDispatcher(uri, hintMimeType, chromeInstalled)) {
            exoPlayer?.pause()
            Toast.makeText(this, R.string.toast_chrome_content, Toast.LENGTH_SHORT).show()
            return
        }

        ioScope.launch {
            val url = runCatching { localVideoServer.serveUri(uri) }.getOrElse {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, R.string.chrome_open_failed_error, Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                val parsedUri = Uri.parse(url)
                val customTabsIntent = CustomTabsIntent.Builder()
                    .setShowTitle(false)
                    .setUrlBarHidingEnabled(true)
                    .build()
                val viewIntent = Intent(Intent.ACTION_VIEW, parsedUri)
                val canOpenCustomTab = chromeInstalled ||
                    runCatching { packageManager.resolveActivity(customTabsIntent.intent.setData(parsedUri), 0) != null }.getOrDefault(false)
                val canOpenBrowser = runCatching { packageManager.resolveActivity(viewIntent, 0) != null }.getOrDefault(false)

                if (!canOpenCustomTab && !canOpenBrowser) {
                    Toast.makeText(this@MainActivity, R.string.chrome_unavailable_error, Toast.LENGTH_LONG).show()
                    return@withContext
                }
                try {
                    if (chromeInstalled) {
                        customTabsIntent.intent.setPackage(ChromeIntentHelper.CHROME_PACKAGE)
                    }
                    customTabsIntent.launchUrl(this@MainActivity, parsedUri)
                    exoPlayer?.pause()
                    Toast.makeText(this@MainActivity, R.string.toast_chrome_launched, Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    runCatching {
                        startActivity(viewIntent)
                        exoPlayer?.pause()
                        Toast.makeText(this@MainActivity, R.string.toast_chrome_fallback, Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(this@MainActivity, R.string.chrome_unavailable_error, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun tryLaunchChromeIntentDispatcher(
        uri: Uri,
        hintMimeType: String? = null,
        chromeInstalled: Boolean = false
    ): Boolean {
        val contentUri = ChromeIntentHelper.ensureContentUri(this, uri) ?: return false
        val mimeType = resolveVideoMimeType(uri, hintMimeType)
        val explicitIntent = ChromeIntentHelper.buildDispatcherIntent(contentUri, mimeType)
        val packageIntent = ChromeIntentHelper.buildPackageIntent(contentUri, mimeType)

        val candidates = buildList {
            if (chromeInstalled || runCatching { packageManager.resolveActivity(explicitIntent, 0) != null }.getOrDefault(false)) {
                add(explicitIntent)
            }
            if (chromeInstalled || runCatching { packageManager.resolveActivity(packageIntent, 0) != null }.getOrDefault(false)) {
                add(packageIntent)
            }
        }
        if (candidates.isEmpty()) return false

        runCatching {
            grantUriPermission(
                ChromeIntentHelper.CHROME_PACKAGE,
                contentUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        for (candidate in candidates) {
            val launched = runCatching {
                startActivity(candidate)
                true
            }.onFailure { e ->
                Log.w(TAG, "Chrome IntentDispatcher recusou tentativa; tentando alternativa", e)
            }.getOrDefault(false)
            if (launched) return true
        }
        return false
    }

    private fun resolveVideoMimeType(uri: Uri, hintMimeType: String? = null): String {
        val detected = VideoSignatureDetector.detect(contentResolver, uri)?.mimeType
        val resolverType = runCatching { contentResolver.getType(uri) }.getOrNull()
        val ext = MimeTypeMap.getFileExtensionFromUrl(uri.toString())
        val mapped = ext?.takeIf { it.isNotBlank() }?.let {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase(Locale.ROOT))
        }
        return ChromeIntentHelper.normalizeVideoMimeType(
            hintMimeType = hintMimeType ?: currentVideoMimeType,
            detectedMimeType = detected,
            resolverMimeType = resolverType,
            extensionMimeType = mapped
        )
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == ACTION_OPEN_FROM_PIP && intent.data != null) {
            val uri = intent.data!!
            val pos = intent.getLongExtra(EXTRA_RESUME_POS_MS, 0L)
            val mime = intent.getStringExtra(EXTRA_MIME_TYPE_HINT)
            playVideo(uri, displayNameFromUri(uri), mime, startPositionMs = pos)
            return
        }
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri != null) {
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            if (scheme == "content" || scheme == "file") {
                inspectAndPlayUri(uri, hintMimeType = intent.type, showDetectionToast = true)
            } else {
                Toast.makeText(this, R.string.error_no_video_uri, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun inspectAndPlayUri(uri: Uri, hintMimeType: String?, showDetectionToast: Boolean) {
        ioScope.launch {
            val detected = VideoSignatureDetector.detect(contentResolver, uri)
            val resolvedMime = detected?.mimeType ?: hintMimeType?.takeIf { it.startsWith("video/", ignoreCase = true) }
            withContext(Dispatchers.Main) {
                if (showDetectionToast && detected != null) {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.toast_binary_detected, "${detected.formatLabel} (${detected.signatureDetail})"),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                val resumePos = prefs.getSavedPosition(uri.toString())
                playVideo(uri, displayNameFromUri(uri), resolvedMime, startPositionMs = resumePos)
            }
        }
    }

    private fun inspectAndOpenInMultiPip(uris: List<Uri>) {
        ioScope.launch {
            val items = uris.map { uri -> uri to VideoSignatureDetector.detect(contentResolver, uri)?.mimeType }
            withContext(Dispatchers.Main) {
                openMultipleInPip(
                    items = items,
                    preferFfmpeg = prefs.enginePreference == PlaybackPrefsStore.EnginePreference.FFMPEG
                )
            }
        }
    }

    private fun floatCurrentVideoToPip() {
        val uri = currentVideoUri ?: return
        val resumePos = exoPlayer?.currentPosition ?: 0L
        val wasPlaying = exoPlayer?.isPlaying ?: true
        exoPlayer?.pause()
        openMultipleInPip(
            items = listOf(uri to currentVideoMimeType),
            preferFfmpeg = prefs.enginePreference == PlaybackPrefsStore.EnginePreference.FFMPEG,
            startPositionMs = resumePos,
            loopEnabled = isLoopEnabled,
            playWhenReady = wasPlaying
        )
    }

    private fun openMultipleInPip(
        items: List<Pair<Uri, String?>>,
        preferFfmpeg: Boolean,
        startPositionMs: Long = 0L,
        loopEnabled: Boolean = true,
        playWhenReady: Boolean = true
    ) {
        if (items.isEmpty()) return
        if (MultiPipOverlayService.canDrawOverlays(this)) {
            requestNotificationPermissionIfNeeded()
            items.forEachIndexed { idx, (uri, mime) ->
                val muted = MultiPipOverlayService.windowCountFlow.value > 0 || idx > 0
                MultiPipOverlayService.addWindow(
                    context = this,
                    uri = uri,
                    mimeType = mime,
                    preferFfmpeg = preferFfmpeg,
                    startPositionMs = if (idx == 0) startPositionMs else 0L,
                    loopEnabled = loopEnabled,
                    playWhenReady = playWhenReady,
                    startMuted = muted
                )
            }
            val msg = if (items.size == 1) getString(R.string.toast_pip_added) else getString(R.string.toast_multi_pip_added, items.size)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }

        Toast.makeText(this, R.string.toast_overlay_permission_needed, Toast.LENGTH_LONG).show()
        pendingOverlayAction = {
            if (MultiPipOverlayService.canDrawOverlays(this)) {
                openMultipleInPip(items, preferFfmpeg, startPositionMs, loopEnabled, playWhenReady)
            } else {
                openInAppFallbackPip(items, preferFfmpeg, startPositionMs, loopEnabled, playWhenReady)
            }
        }
        openOverlayPermissionSettings()
    }

    private fun openInAppFallbackPip(
        items: List<Pair<Uri, String?>>,
        preferFfmpeg: Boolean,
        startPositionMs: Long,
        loopEnabled: Boolean,
        playWhenReady: Boolean
    ) {
        items.forEachIndexed { idx, (uri, mime) ->
            multiPipManager.addWindow(
                uri = uri,
                preferFfmpeg = preferFfmpeg,
                startPositionMs = if (idx == 0) startPositionMs else 0L,
                loopEnabled = loopEnabled,
                playWhenReady = playWhenReady,
                mimeType = mime
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updatePipCountUi(totalPipCount())
    }

    private fun openOverlayPermissionSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            runCatching { overlayPermissionLauncher.launch(intent) }
        }
    }

    private fun maybePromptOverlayOnFirstLaunch() {
        if (MultiPipOverlayService.canDrawOverlays(this) || prefs.overlayPromptShown) return
        prefs.overlayPromptShown = true
        OneUiBottomSheet(
            context = this,
            title = getString(R.string.overlay_dialog_title),
            subtitle = getString(R.string.overlay_dialog_desc)
        )
            .addOption(
                title = getString(R.string.overlay_dialog_allow),
                iconRes = R.drawable.ic_pip,
                selected = true,
                onClick = { openOverlayPermissionSettings() }
            )
            .addOption(
                title = getString(R.string.overlay_dialog_later),
                onClick = { }
            )
            .show()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun updateOverlayBannerVisibility() {
        btnOverlayPermissionBanner.visibility =
            if (MultiPipOverlayService.canDrawOverlays(this)) View.GONE else View.VISIBLE
    }

    private fun totalPipCount(): Int {
        return MultiPipOverlayService.windowCountFlow.value +
            (if (::multiPipManager.isInitialized) multiPipManager.windowCount() else 0)
    }

    private fun closeAllPipWindows() {
        MultiPipOverlayService.closeAll(this)
        multiPipManager.closeAll()
        updatePipCountUi(0)
    }

    private fun updatePipCountUi(count: Int) {
        val label = getString(R.string.close_all_pip, count)
        val vis = if (count > 0) View.VISIBLE else View.GONE
        btnEmptyCloseAllPip.visibility = vis
        tvEmptyCloseAllPip.text = label
        chipPlayerClosePip.visibility = vis
        chipPlayerClosePip.text = label
    }

    private fun applySystemBarsAppearance(darkPlayer: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (darkPlayer) {
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            controller.isAppearanceLightStatusBars = !isNight
            controller.isAppearanceLightNavigationBars = !isNight
        }
    }

    private fun displayNameFromUri(uri: Uri): String {
        val queried = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) c.getString(idx) else null
            }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "Vídeo"
    }

    private fun querySizeFallback(uri: Uri): Long {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) c.getLong(idx) else -1L
            } ?: -1L
        }.getOrDefault(-1L)
    }

    private fun releasePlayer() {
        mediaSession?.release()
        mediaSession = null
        MainPlaybackService.detachAndStop(this)
        playerView.player = null
        exoPlayer?.release()
        exoPlayer = null
    }

    companion object {
        private const val TAG = "MediaDocPlayer"
        const val ACTION_OPEN_FROM_PIP = "com.example.action.OPEN_FROM_PIP"
        const val EXTRA_RESUME_POS_MS = "extra_resume_pos_ms"
        const val EXTRA_MIME_TYPE_HINT = "extra_mime_type_hint"
        private const val KEY_SESSION_UNLOCKED = "key_session_unlocked"
    }
}
