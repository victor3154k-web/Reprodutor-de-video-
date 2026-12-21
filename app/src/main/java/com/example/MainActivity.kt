package com.example

import android.Manifest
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
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Activity principal redesenhada em estética Samsung One UI 6/7 (Views/XML, sem Jetpack Compose).
 * Preserva todos os motores (Automático, Hardware, FFmpeg, Chrome/Range 206 e Software),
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
    private lateinit var btnViewModeToggle: ImageButton
    private lateinit var btnSortMenu: ImageButton
    private lateinit var btnSettings: ImageButton
    private lateinit var searchBarContainer: LinearLayout
    private lateinit var etSearchVideos: EditText
    private lateinit var btnSearchClear: ImageButton
    private lateinit var selectionBar: LinearLayout
    private lateinit var btnCancelSelection: ImageButton
    private lateinit var tvSelectionCount: TextView
    private lateinit var btnSelectionPip: TextView
    private lateinit var btnSelectionFav: ImageButton
    private lateinit var btnSelectVideo: LinearLayout
    private lateinit var btnEmptyMultiPip: LinearLayout
    private lateinit var btnOverlayPermissionBanner: LinearLayout
    private lateinit var btnEmptyCloseAllPip: LinearLayout
    private lateinit var tvEmptyCloseAllPip: TextView
    private lateinit var videosProgress: ProgressBar
    private lateinit var videosGridView: GridView
    private lateinit var videosEmptyState: LinearLayout
    private lateinit var tvVideosEmptyTitle: TextView
    private lateinit var tvVideosEmptyDesc: TextView
    private lateinit var btnVideosEmptyPrimary: LinearLayout
    private lateinit var tvVideosEmptyPrimary: TextView
    private lateinit var btnVideosEmptySecondary: LinearLayout

    // Aba Favoritos & Histórico
    private lateinit var btnFavSettings: ImageButton
    private lateinit var sectionContinueWatching: LinearLayout
    private lateinit var continueWatchingContainer: LinearLayout
    private lateinit var sectionFavoritesList: LinearLayout
    private lateinit var favoritesListContainer: LinearLayout
    private lateinit var sectionRecentHistory: LinearLayout
    private lateinit var btnClearHistory: TextView
    private lateinit var recentHistoryContainer: LinearLayout
    private lateinit var favoritesEmptyState: LinearLayout
    private lateinit var btnExploreVideos: LinearLayout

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

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Estado
    private var currentTab: MainTab = MainTab.VIDEOS
    private var allLibraryVideos: List<VideoLibraryRepository.VideoItem> = emptyList()
    private var visibleLibraryVideos: List<VideoLibraryRepository.VideoItem> = emptyList()
    private var selectedUris: MutableSet<String> = mutableSetOf()
    private var searchQuery: String = ""
    private var isPlayerOpen: Boolean = false
    private var currentVideoUri: Uri? = null
    private var currentVideoName: String = ""
    private var currentVideoMimeType: String? = null
    private var currentResizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT
    private var currentPlaybackSpeed: Float = 1.0f
    private var isLoopEnabled: Boolean = false
    private var exoPlayer: ExoPlayer? = null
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

    private val legacyStoragePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            refreshLibrary()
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
            refreshLibrary()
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
            if (targetMultiPip) {
                inspectAndOpenInMultiPip(uris)
            } else {
                inspectAndPlayUri(uris.first(), hintMimeType = null, showDetectionToast = true)
            }
        }

    private val backPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            when {
                isPlayerOpen -> closePlayer()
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
        updateOverlayBannerVisibility()
        updatePipCountUi(totalPipCount())
        refreshLibrary()

        handleIncomingIntent(intent)
        if (intent?.action == Intent.ACTION_MAIN) {
            maybePromptOverlayOnFirstLaunch()
        }
    }

    override fun onResume() {
        super.onResume()
        updateOverlayBannerVisibility()
        if (::fileManagerController.isInitialized && currentTab == MainTab.FOLDERS) {
            fileManagerController.onPermissionUpdated()
        }
        refreshLibrary()
        if (currentTab == MainTab.FAVORITES) renderFavoritesTab()
        updatePipCountUi(totalPipCount())
    }

    override fun onPause() {
        saveCurrentPlaybackPosition()
        exoPlayer?.pause()
        multiPipManager.pauseAll()
        super.onPause()
    }

    override fun onDestroy() {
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
        btnViewModeToggle = findViewById(R.id.btnViewModeToggle)
        btnSortMenu = findViewById(R.id.btnSortMenu)
        btnSettings = findViewById(R.id.btnSettings)
        searchBarContainer = findViewById(R.id.searchBarContainer)
        etSearchVideos = findViewById(R.id.etSearchVideos)
        btnSearchClear = findViewById(R.id.btnSearchClear)
        selectionBar = findViewById(R.id.selectionBar)
        btnCancelSelection = findViewById(R.id.btnCancelSelection)
        tvSelectionCount = findViewById(R.id.tvSelectionCount)
        btnSelectionPip = findViewById(R.id.btnSelectionPip)
        btnSelectionFav = findViewById(R.id.btnSelectionFav)
        btnSelectVideo = findViewById(R.id.btnSelectVideo)
        btnEmptyMultiPip = findViewById(R.id.btnEmptyMultiPip)
        btnOverlayPermissionBanner = findViewById(R.id.btnOverlayPermissionBanner)
        btnEmptyCloseAllPip = findViewById(R.id.btnEmptyCloseAllPip)
        tvEmptyCloseAllPip = findViewById(R.id.tvEmptyCloseAllPip)
        videosProgress = findViewById(R.id.videosProgress)
        videosGridView = findViewById(R.id.videosGridView)
        videosEmptyState = findViewById(R.id.videosEmptyState)
        tvVideosEmptyTitle = findViewById(R.id.tvVideosEmptyTitle)
        tvVideosEmptyDesc = findViewById(R.id.tvVideosEmptyDesc)
        btnVideosEmptyPrimary = findViewById(R.id.btnVideosEmptyPrimary)
        tvVideosEmptyPrimary = findViewById(R.id.tvVideosEmptyPrimary)
        btnVideosEmptySecondary = findViewById(R.id.btnVideosEmptySecondary)

        btnFavSettings = findViewById(R.id.btnFavSettings)
        sectionContinueWatching = findViewById(R.id.sectionContinueWatching)
        continueWatchingContainer = findViewById(R.id.continueWatchingContainer)
        sectionFavoritesList = findViewById(R.id.sectionFavoritesList)
        favoritesListContainer = findViewById(R.id.favoritesListContainer)
        sectionRecentHistory = findViewById(R.id.sectionRecentHistory)
        btnClearHistory = findViewById(R.id.btnClearHistory)
        recentHistoryContainer = findViewById(R.id.recentHistoryContainer)
        favoritesEmptyState = findViewById(R.id.favoritesEmptyState)
        btnExploreVideos = findViewById(R.id.btnExploreVideos)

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
            onVisibilityChanged = { }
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

        btnSettings.setOnClickListener { openSettingsSheet() }
        btnFavSettings.setOnClickListener { openSettingsSheet() }
        btnExploreVideos.setOnClickListener { selectTab(MainTab.VIDEOS) }
        btnClearHistory.setOnClickListener {
            prefs.clearHistory()
            renderFavoritesTab()
        }

        btnCancelSelection.setOnClickListener { clearSelection() }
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

        chipPlayerSpeed.setOnClickListener { openSpeedSheet() }
        chipPlayerAb.setOnClickListener {
            val msg = playerGestureController.cycleAbRepeat()
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            playerGestureController.scheduleAutoHide()
        }
        chipPlayerAspect.setOnClickListener { openAspectSheet() }
        chipPlayerRotate.setOnClickListener { openRotationSheet() }
        chipPlayerSubtitles.setOnClickListener {
            PlayerSheetsHelper.showTrackSelectionSheet(this, exoPlayer, C.TRACK_TYPE_TEXT)
        }
        chipPlayerAudio.setOnClickListener {
            PlayerSheetsHelper.showTrackSelectionSheet(this, exoPlayer, C.TRACK_TYPE_AUDIO)
        }
        chipPlayerPipMode.setOnClickListener { openPipModeSheet() }
        chipPlayerClosePip.setOnClickListener { closeAllPipWindows() }
    }

    private fun selectTab(tab: MainTab) {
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

    private fun refreshLibrary() {
        videosProgress.visibility = View.VISIBLE
        ioScope.launch {
            val loaded = libraryRepository.loadVideos(hasAllFilesAccess())
            withContext(Dispatchers.Main) {
                videosProgress.visibility = View.GONE
                allLibraryVideos = loaded
                renderLibrary()
                if (currentTab == MainTab.FAVORITES) renderFavoritesTab()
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
                    it.folderName.lowercase(Locale.ROOT).contains(q)
            }
        }
        visibleLibraryVideos = VideoLibraryRepository.sortVideos(filtered, prefs.sortOrder)

        val count = allLibraryVideos.size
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
        val history = prefs.getHistory()
        val favUris = prefs.getFavorites()
        val continueItems = history.filter {
            it.lastPositionMs >= 3_000L && (it.durationMs <= 0L || it.lastPositionMs < it.durationMs - 4_000L)
        }.take(10)

        val favItems = allLibraryVideos.filter { favUris.contains(it.uri.toString()) }
        val inflater = LayoutInflater.from(this)

        // Continuar assistindo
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
                val uri = Uri.parse(entry.uriString)
                tvTitle.text = entry.displayName
                tvTime.text = VideoLibraryRepository.formatDuration(entry.durationMs)
                tvSub.text = getString(R.string.resume_badge_format, VideoLibraryRepository.formatDuration(entry.lastPositionMs))
                pb.progress = if (entry.durationMs > 0L) {
                    ((entry.lastPositionMs * 100L) / entry.durationMs).toInt().coerceIn(2, 100)
                } else 0
                ioScope.launch {
                    val bmp = libraryRepository.loadThumbnail(uri, 320, 180)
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
                continueWatchingContainer.addView(card)
            }
        } else {
            sectionContinueWatching.visibility = View.GONE
        }

        // Favoritos
        favoritesListContainer.removeAllViews()
        if (favItems.isNotEmpty()) {
            sectionFavoritesList.visibility = View.VISIBLE
            favItems.forEach { item ->
                favoritesListContainer.addView(buildSimpleVideoRow(inflater, favoritesListContainer, item.uri, item.displayName, item.mimeType, item.durationMs, item.sizeBytes, isFav = true))
            }
        } else {
            sectionFavoritesList.visibility = View.GONE
        }

        // Histórico recente
        recentHistoryContainer.removeAllViews()
        if (history.isNotEmpty()) {
            sectionRecentHistory.visibility = View.VISIBLE
            history.take(15).forEach { entry ->
                val uri = Uri.parse(entry.uriString)
                recentHistoryContainer.addView(
                    buildSimpleVideoRow(
                        inflater,
                        recentHistoryContainer,
                        uri,
                        entry.displayName,
                        entry.mimeType,
                        entry.durationMs,
                        entry.sizeBytes,
                        isFav = prefs.isFavorite(entry.uriString),
                        resumeMs = prefs.getSavedPosition(entry.uriString)
                    )
                )
            }
        } else {
            sectionRecentHistory.visibility = View.GONE
        }

        val anyContent = continueItems.isNotEmpty() || favItems.isNotEmpty() || history.isNotEmpty()
        favoritesEmptyState.visibility = if (anyContent) View.GONE else View.VISIBLE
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
            renderFavoritesTab()
            videoAdapter.notifyDataSetChanged()
        }
        ioScope.launch {
            val bmp = libraryRepository.loadThumbnail(uri, 280, 158)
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
        PlayerSheetsHelper.showSettingsSheet(
            activity = this,
            prefs = prefs,
            hasStorageAccess = hasAllFilesAccess(),
            hasOverlayAccess = MultiPipOverlayService.canDrawOverlays(this),
            hasNotifAccess = hasNotif,
            pipCount = totalPipCount(),
            onEngineChanged = { engine ->
                prefs.enginePreference = engine
                updatePlayerEngineBadge()
                Toast.makeText(this, PlayerSheetsHelper.engineShortLabel(this, engine), Toast.LENGTH_SHORT).show()
            },
            onRequestStorage = { requestAllFilesAccess() },
            onRequestOverlay = { openOverlayPermissionSettings() },
            onRequestNotifications = { requestNotificationPermissionIfNeeded() }
        )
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

    private fun playVideo(
        uri: Uri,
        displayName: String,
        mimeType: String? = null,
        startPositionMs: Long = 0L,
        engineOverride: PlaybackPrefsStore.EnginePreference? = null
    ) {
        currentVideoUri = uri
        currentVideoName = displayName.ifBlank { displayNameFromUri(uri) }
        currentVideoMimeType = mimeType

        val engine = engineOverride ?: prefs.enginePreference
        if (engine == PlaybackPrefsStore.EnginePreference.CHROME) {
            openInChromeCustomTabs(uri)
            return
        }

        val initialDecoderMode = when (engine) {
            PlaybackPrefsStore.EnginePreference.FFMPEG -> AdaptivePlaybackSupport.DecoderMode.FFMPEG_PREFERRED
            PlaybackPrefsStore.EnginePreference.SOFTWARE -> AdaptivePlaybackSupport.DecoderMode.SOFTWARE_FALLBACK
            else -> AdaptivePlaybackSupport.DecoderMode.HARDWARE_FIRST
        }

        startExoPlayer(
            uri = uri,
            startPositionMs = startPositionMs,
            playWhenReady = true,
            mimeType = mimeType,
            overrideMode = initialDecoderMode,
            notifiedFallback = false
        )
    }

    @OptIn(UnstableApi::class)
    private fun startExoPlayer(
        uri: Uri,
        startPositionMs: Long,
        playWhenReady: Boolean,
        mimeType: String?,
        overrideMode: AdaptivePlaybackSupport.DecoderMode,
        notifiedFallback: Boolean
    ) {
        releasePlayer()

        isPlayerOpen = true
        mainShell.visibility = View.GONE
        playerContainer.visibility = View.VISIBLE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applySystemBarsAppearance(darkPlayer = true)
        tvPlayerVideoTitle.text = currentVideoName
        updatePlayerEngineBadge()
        playerView.resizeMode = currentResizeMode
        updateLoopIconUi()
        playerGestureController.resetAbRepeat()

        val mediaItem = MediaItem.Builder().setUri(uri).apply {
            if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
        }.build()

        val player = AdaptivePlaybackSupport.buildExoPlayer(
            context = this,
            mode = overrideMode,
            isPipWindow = false
        ).apply {
            repeatMode = if (isLoopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            setPlaybackSpeed(currentPlaybackSpeed)
            setMediaItem(mediaItem)
            if (startPositionMs > 0L) seekTo(startPositionMs)
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playerGestureController.updatePlayPauseIcon(isPlaying)
                    if (isPlaying) playerGestureController.scheduleAutoHide()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (AdaptivePlaybackSupport.isRecoverableDecoderError(error)) {
                        val nextMode = AdaptivePlaybackSupport.nextFallbackMode(overrideMode)
                        if (nextMode != null) {
                            val resumePos = currentPosition.coerceAtLeast(0L)
                            val shouldPlay = this@apply.playWhenReady
                            if (!notifiedFallback) {
                                Toast.makeText(this@MainActivity, R.string.toast_sw_fallback_auto, Toast.LENGTH_SHORT).show()
                            }
                            startExoPlayer(
                                uri = uri,
                                startPositionMs = resumePos,
                                playWhenReady = shouldPlay,
                                mimeType = mimeType,
                                overrideMode = nextMode,
                                notifiedFallback = true
                            )
                            return
                        }
                    }
                    val message = if (AdaptivePlaybackSupport.isRecoverableDecoderError(error)) {
                        getString(R.string.error_codec_exhausted)
                    } else {
                        getString(R.string.error_playback_failed, error.localizedMessage ?: error.errorCodeName)
                    }
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            })
            this.playWhenReady = playWhenReady
            prepare()
        }

        exoPlayer = player
        playerView.player = player
        playerGestureController.startTicker()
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
        if (currentTab == MainTab.FAVORITES) renderFavoritesTab() else videoAdapter.notifyDataSetChanged()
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
        val list = visibleLibraryVideos.ifEmpty { allLibraryVideos }
        if (list.isEmpty()) return
        val currentIdx = list.indexOfFirst { it.uri == currentVideoUri }
        val nextIdx = when {
            currentIdx < 0 -> 0
            else -> (currentIdx + delta + list.size) % list.size
        }
        saveCurrentPlaybackPosition()
        val next = list[nextIdx]
        playVideo(next.uri, next.displayName, next.mimeType, startPositionMs = 0L)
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
        PlayerSheetsHelper.showPlayerMoreSheet(
            activity = this,
            prefs = prefs,
            onSpeed = { openSpeedSheet() },
            onAspect = { openAspectSheet() },
            onRotation = { openRotationSheet() },
            onSubtitles = { PlayerSheetsHelper.showTrackSelectionSheet(this, exoPlayer, C.TRACK_TYPE_TEXT) },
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
            onInfo = {
                val uri = currentVideoUri ?: return@showPlayerMoreSheet
                PlayerSheetsHelper.showVideoInfoSheet(
                    activity = this,
                    uri = uri,
                    displayName = currentVideoName,
                    mimeType = currentVideoMimeType,
                    player = exoPlayer,
                    engineLabel = PlayerSheetsHelper.engineShortLabel(this, prefs.enginePreference)
                )
            }
        )
    }

    private fun openInChromeCustomTabs(uri: Uri) {
        exoPlayer?.pause()
        if (tryLaunchChromeIntentDispatcher(uri)) return

        ioScope.launch {
            val url = runCatching { localVideoServer.serveUri(uri) }.getOrElse {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, R.string.error_server_failed, Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                val parsedUri = Uri.parse(url)
                val customTabsIntent = CustomTabsIntent.Builder()
                    .setShowTitle(false)
                    .setUrlBarHidingEnabled(true)
                    .build()
                try {
                    Toast.makeText(this@MainActivity, R.string.toast_chrome_launched, Toast.LENGTH_SHORT).show()
                    customTabsIntent.launchUrl(this@MainActivity, parsedUri)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, R.string.toast_chrome_fallback, Toast.LENGTH_SHORT).show()
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, parsedUri)) }
                }
            }
        }
    }

    private fun tryLaunchChromeIntentDispatcher(uri: Uri): Boolean {
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        val mimeType = resolveVideoMimeType(uri)
        val baseIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val explicitIntent = Intent(baseIntent).apply {
            component = ComponentName(CHROME_PACKAGE, CHROME_INTENT_DISPATCHER)
        }
        val candidate = if (runCatching { packageManager.resolveActivity(explicitIntent, 0) != null }.getOrDefault(false)) {
            explicitIntent
        } else {
            Intent(baseIntent).apply { setPackage(CHROME_PACKAGE) }
        }
        if (!runCatching { packageManager.resolveActivity(candidate, 0) != null }.getOrDefault(false)) return false
        return try {
            runCatching { grantUriPermission(CHROME_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Toast.makeText(this, R.string.toast_chrome_content, Toast.LENGTH_SHORT).show()
            startActivity(candidate)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Chrome IntentDispatcher recusou URI; usando fallback HTTP", e)
            false
        }
    }

    private fun resolveVideoMimeType(uri: Uri): String {
        currentVideoMimeType?.takeIf { it.isNotBlank() }?.let { return it }
        VideoSignatureDetector.detect(contentResolver, uri)?.mimeType?.let { return it }
        val type = runCatching { contentResolver.getType(uri) }.getOrNull()
        if (!type.isNullOrBlank() && type != "application/octet-stream") return type
        val ext = MimeTypeMap.getFileExtensionFromUrl(uri.toString())
        val mapped = ext?.takeIf { it.isNotBlank() }?.let {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase(Locale.ROOT))
        }
        return mapped?.takeIf { it.isNotBlank() } ?: "video/mp4"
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
        playerView.player = null
        exoPlayer?.release()
        exoPlayer = null
    }

    companion object {
        private const val TAG = "MediaDocPlayer"
        private const val CHROME_PACKAGE = "com.android.chrome"
        private const val CHROME_INTENT_DISPATCHER = "com.google.android.apps.chrome.IntentDispatcher"
        const val ACTION_OPEN_FROM_PIP = "com.example.action.OPEN_FROM_PIP"
        const val EXTRA_RESUME_POS_MS = "extra_resume_pos_ms"
        const val EXTRA_MIME_TYPE_HINT = "extra_mime_type_hint"
    }
}
