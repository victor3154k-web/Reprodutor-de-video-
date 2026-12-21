package com.example

import android.Manifest
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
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
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Activity principal (Views/XML, sem Jetpack Compose) com 3 motores de reprodução:
 * 1. ExoPlayer (Hardware Nativo)
 * 2. ExoPlayer + FFmpeg (extensão preferencial + fallback para vídeos 2K pesados)
 * 3. Chrome Custom Tabs servido por um ServerSocket HTTP local (127.0.0.1) com Range 206.
 */
class MainActivity : ComponentActivity() {

    enum class PlaybackEngine {
        EXOPLAYER_HARDWARE,
        EXOPLAYER_FFMPEG,
        CHROME_CUSTOM_TABS
    }

    // Referências de Views
    private lateinit var emptyStateScroll: ScrollView
    private lateinit var emptyStateLayout: LinearLayout
    private lateinit var playerContainer: LinearLayout
    private lateinit var playerTopBar: HorizontalScrollView
    private lateinit var playerView: PlayerView

    private lateinit var cardEngineHw: LinearLayout
    private lateinit var ivCardHw: ImageView
    private lateinit var tvCardHwTitle: TextView

    private lateinit var cardEngineFfmpeg: LinearLayout
    private lateinit var ivCardFfmpeg: ImageView
    private lateinit var tvCardFfmpegTitle: TextView

    private lateinit var cardEngineChrome: LinearLayout
    private lateinit var ivCardChrome: ImageView
    private lateinit var tvCardChromeTitle: TextView

    private lateinit var chipEngineHw: LinearLayout
    private lateinit var ivChipHw: ImageView
    private lateinit var tvChipHw: TextView

    private lateinit var chipEngineFfmpeg: LinearLayout
    private lateinit var ivChipFfmpeg: ImageView
    private lateinit var tvChipFfmpeg: TextView

    private lateinit var chipEngineChrome: LinearLayout
    private lateinit var ivChipChrome: ImageView
    private lateinit var tvChipChrome: TextView

    private lateinit var btnEmptyLoop: LinearLayout
    private lateinit var ivEmptyLoopIcon: ImageView
    private lateinit var tvEmptyLoopLabel: TextView

    private lateinit var btnPlayerLoop: LinearLayout
    private lateinit var ivPlayerLoopIcon: ImageView
    private lateinit var tvPlayerLoopLabel: TextView

    private lateinit var btnSelectVideo: LinearLayout
    private lateinit var btnChangeVideo: LinearLayout
    private lateinit var btnOpenFileManager: LinearLayout
    private lateinit var btnPlayerFileManager: LinearLayout
    private lateinit var btnOverlayPermissionBanner: LinearLayout
    private lateinit var tvAppVersion: TextView
    private lateinit var fileManagerRoot: View
    private lateinit var fileManagerController: EmbeddedFileManagerController
    private lateinit var btnEmptyMultiPip: LinearLayout
    private lateinit var btnEmptyCloseAllPip: LinearLayout
    private lateinit var tvEmptyCloseAllPip: TextView
    private lateinit var btnFloatCurrentPip: LinearLayout
    private lateinit var btnPlayerMultiPip: LinearLayout
    private lateinit var btnCloseAllPip: LinearLayout
    private lateinit var tvCloseAllPip: TextView
    private lateinit var multiPipContainer: FrameLayout
    private lateinit var multiPipManager: MultiPipManager

    // Estado do player e da reprodução
    private var selectedEngine: PlaybackEngine = PlaybackEngine.EXOPLAYER_HARDWARE
    private var isLoopEnabled: Boolean = false
    private var isFullscreen: Boolean = false
    private var currentVideoUri: Uri? = null
    private var currentVideoMimeType: String? = null
    private var pendingExternalManagerForPip: Boolean = false
    private var pendingEmbeddedManagerForPip: Boolean = false
    private var exoPlayer: ExoPlayer? = null

    // Escopo dedicado de I/O para o servidor HTTP local (fallback do Custom Tabs)
    private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var localVideoServer: LocalHttpVideoServer

    // Contrato oficial do Photo Picker filtrado exclusivamente para vídeos (sem permissões manuais)
    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
            if (uri != null) {
                currentVideoUri = uri
                playWithSelectedEngine(uri, startPositionMs = 0L, playWhenReady = true)
            }
        }

    // Seletor múltiplo oficial de vídeos para abrir várias janelas PiP simultaneamente
    private val pickMultipleVideosLauncher =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris: List<Uri> ->
            if (uris.isNotEmpty()) {
                val preferFfmpeg = (selectedEngine == PlaybackEngine.EXOPLAYER_FFMPEG)
                openMultipleInPip(uris.map { it to null }, preferFfmpeg = preferFfmpeg)
            }
        }

    // Permissão de leitura para Android 10 ou inferior (gerenciador embutido)
    private val legacyStoragePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            fileManagerController.onPermissionUpdated()
        }

    // Permissão de notificações no Android 13+ para o serviço em primeiro plano Multi-PiP
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    // Retorno da tela de permissão "Sobrepor a outros apps" (SYSTEM_ALERT_WINDOW)
    private var pendingOverlayAction: (() -> Unit)? = null
    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val action = pendingOverlayAction
            pendingOverlayAction = null
            action?.invoke()
        }

    // Retorno da tela de acesso a todos os arquivos (MANAGE_EXTERNAL_STORAGE)
    private val allFilesPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            fileManagerController.onPermissionUpdated()
        }

    // Seletor universal para abrir outros gerenciadores de arquivos instalados (aceita */* e múltiplos)
    private val openExternalFileManagerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val targetMultiPip = pendingExternalManagerForPip
            pendingExternalManagerForPip = false
            val data = result.data ?: return@registerForActivityResult

            val uris = buildList {
                val clip = data.clipData
                if (clip != null && clip.itemCount > 0) {
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i).uri?.let { add(it) }
                    }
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
                        contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                }
            }

            if (targetMultiPip) {
                inspectAndOpenInMultiPip(uris)
            } else {
                inspectAndPlayUri(uris.first(), hintMimeType = null, showDetectionToast = true)
            }
        }

    // Intercepta o botão Voltar para sair da tela cheia ou navegar no gerenciador embutido
    private val backPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                isFullscreen -> setFullscreen(false)
                ::fileManagerController.isInitialized && fileManagerController.isVisible() -> {
                    fileManagerController.navigateBack()
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        localVideoServer = LocalHttpVideoServer(contentResolver, serverScope)

        bindViews()
        tvAppVersion.text = getString(R.string.app_version_format, BuildConfig.VERSION_NAME)
        multiPipManager = MultiPipManager(this, multiPipContainer) {
            updatePipCountUi(totalPipCount())
        }
        fileManagerController = EmbeddedFileManagerController(
            context = this,
            rootView = fileManagerRoot,
            scope = serverScope,
            onRequestAllFilesPermission = { requestAllFilesAccess() },
            onRequestOpenExternal = { openExternalFileManager(forMultiPip = pendingEmbeddedManagerForPip) },
            onOpenVideo = { uri, detectedMime, _ ->
                if (pendingEmbeddedManagerForPip) {
                    openMultipleInPip(
                        items = listOf(uri to detectedMime),
                        preferFfmpeg = (selectedEngine == PlaybackEngine.EXOPLAYER_FFMPEG)
                    )
                } else {
                    fileManagerController.close()
                    currentVideoUri = uri
                    currentVideoMimeType = detectedMime
                    playWithSelectedEngine(uri, startPositionMs = 0L, playWhenReady = true, mimeType = detectedMime)
                }
            },
            onOpenVideoInPip = { uri, detectedMime, _ ->
                openMultipleInPip(
                    items = listOf(uri to detectedMime),
                    preferFfmpeg = (selectedEngine == PlaybackEngine.EXOPLAYER_FFMPEG)
                )
            },
            onVisibilityChanged = { updateBackPressedEnabled() }
        )
        setupWindowInsets()
        onBackPressedDispatcher.addCallback(this, backPressedCallback)

        // Mantém o contador de PiPs sincronizado com o serviço de segundo plano
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                MultiPipOverlayService.windowCountFlow.collect {
                    updatePipCountUi(totalPipCount())
                }
            }
        }

        // Conecta o botão de tela cheia nativo do PlayerView à função centralizada
        playerView.setFullscreenButtonClickListener { enabled ->
            setFullscreen(enabled)
        }

        // Restaura barras do sistema no estado inicial
        setFullscreen(false)
        updateEngineSelectionUi()
        updateLoopUi()
        updatePipCountUi(totalPipCount())
        updateOverlayPermissionUi()

        bindListeners()

        // Trata vídeos recebidos via ACTION_VIEW ou ACTION_SEND ao abrir o app
        handleIncomingIntent(intent)

        // Solicita de forma amigável a permissão "Sobrepor a outros apps" na primeira abertura
        if (intent?.action == Intent.ACTION_MAIN) {
            maybePromptOverlayPermissionOnLaunch()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::fileManagerController.isInitialized) {
            fileManagerController.onPermissionUpdated()
        }
        if (::btnOverlayPermissionBanner.isInitialized) {
            val wasVisible = btnOverlayPermissionBanner.visibility == View.VISIBLE
            updateOverlayPermissionUi()
            if (wasVisible && MultiPipOverlayService.canDrawOverlays(this)) {
                Toast.makeText(this, R.string.toast_overlay_granted, Toast.LENGTH_SHORT).show()
            }
        }
        updatePipCountUi(totalPipCount())
    }

    private fun updateOverlayPermissionUi() {
        val granted = MultiPipOverlayService.canDrawOverlays(this)
        btnOverlayPermissionBanner.visibility = if (granted) View.GONE else View.VISIBLE
    }

    private fun openOverlayPermissionSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            runCatching {
                overlayPermissionLauncher.launch(intent)
            }.onFailure {
                Toast.makeText(this, R.string.toast_overlay_permission_needed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun maybePromptOverlayPermissionOnLaunch() {
        if (MultiPipOverlayService.canDrawOverlays(this)) return
        val prefs = getSharedPreferences(PREFS_APP, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_OVERLAY_PROMPT_SHOWN, false)) return
        prefs.edit().putBoolean(KEY_OVERLAY_PROMPT_SHOWN, true).apply()

        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.overlay_dialog_title)
            .setMessage(R.string.overlay_dialog_desc)
            .setPositiveButton(R.string.overlay_dialog_allow) { _, _ ->
                openOverlayPermissionSettings()
            }
            .setNegativeButton(R.string.overlay_dialog_later, null)
            .show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onPause() {
        exoPlayer?.pause()
        // PiPs em overlay (MultiPipOverlayService) continuam ativos em segundo plano!
        multiPipManager.pauseAll()
        super.onPause()
    }

    override fun onDestroy() {
        releasePlayer()
        // Não encerra MultiPipOverlayService aqui para manter os PiPs ativos fora do app
        multiPipManager.closeAll()
        localVideoServer.stop()
        serverScope.cancel()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }

    private fun bindViews() {
        emptyStateScroll = findViewById(R.id.emptyStateScroll)
        emptyStateLayout = findViewById(R.id.emptyStateLayout)
        playerContainer = findViewById(R.id.playerContainer)
        playerTopBar = findViewById(R.id.playerTopBar)
        playerView = findViewById(R.id.playerView)

        cardEngineHw = findViewById(R.id.cardEngineHw)
        ivCardHw = findViewById(R.id.ivCardHw)
        tvCardHwTitle = findViewById(R.id.tvCardHwTitle)

        cardEngineFfmpeg = findViewById(R.id.cardEngineFfmpeg)
        ivCardFfmpeg = findViewById(R.id.ivCardFfmpeg)
        tvCardFfmpegTitle = findViewById(R.id.tvCardFfmpegTitle)

        cardEngineChrome = findViewById(R.id.cardEngineChrome)
        ivCardChrome = findViewById(R.id.ivCardChrome)
        tvCardChromeTitle = findViewById(R.id.tvCardChromeTitle)

        chipEngineHw = findViewById(R.id.chipEngineHw)
        ivChipHw = findViewById(R.id.ivChipHw)
        tvChipHw = findViewById(R.id.tvChipHw)

        chipEngineFfmpeg = findViewById(R.id.chipEngineFfmpeg)
        ivChipFfmpeg = findViewById(R.id.ivChipFfmpeg)
        tvChipFfmpeg = findViewById(R.id.tvChipFfmpeg)

        chipEngineChrome = findViewById(R.id.chipEngineChrome)
        ivChipChrome = findViewById(R.id.ivChipChrome)
        tvChipChrome = findViewById(R.id.tvChipChrome)

        btnEmptyLoop = findViewById(R.id.btnEmptyLoop)
        ivEmptyLoopIcon = findViewById(R.id.ivEmptyLoopIcon)
        tvEmptyLoopLabel = findViewById(R.id.tvEmptyLoopLabel)

        btnPlayerLoop = findViewById(R.id.btnPlayerLoop)
        ivPlayerLoopIcon = findViewById(R.id.ivPlayerLoopIcon)
        tvPlayerLoopLabel = findViewById(R.id.tvPlayerLoopLabel)

        btnSelectVideo = findViewById(R.id.btnSelectVideo)
        btnChangeVideo = findViewById(R.id.btnChangeVideo)
        btnOpenFileManager = findViewById(R.id.btnOpenFileManager)
        btnPlayerFileManager = findViewById(R.id.btnPlayerFileManager)
        btnOverlayPermissionBanner = findViewById(R.id.btnOverlayPermissionBanner)
        tvAppVersion = findViewById(R.id.tvAppVersion)
        fileManagerRoot = findViewById(R.id.fileManagerRoot)
        btnEmptyMultiPip = findViewById(R.id.btnEmptyMultiPip)
        btnEmptyCloseAllPip = findViewById(R.id.btnEmptyCloseAllPip)
        tvEmptyCloseAllPip = findViewById(R.id.tvEmptyCloseAllPip)
        btnFloatCurrentPip = findViewById(R.id.btnFloatCurrentPip)
        btnPlayerMultiPip = findViewById(R.id.btnPlayerMultiPip)
        btnCloseAllPip = findViewById(R.id.btnCloseAllPip)
        tvCloseAllPip = findViewById(R.id.tvCloseAllPip)
        multiPipContainer = findViewById(R.id.multiPipContainer)
    }

    private fun bindListeners() {
        // Cards da tela inicial: apenas selecionam o motor desejado antes de abrir o vídeo
        cardEngineHw.setOnClickListener { selectEngine(PlaybackEngine.EXOPLAYER_HARDWARE, autoSwitch = false) }
        cardEngineFfmpeg.setOnClickListener { selectEngine(PlaybackEngine.EXOPLAYER_FFMPEG, autoSwitch = false) }
        cardEngineChrome.setOnClickListener { selectEngine(PlaybackEngine.CHROME_CUSTOM_TABS, autoSwitch = false) }

        // Chips da barra do player: alternam o motor imediatamente mantendo a posição
        chipEngineHw.setOnClickListener { selectEngine(PlaybackEngine.EXOPLAYER_HARDWARE, autoSwitch = true) }
        chipEngineFfmpeg.setOnClickListener { selectEngine(PlaybackEngine.EXOPLAYER_FFMPEG, autoSwitch = true) }
        chipEngineChrome.setOnClickListener { selectEngine(PlaybackEngine.CHROME_CUSTOM_TABS, autoSwitch = true) }

        btnEmptyLoop.setOnClickListener { toggleLoop() }
        btnPlayerLoop.setOnClickListener { toggleLoop() }

        btnSelectVideo.setOnClickListener { showVideoSourceChooser(isMultiPip = false) }
        btnChangeVideo.setOnClickListener { showVideoSourceChooser(isMultiPip = false) }
        btnOpenFileManager.setOnClickListener { openEmbeddedFileManager(forMultiPip = false) }
        btnPlayerFileManager.setOnClickListener { openEmbeddedFileManager(forMultiPip = false) }
        btnOverlayPermissionBanner.setOnClickListener { openOverlayPermissionSettings() }
        btnEmptyMultiPip.setOnClickListener { showVideoSourceChooser(isMultiPip = true) }
        btnPlayerMultiPip.setOnClickListener { showVideoSourceChooser(isMultiPip = true) }
        btnFloatCurrentPip.setOnClickListener { floatCurrentVideoToPip() }
        btnEmptyCloseAllPip.setOnClickListener { closeAllPipWindows() }
        btnCloseAllPip.setOnClickListener { closeAllPipWindows() }
    }

    /**
     * Aplica espaçamento de segurança para status bar, barra de navegação e cutouts.
     */
    private fun setupWindowInsets() {
        val baseEmptyLeft = emptyStateLayout.paddingLeft
        val baseEmptyTop = emptyStateLayout.paddingTop
        val baseEmptyRight = emptyStateLayout.paddingRight
        val baseEmptyBottom = emptyStateLayout.paddingBottom

        val baseTopBarLeft = playerTopBar.paddingLeft
        val baseTopBarTop = playerTopBar.paddingTop
        val baseTopBarRight = playerTopBar.paddingRight

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootContainer)) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            emptyStateLayout.updatePadding(
                left = baseEmptyLeft + bars.left,
                top = baseEmptyTop + bars.top,
                right = baseEmptyRight + bars.right,
                bottom = baseEmptyBottom + bars.bottom
            )
            fileManagerRoot.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = bars.bottom
            )
            if (!isFullscreen) {
                playerTopBar.updatePadding(
                    left = baseTopBarLeft + bars.left,
                    top = baseTopBarTop + bars.top,
                    right = baseTopBarRight + bars.right
                )
            }
            multiPipManager.updateSafeInsets(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun openVideoPicker() {
        try {
            pickVideoLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
            )
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "Photo Picker indisponível", e)
            Toast.makeText(this, R.string.error_picker_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Diálogo unificado para Selecionar vídeo e Multi-PiP, mantendo "Outros apps"
     * e o gerenciador embutido organizados dentro do fluxo de escolha.
     */
    private fun showVideoSourceChooser(isMultiPip: Boolean) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val contentView = layoutInflater.inflate(R.layout.dialog_source_chooser, null)
        dialog.setContentView(contentView)

        val tvTitle = contentView.findViewById<TextView>(R.id.tvChooserTitle)
        val tvSubtitle = contentView.findViewById<TextView>(R.id.tvChooserSubtitle)
        val tvGalleryDesc = contentView.findViewById<TextView>(R.id.tvOptionGalleryDesc)
        val tvExternalDesc = contentView.findViewById<TextView>(R.id.tvOptionExternalDesc)
        val btnClose = contentView.findViewById<ImageButton>(R.id.btnChooserClose)
        val optGallery = contentView.findViewById<View>(R.id.optionSourceGallery)
        val optEmbedded = contentView.findViewById<View>(R.id.optionSourceEmbedded)
        val optExternal = contentView.findViewById<View>(R.id.optionSourceExternal)

        if (isMultiPip) {
            tvTitle.setText(R.string.source_title_multi_pip)
            tvSubtitle.setText(R.string.source_subtitle_multi_pip)
            tvGalleryDesc.setText(R.string.source_gallery_desc_multi)
            tvExternalDesc.setText(R.string.source_external_desc_multi)
        } else {
            tvTitle.setText(R.string.source_title_single)
            tvSubtitle.setText(R.string.source_subtitle_single)
            tvGalleryDesc.setText(R.string.source_gallery_desc_single)
            tvExternalDesc.setText(R.string.source_external_desc_single)
        }

        btnClose.setOnClickListener { dialog.dismiss() }
        optGallery.setOnClickListener {
            dialog.dismiss()
            if (isMultiPip) openMultiPipPicker() else openVideoPicker()
        }
        optEmbedded.setOnClickListener {
            dialog.dismiss()
            openEmbeddedFileManager(forMultiPip = isMultiPip)
        }
        optExternal.setOnClickListener {
            dialog.dismiss()
            openExternalFileManager(forMultiPip = isMultiPip)
        }

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            val width = (resources.displayMetrics.widthPixels * 0.90f)
                .toInt()
                .coerceAtMost((420 * resources.displayMetrics.density).toInt())
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    private fun openEmbeddedFileManager(forMultiPip: Boolean) {
        pendingEmbeddedManagerForPip = forMultiPip
        if (isFullscreen) setFullscreen(false)
        fileManagerController.open()
    }

    private fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appIntent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            try {
                allFilesPermissionLauncher.launch(appIntent)
            } catch (_: ActivityNotFoundException) {
                val fallbackIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                runCatching {
                    allFilesPermissionLauncher.launch(fallbackIntent)
                }.onFailure {
                    Toast.makeText(this, R.string.error_external_manager_unavailable, Toast.LENGTH_LONG).show()
                }
            }
        } else {
            legacyStoragePermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    /**
     * Abre outros gerenciadores de arquivos instalados no dispositivo (ACTION_GET_CONTENT com * / *),
     * permitindo selecionar vídeos mesmo com extensões alteradas (.bin, .dat, sem extensão).
     */
    private fun openExternalFileManager(forMultiPip: Boolean) {
        pendingExternalManagerForPip = forMultiPip
        val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (forMultiPip) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        val chooser = Intent.createChooser(
            getContentIntent,
            getString(R.string.chooser_external_manager)
        )
        try {
            openExternalFileManagerLauncher.launch(chooser)
        } catch (_: ActivityNotFoundException) {
            val openDocIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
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

    private fun inspectAndOpenInMultiPip(uris: List<Uri>) {
        serverScope.launch {
            val resolvedItems = uris.map { uri ->
                val detected = VideoSignatureDetector.detect(contentResolver, uri)
                uri to detected?.mimeType
            }
            withContext(Dispatchers.Main) {
                val preferFfmpeg = (selectedEngine == PlaybackEngine.EXOPLAYER_FFMPEG)
                openMultipleInPip(resolvedItems, preferFfmpeg = preferFfmpeg)
            }
        }
    }

    /**
     * Abre vídeos em Multi-PiP usando o serviço de overlay em primeiro plano (continua ativo
     * mesmo com o app em segundo plano). Se a permissão "Sobrepor a outros apps" ainda não estiver
     * concedida, abre a tela do sistema e mantém fallback imediato dentro do app.
     */
    private fun openMultipleInPip(
        items: List<Pair<Uri, String?>>,
        preferFfmpeg: Boolean,
        startPositionMs: Long = 0L,
        loopEnabled: Boolean = true,
        playWhenReady: Boolean = true,
        startMutedFirst: Boolean = false
    ) {
        if (items.isEmpty()) return

        if (MultiPipOverlayService.canDrawOverlays(this)) {
            requestNotificationPermissionIfNeeded()
            items.forEachIndexed { idx, (uri, mime) ->
                val muted = if (idx == 0 && startMutedFirst) true
                else (MultiPipOverlayService.windowCountFlow.value > 0 || idx > 0)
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
            val msg = if (items.size == 1) {
                getString(R.string.toast_pip_added)
            } else {
                getString(R.string.toast_multi_pip_added, items.size)
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }

        // Sem permissão de overlay ainda: pede ao usuário e, se voltar com permissão, abre em overlay
        Toast.makeText(this, R.string.toast_overlay_permission_needed, Toast.LENGTH_LONG).show()
        pendingOverlayAction = {
            if (MultiPipOverlayService.canDrawOverlays(this)) {
                openMultipleInPip(items, preferFfmpeg, startPositionMs, loopEnabled, playWhenReady, startMutedFirst)
            } else {
                openInAppFallbackPip(items, preferFfmpeg, startPositionMs, loopEnabled, playWhenReady)
            }
        }
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        } else null

        if (intent != null) {
            runCatching {
                overlayPermissionLauncher.launch(intent)
            }.onFailure {
                pendingOverlayAction = null
                openInAppFallbackPip(items, preferFfmpeg, startPositionMs, loopEnabled, playWhenReady)
            }
        } else {
            pendingOverlayAction = null
            openInAppFallbackPip(items, preferFfmpeg, startPositionMs, loopEnabled, playWhenReady)
        }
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
        val msg = if (items.size == 1) {
            getString(R.string.toast_pip_added)
        } else {
            getString(R.string.toast_multi_pip_added, items.size)
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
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

    private fun totalPipCount(): Int {
        val overlayCount = MultiPipOverlayService.windowCountFlow.value
        val inAppCount = if (::multiPipManager.isInitialized) multiPipManager.windowCount() else 0
        return overlayCount + inAppCount
    }

    private fun closeAllPipWindows() {
        MultiPipOverlayService.closeAll(this)
        multiPipManager.closeAll()
        updatePipCountUi(0)
    }

    private fun openMultiPipPicker() {
        try {
            pickMultipleVideosLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
            )
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "Seletor múltiplo indisponível", e)
            Toast.makeText(this, R.string.error_picker_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun updateBackPressedEnabled() {
        backPressedCallback.isEnabled =
            isFullscreen || (::fileManagerController.isInitialized && fileManagerController.isVisible())
    }

    /**
     * Destaca o vídeo em reprodução no player principal para uma janela flutuante PiP,
     * mantendo posição, loop e estado de reprodução.
     */
    private fun floatCurrentVideoToPip() {
        val uri = currentVideoUri ?: return
        val resumePos = exoPlayer?.currentPosition ?: 0L
        val wasPlaying = exoPlayer?.isPlaying ?: true
        val preferFfmpeg = (selectedEngine == PlaybackEngine.EXOPLAYER_FFMPEG)

        if (isFullscreen) {
            setFullscreen(false)
        }

        // Pausa o player principal para não duplicar áudio ao destacar para PiP
        exoPlayer?.pause()

        openMultipleInPip(
            items = listOf(uri to currentVideoMimeType),
            preferFfmpeg = preferFfmpeg,
            startPositionMs = resumePos,
            loopEnabled = isLoopEnabled,
            playWhenReady = wasPlaying,
            startMutedFirst = false
        )
    }

    private fun updatePipCountUi(count: Int) {
        val visible = if (count > 0) View.VISIBLE else View.GONE
        val label = getString(R.string.close_all_pip, count)
        btnEmptyCloseAllPip.visibility = visible
        tvEmptyCloseAllPip.text = label
        btnCloseAllPip.visibility = visible
        tvCloseAllPip.text = label
        if (count == 0 && exoPlayer == null) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return

        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(
                intent,
                Intent.EXTRA_STREAM,
                Uri::class.java
            )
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

    /**
     * Lê os bytes iniciais (assinatura binária) do arquivo em background para detectar o tipo real
     * de vídeo antes de iniciar a reprodução, mesmo sem extensão .mp4.
     */
    private fun inspectAndPlayUri(uri: Uri, hintMimeType: String?, showDetectionToast: Boolean) {
        serverScope.launch {
            val detected = VideoSignatureDetector.detect(contentResolver, uri)
            val resolvedMime = detected?.mimeType ?: hintMimeType?.takeIf {
                it.startsWith("video/", ignoreCase = true)
            }
            withContext(Dispatchers.Main) {
                if (showDetectionToast) {
                    if (detected != null) {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.toast_binary_detected, "${detected.formatLabel} (${detected.signatureDetail})"),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else if (resolvedMime == null) {
                        Toast.makeText(
                            this@MainActivity,
                            R.string.toast_binary_unrecognized,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                if (::fileManagerController.isInitialized && fileManagerController.isVisible()) {
                    fileManagerController.close()
                }
                currentVideoUri = uri
                currentVideoMimeType = resolvedMime
                playWithSelectedEngine(uri, startPositionMs = 0L, playWhenReady = true, mimeType = resolvedMime)
            }
        }
    }

    private fun selectEngine(engine: PlaybackEngine, autoSwitch: Boolean) {
        val changed = selectedEngine != engine
        selectedEngine = engine
        updateEngineSelectionUi()

        val activeUri = currentVideoUri
        if (autoSwitch && activeUri != null) {
            if (!changed && engine != PlaybackEngine.CHROME_CUSTOM_TABS) return
            val resumePos = exoPlayer?.currentPosition ?: 0L
            val wasPlaying = exoPlayer?.playWhenReady ?: true
            playWithSelectedEngine(
                activeUri,
                startPositionMs = resumePos,
                playWhenReady = wasPlaying,
                mimeType = currentVideoMimeType
            )
        }
    }

    private fun playWithSelectedEngine(
        uri: Uri,
        startPositionMs: Long,
        playWhenReady: Boolean,
        mimeType: String? = currentVideoMimeType
    ) {
        when (selectedEngine) {
            PlaybackEngine.EXOPLAYER_HARDWARE -> {
                startExoPlayer(uri, useFfmpegPreferred = false, startPositionMs, playWhenReady, mimeType)
                Toast.makeText(this, R.string.toast_engine_hw, Toast.LENGTH_SHORT).show()
            }
            PlaybackEngine.EXOPLAYER_FFMPEG -> {
                startExoPlayer(uri, useFfmpegPreferred = true, startPositionMs, playWhenReady, mimeType)
                Toast.makeText(this, R.string.toast_engine_ffmpeg, Toast.LENGTH_SHORT).show()
            }
            PlaybackEngine.CHROME_CUSTOM_TABS -> {
                openInChromeCustomTabs(uri)
            }
        }
    }

    /**
     * Inicializa o ExoPlayer com fallback automático para software (`c2.android.*` / `OMX.google.*` +
     * formato relaxado) caso o decodificador de hardware retorne `NO_EXCEEDS_CAPABILITIES`.
     */
    @OptIn(UnstableApi::class)
    private fun startExoPlayer(
        uri: Uri,
        useFfmpegPreferred: Boolean,
        startPositionMs: Long,
        playWhenReady: Boolean,
        mimeType: String? = null,
        overrideMode: AdaptivePlaybackSupport.DecoderMode? = null,
        notifiedFallback: Boolean = false
    ) {
        releasePlayer()

        emptyStateScroll.visibility = View.GONE
        playerContainer.visibility = View.VISIBLE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val decoderMode = overrideMode ?: AdaptivePlaybackSupport.initialMode(useFfmpegPreferred)
        val mediaItem = MediaItem.Builder().setUri(uri).apply {
            if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
        }.build()

        val player = AdaptivePlaybackSupport.buildExoPlayer(
            context = this,
            mode = decoderMode,
            isPipWindow = false
        ).apply {
            repeatMode = if (isLoopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            setMediaItem(mediaItem)
            if (startPositionMs > 0L) {
                seekTo(startPositionMs)
            }
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if (AdaptivePlaybackSupport.isRecoverableDecoderError(error)) {
                        val nextMode = AdaptivePlaybackSupport.nextFallbackMode(decoderMode)
                        if (nextMode != null) {
                            val resumePos = currentPosition.coerceAtLeast(0L)
                            val shouldPlay = this@apply.playWhenReady
                            Log.w(
                                TAG,
                                "Player principal: erro de codec (${error.errorCodeName}); " +
                                    "alternando $decoderMode -> $nextMode"
                            )
                            if (!notifiedFallback) {
                                Toast.makeText(
                                    this@MainActivity,
                                    R.string.toast_sw_fallback_auto,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            startExoPlayer(
                                uri = uri,
                                useFfmpegPreferred = useFfmpegPreferred,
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
                    Log.e(TAG, "Erro definitivo ExoPlayer: ${error.message}", error)
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            })
            this.playWhenReady = playWhenReady
            prepare()
        }

        exoPlayer = player
        playerView.player = player
        updateLoopUi()
    }

    /**
     * Abre o vídeo no motor do Google Chrome com prioridade para o caminho nativo mais rápido:
     * 1. IntentDispatcher do Chrome (`content://` + FLAG_GRANT_READ_URI_PERMISSION) — ZERO servidor HTTP,
     *    leitura direta pelo ContentUriDataSource do Chrome com seek instantâneo.
     * 2. Fallback automático para Custom Tabs + LocalHttpVideoServer caso o Chrome não esteja instalado
     *    ou recuse a URI direta.
     */
    private fun openInChromeCustomTabs(uri: Uri) {
        exoPlayer?.pause()
        if (isFullscreen) {
            setFullscreen(false)
        }

        if (tryLaunchChromeIntentDispatcher(uri)) {
            return
        }

        // Fallback via Custom Tabs + ServerSocket local otimizado (1 MB pool + cache LRU 16 MB)
        serverScope.launch {
            val url = runCatching {
                localVideoServer.serveUri(uri)
            }.getOrElse { error ->
                Log.e(TAG, "Falha ao iniciar ServerSocket local", error)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        R.string.error_server_failed,
                        Toast.LENGTH_LONG
                    ).show()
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
                    Toast.makeText(
                        this@MainActivity,
                        R.string.toast_chrome_launched,
                        Toast.LENGTH_SHORT
                    ).show()
                    customTabsIntent.launchUrl(this@MainActivity, parsedUri)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(
                        this@MainActivity,
                        R.string.toast_chrome_fallback,
                        Toast.LENGTH_SHORT
                    ).show()
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, parsedUri))
                    }.onFailure {
                        Toast.makeText(
                            this@MainActivity,
                            R.string.error_server_failed,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    /**
     * Tenta despachar diretamente a URI content:// ao IntentDispatcher nativo do Google Chrome,
     * reproduzindo o vídeo pelo leitor C++ direto do Chrome sem passar por HTTP/loopback.
     */
    private fun tryLaunchChromeIntentDispatcher(uri: Uri): Boolean {
        if (!uri.scheme.equals("content", ignoreCase = true)) return false

        val mimeType = resolveVideoMimeType(uri)
        val baseIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            // ClipData garante propagação da permissão temporária de leitura em todas as versões do Android
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
        }

        // Tenta primeiro o componente exato com.google.android.apps.chrome.IntentDispatcher
        val explicitIntent = Intent(baseIntent).apply {
            component = ComponentName(
                CHROME_PACKAGE,
                CHROME_INTENT_DISPATCHER
            )
        }
        val canHandleExplicit = runCatching {
            packageManager.resolveActivity(explicitIntent, 0) != null
        }.getOrDefault(false)

        val candidate = if (canHandleExplicit) {
            explicitIntent
        } else {
            Intent(baseIntent).apply { setPackage(CHROME_PACKAGE) }
        }

        val resolved = runCatching {
            packageManager.resolveActivity(candidate, 0) != null
        }.getOrDefault(false)
        if (!resolved) return false

        return try {
            runCatching {
                grantUriPermission(CHROME_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Toast.makeText(this, R.string.toast_chrome_content, Toast.LENGTH_SHORT).show()
            startActivity(candidate)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Chrome IntentDispatcher recusou a URI; usando fallback HTTP", e)
            false
        }
    }

    private fun resolveVideoMimeType(uri: Uri): String {
        currentVideoMimeType?.takeIf { it.isNotBlank() }?.let { return it }
        VideoSignatureDetector.detect(contentResolver, uri)?.mimeType?.let { return it }
        val type = runCatching { contentResolver.getType(uri) }.getOrNull()
        if (!type.isNullOrBlank() && type != "application/octet-stream") {
            return type
        }
        val extension = MimeTypeMap.getFileExtensionFromUrl(uri.toString())
        val mapped = extension?.takeIf { it.isNotBlank() }?.let {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase(Locale.ROOT))
        }
        return if (!mapped.isNullOrBlank()) mapped else "video/mp4"
    }

    private fun toggleLoop() {
        isLoopEnabled = !isLoopEnabled
        exoPlayer?.repeatMode = if (isLoopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        updateLoopUi()

        val messageRes = if (isLoopEnabled) R.string.toast_loop_enabled else R.string.toast_loop_disabled
        Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
    }

    private fun updateEngineSelectionUi() {
        val activeColor = ContextCompat.getColor(this, R.color.accent_cyan)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_primary)

        // Cards na tela inicial
        applyCardState(
            cardEngineHw, ivCardHw, tvCardHwTitle,
            selected = selectedEngine == PlaybackEngine.EXOPLAYER_HARDWARE,
            activeColor, inactiveColor
        )
        applyCardState(
            cardEngineFfmpeg, ivCardFfmpeg, tvCardFfmpegTitle,
            selected = selectedEngine == PlaybackEngine.EXOPLAYER_FFMPEG,
            activeColor, inactiveColor
        )
        applyCardState(
            cardEngineChrome, ivCardChrome, tvCardChromeTitle,
            selected = selectedEngine == PlaybackEngine.CHROME_CUSTOM_TABS,
            activeColor, inactiveColor
        )

        // Chips na barra superior do player
        applyChipState(
            chipEngineHw, ivChipHw, tvChipHw,
            selected = selectedEngine == PlaybackEngine.EXOPLAYER_HARDWARE,
            activeColor, inactiveColor
        )
        applyChipState(
            chipEngineFfmpeg, ivChipFfmpeg, tvChipFfmpeg,
            selected = selectedEngine == PlaybackEngine.EXOPLAYER_FFMPEG,
            activeColor, inactiveColor
        )
        applyChipState(
            chipEngineChrome, ivChipChrome, tvChipChrome,
            selected = selectedEngine == PlaybackEngine.CHROME_CUSTOM_TABS,
            activeColor, inactiveColor
        )
    }

    private fun applyCardState(
        card: LinearLayout,
        icon: ImageView,
        title: TextView,
        selected: Boolean,
        activeColor: Int,
        inactiveColor: Int
    ) {
        val color = if (selected) activeColor else inactiveColor
        card.setBackgroundResource(
            if (selected) R.drawable.bg_engine_card_selected else R.drawable.bg_engine_card
        )
        card.isSelected = selected
        icon.setColorFilter(color)
        title.setTextColor(color)
    }

    private fun applyChipState(
        chip: LinearLayout,
        icon: ImageView,
        label: TextView,
        selected: Boolean,
        activeColor: Int,
        inactiveColor: Int
    ) {
        val color = if (selected) activeColor else inactiveColor
        chip.setBackgroundResource(
            if (selected) R.drawable.bg_control_pill_active else R.drawable.bg_floating_pill
        )
        chip.isSelected = selected
        icon.setColorFilter(color)
        label.setTextColor(color)
    }

    private fun updateLoopUi() {
        val activeColor = ContextCompat.getColor(
            this,
            if (isLoopEnabled) R.color.accent_cyan else R.color.text_primary
        )
        val bgRes = if (isLoopEnabled) R.drawable.bg_control_pill_active else R.drawable.bg_floating_pill
        val textRes = if (isLoopEnabled) R.string.loop_on else R.string.loop_off

        btnEmptyLoop.setBackgroundResource(bgRes)
        btnEmptyLoop.isSelected = isLoopEnabled
        ivEmptyLoopIcon.setColorFilter(activeColor)
        tvEmptyLoopLabel.setTextColor(activeColor)
        tvEmptyLoopLabel.setText(textRes)

        btnPlayerLoop.setBackgroundResource(bgRes)
        btnPlayerLoop.isSelected = isLoopEnabled
        ivPlayerLoopIcon.setColorFilter(activeColor)
        tvPlayerLoopLabel.setTextColor(activeColor)
        tvPlayerLoopLabel.setText(textRes)
    }

    /**
     * Centraliza o controle de tela cheia imersiva com AndroidX WindowInsets.
     * Em tela cheia, oculta status bar, navigation bar e controles superiores da Activity.
     */
    @OptIn(UnstableApi::class)
    private fun setFullscreen(enabled: Boolean) {
        isFullscreen = enabled
        updateBackPressedEnabled()
        playerView.setFullscreenButtonState(enabled)

        WindowCompat.setDecorFitsSystemWindows(window, !enabled)
        val controller = WindowInsetsControllerCompat(window, window.decorView)

        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            playerTopBar.visibility = View.GONE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            playerTopBar.visibility = View.VISIBLE
        }
    }

    private fun releasePlayer() {
        playerView.player = null
        exoPlayer?.release()
        exoPlayer = null
    }

    companion object {
        private const val TAG = "MediaDocPlayer"
        private const val PREFS_APP = "mediadoc_app_prefs"
        private const val KEY_OVERLAY_PROMPT_SHOWN = "overlay_prompt_shown"
        private const val CHROME_PACKAGE = "com.android.chrome"
        private const val CHROME_INTENT_DISPATCHER = "com.google.android.apps.chrome.IntentDispatcher"
    }
}

/**
 * Servidor HTTP local otimizado baseado apenas em java.net.ServerSocket (sem libs externas).
 * - Cache de metadados (MIME, tamanho, ETag) + um único FileChannel aberto por vídeo (pread).
 * - Buffer aumentado para 1 MB (1_048_576 bytes) com pool reutilizável (sem pressão no GC).
 * - Cache LRU em memória de blocos de 1 MB (até 16 MB, limitado pela RAM do app) para seeks
 *   e metadados (moov atom) instantâneos.
 * - Sem corte artificial em 4 MB nas requisições Range abertas (evita pausas em vídeos 2K).
 * - Connection: close para eliminar bloqueio de fila (head-of-line) ao arrastar a barra rápido.
 */
internal class LocalHttpVideoServer(
    private val contentResolver: ContentResolver,
    private val scope: CoroutineScope
) {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var activeSession: VideoSession? = null

    @Volatile
    private var running: Boolean = false

    private val lock = Any()
    private val versionCounter = AtomicLong(0L)
    private val bufferPool = ArrayDeque<ByteBuffer>()
    private val poolLock = Any()

    private fun acquireBuffer(): ByteBuffer {
        synchronized(poolLock) {
            if (bufferPool.isNotEmpty()) return bufferPool.removeFirst()
        }
        return ByteBuffer.allocate(STREAM_BUFFER_SIZE)
    }

    private fun releaseBuffer(buffer: ByteBuffer) {
        synchronized(poolLock) {
            if (bufferPool.size < MAX_POOLED_BUFFERS) {
                bufferPool.addLast(buffer)
            }
        }
    }

    /**
     * Prepara a sessão do vídeo (MIME, tamanho, ETag e FileChannel único), inicia o
     * ServerSocket se necessário e retorna a URL local versionada.
     */
    fun serveUri(uri: Uri): String {
        val currentSession = activeSession
        val session = if (currentSession != null && currentSession.uri == uri && !currentSession.isClosed()) {
            currentSession
        } else {
            val newSession = createSession(uri)
            val previous = synchronized(lock) {
                val old = activeSession
                activeSession = newSession
                old
            }
            previous?.requestClose()
            newSession
        }

        val socket = synchronized(lock) {
            val current = serverSocket
            if (current != null && !current.isClosed && running) {
                current
            } else {
                val created = ServerSocket(0, 50, InetAddress.getByName(LOOPBACK_HOST))
                serverSocket = created
                running = true
                startAcceptLoop(created)
                created
            }
        }
        return "http://$LOOPBACK_HOST:${socket.localPort}$VIDEO_PATH?v=${session.version}"
    }

    /**
     * Encerra o ServerSocket e agenda o fechamento seguro do FileDescriptor ativo.
     */
    fun stop() {
        val sessionToClose: VideoSession?
        synchronized(lock) {
            running = false
            sessionToClose = activeSession
            activeSession = null
            runCatching { serverSocket?.close() }
            serverSocket = null
        }
        synchronized(poolLock) {
            bufferPool.clear()
        }
        sessionToClose?.requestClose()
    }

    private fun createSession(uri: Uri): VideoSession {
        val version = versionCounter.incrementAndGet()
        val mimeType = resolveMimeType(uri)
        val pfd = runCatching { contentResolver.openFileDescriptor(uri, "r") }
            .onFailure { error ->
                if (error is SecurityException) {
                    Log.e(TAG, "Sem permissão de leitura para $uri", error)
                } else {
                    Log.w(TAG, "Falha ao abrir FileDescriptor para $uri", error)
                }
            }
            .getOrNull()

        val totalLength = when {
            pfd != null && pfd.statSize >= 0L -> pfd.statSize
            else -> querySizeFallback(uri)
        }
        val fileStream = pfd?.let { FileInputStream(it.fileDescriptor) }
        val channel = fileStream?.channel
        val etag = "\"${uri.toString().hashCode().toUInt()}-$totalLength-$version\""

        return VideoSession(
            uri = uri,
            version = version,
            mimeType = mimeType,
            totalLength = totalLength,
            etag = etag,
            pfd = pfd,
            fileStream = fileStream,
            channel = channel
        )
    }

    private fun startAcceptLoop(socket: ServerSocket) {
        scope.launch(Dispatchers.IO) {
            while (isActive && running && !socket.isClosed) {
                val client = try {
                    socket.accept().apply {
                        tcpNoDelay = true
                        sendBufferSize = STREAM_BUFFER_SIZE
                        soTimeout = CLIENT_TIMEOUT_MS
                    }
                } catch (_: SocketException) {
                    break
                } catch (e: IOException) {
                    Log.w(TAG, "Erro ao aceitar conexão local", e)
                    break
                }

                // Cada conexão HTTP Range paralela roda em coroutine própria no Dispatchers.IO
                launch(Dispatchers.IO) {
                    handleClient(client)
                }
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            try {
                val reader = BufferedReader(
                    InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)
                )
                val output = socket.getOutputStream()

                val requestLine = reader.readLine() ?: return
                if (requestLine.isEmpty()) return

                val requestParts = requestLine.split(" ")
                if (requestParts.size < 2) {
                    writeSimpleResponse(output, 400, "Bad Request", null)
                    return
                }

                val method = requestParts[0].uppercase(Locale.ROOT)
                val rawPath = requestParts[1].substringBefore('?')

                val headers = mutableMapOf<String, String>()
                var headerCount = 0
                while (headerCount < MAX_HEADERS) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                        val value = line.substring(colon + 1).trim()
                        headers[name] = value
                    }
                    headerCount++
                }

                if (method != "GET" && method != "HEAD") {
                    writeSimpleResponse(output, 405, "Method Not Allowed", null)
                    return
                }

                if (rawPath != VIDEO_PATH) {
                    writeSimpleResponse(output, 404, "Not Found", null)
                    return
                }

                val session = activeSession
                if (session == null || !session.acquire()) {
                    writeSimpleResponse(output, 404, "Not Found", null)
                    return
                }

                try {
                    serveVideo(
                        output = output,
                        session = session,
                        isHead = (method == "HEAD"),
                        rangeHeader = headers["range"],
                        ifRangeHeader = headers["if-range"]
                    )
                } finally {
                    session.release()
                }
            } catch (_: SocketException) {
                // Normal quando o Chrome cancela (Broken pipe / reset) uma requisição Range antiga no seek
            } catch (e: IOException) {
                val message = e.message.orEmpty()
                if (!message.contains("Broken pipe", ignoreCase = true) &&
                    !message.contains("Connection reset", ignoreCase = true)
                ) {
                    Log.d(TAG, "Conexão encerrada durante streaming local: $message")
                }
            }
        }
    }

    /**
     * Envia resposta HTTP 200 ou 206 diretamente no OutputStream com buffer reutilizado de 1 MB
     * e cache LRU em memória (sem corte artificial em 4 MB nas requisições Range abertas).
     */
    private fun serveVideo(
        output: OutputStream,
        session: VideoSession,
        isHead: Boolean,
        rangeHeader: String?,
        ifRangeHeader: String?
    ) {
        val totalLength = session.totalLength
        val ifRangeMatches = ifRangeHeader.isNullOrBlank() || ifRangeHeader.trim() == session.etag

        if (rangeHeader.isNullOrBlank() || totalLength <= 0L || !ifRangeMatches) {
            val headerBuilder = StringBuilder()
                .append("HTTP/1.1 200 OK\r\n")
                .append("Content-Type: ").append(session.mimeType).append("\r\n")
                .append("Accept-Ranges: bytes\r\n")
                .append("ETag: ").append(session.etag).append("\r\n")
                .append("Cache-Control: private, max-age=3600\r\n")
                .append("Connection: close\r\n")
            if (totalLength > 0L) {
                headerBuilder.append("Content-Length: ").append(totalLength).append("\r\n")
            }
            headerBuilder.append("\r\n")

            output.write(headerBuilder.toString().toByteArray(StandardCharsets.US_ASCII))
            if (!isHead) {
                streamFromSession(session, output, startByte = 0L, bytesToRead = totalLength)
            }
            output.flush()
            return
        }

        val range = parseByteRange(rangeHeader, totalLength, MAX_OPEN_RANGE_CHUNK_BYTES)
        if (range == null) {
            writeSimpleResponse(
                output,
                416,
                "Range Not Satisfiable",
                mapOf(
                    "Accept-Ranges" to "bytes",
                    "Content-Range" to "bytes */$totalLength",
                    "ETag" to session.etag
                )
            )
            return
        }

        val chunkLength = (range.end - range.start) + 1L
        val responseHeaders = StringBuilder()
            .append("HTTP/1.1 206 Partial Content\r\n")
            .append("Content-Type: ").append(session.mimeType).append("\r\n")
            .append("Accept-Ranges: bytes\r\n")
            .append("ETag: ").append(session.etag).append("\r\n")
            .append("Content-Range: bytes ").append(range.start).append('-').append(range.end)
            .append('/').append(totalLength).append("\r\n")
            .append("Content-Length: ").append(chunkLength).append("\r\n")
            .append("Cache-Control: private, max-age=3600\r\n")
            .append("Connection: close\r\n\r\n")

        output.write(responseHeaders.toString().toByteArray(StandardCharsets.US_ASCII))
        if (!isHead) {
            streamFromSession(session, output, startByte = range.start, bytesToRead = chunkLength)
        }
        output.flush()
    }

    /**
     * Lê primeiro do cache LRU em memória (blocos alinhados de 1 MB) e, em caso de miss,
     * lê direto via pread (FileChannel.read) usando buffer de 1 MB do pool.
     * No primeiro bloco desalinhado de um seek frio, lê exatamente do offset solicitado
     * para entregar o primeiro byte sem desperdiçar I/O antes do ponto de reprodução.
     */
    private fun streamFromSession(
        session: VideoSession,
        output: OutputStream,
        startByte: Long,
        bytesToRead: Long
    ) {
        val channel = session.channel ?: return
        val buffer = acquireBuffer()
        val backingArray = buffer.array()
        var position = startByte
        var remaining = bytesToRead

        try {
            while (running && !session.isClosed()) {
                if (remaining == 0L) return

                val blockIndex = position / CACHE_BLOCK_SIZE
                val offsetInBlock = (position % CACHE_BLOCK_SIZE).toInt()

                // Tenta atender instantaneamente pelo cache LRU em RAM
                val cached = session.getCachedBlock(blockIndex)
                if (cached != null && offsetInBlock < cached.size) {
                    val available = cached.size - offsetInBlock
                    val toWrite = if (remaining > 0L) {
                        minOf(available.toLong(), remaining).toInt()
                    } else {
                        available
                    }
                    output.write(cached, offsetInBlock, toWrite)
                    position += toWrite
                    if (remaining > 0L) remaining -= toWrite
                    continue
                }

                // Primeiro chunk desalinhado no seek: lê direto do offset para menor latência
                val readLimit = if (offsetInBlock == 0) {
                    if (remaining > 0L) {
                        minOf(STREAM_BUFFER_SIZE.toLong(), remaining).toInt()
                    } else {
                        STREAM_BUFFER_SIZE
                    }
                } else {
                    val untilNextBoundary = CACHE_BLOCK_SIZE - offsetInBlock
                    if (remaining > 0L) {
                        minOf(untilNextBoundary.toLong(), remaining).toInt()
                    } else {
                        untilNextBoundary
                    }
                }

                buffer.clear()
                buffer.limit(readLimit)

                val read = try {
                    channel.read(buffer, position)
                } catch (e: IOException) {
                    Log.w(TAG, "Falha em pread no byte $position", e)
                    return
                }

                if (read <= 0) return

                output.write(backingArray, 0, read)

                // Guarda no cache apenas blocos alinhados completos (ou o último bloco do arquivo)
                val isFullBlock = (offsetInBlock == 0 && read == CACHE_BLOCK_SIZE)
                val isTailBlock = (offsetInBlock == 0 && session.totalLength > 0L &&
                    position + read >= session.totalLength)
                if (isFullBlock || isTailBlock) {
                    session.putCachedBlock(blockIndex, backingArray.copyOf(read))
                }

                position += read
                if (remaining > 0L) remaining -= read
            }
        } finally {
            releaseBuffer(buffer)
        }
    }

    private fun writeSimpleResponse(
        output: OutputStream,
        status: Int,
        reason: String,
        extraHeaders: Map<String, String>?
    ) {
        val builder = StringBuilder()
            .append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            .append("Content-Length: 0\r\n")
            .append("Connection: close\r\n")
        extraHeaders?.forEach { (key, value) ->
            builder.append(key).append(": ").append(value).append("\r\n")
        }
        builder.append("\r\n")
        output.write(builder.toString().toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun resolveMimeType(uri: Uri): String {
        VideoSignatureDetector.detect(contentResolver, uri)?.mimeType?.let { return it }
        val type = runCatching { contentResolver.getType(uri) }.getOrNull()
        if (!type.isNullOrBlank() && type != "application/octet-stream") {
            return type
        }
        val extension = MimeTypeMap.getFileExtensionFromUrl(uri.toString())
        val mapped = extension?.takeIf { it.isNotBlank() }?.let {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase(Locale.ROOT))
        }
        return if (!mapped.isNullOrBlank()) mapped else DEFAULT_MIME_TYPE
    }

    private fun querySizeFallback(uri: Uri): Long {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                        cursor.getLong(index)
                    } else {
                        -1L
                    }
                } ?: -1L
        }.getOrDefault(-1L)
    }

    /**
     * Sessão de vídeo com contagem de referências para fechar o ParcelFileDescriptor
     * somente depois que todas as coroutines de leitura em andamento finalizarem.
     */
    private class VideoSession(
        val uri: Uri,
        val version: Long,
        val mimeType: String,
        val totalLength: Long,
        val etag: String,
        private val pfd: android.os.ParcelFileDescriptor?,
        private val fileStream: FileInputStream?,
        val channel: FileChannel?
    ) {
        private val closeRequested = AtomicBoolean(false)
        private val resourcesClosed = AtomicBoolean(false)
        private val activeReaders = AtomicInteger(0)

        // Cache LRU em memória escalado dinamicamente conforme a RAM máxima do app (sem teto fixo de 16 MB)
        private val maxCacheBlocks: Int = run {
            val maxHeapMb = (Runtime.getRuntime().maxMemory() / (1024L * 1024L)).toInt()
            (maxHeapMb / 4).coerceAtLeast(16)
        }
        private val cacheLock = Any()
        private val blockCache = object : LinkedHashMap<Long, ByteArray>(maxCacheBlocks + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean {
                return size > maxCacheBlocks
            }
        }

        fun getCachedBlock(blockIndex: Long): ByteArray? = synchronized(cacheLock) {
            blockCache[blockIndex]
        }

        fun putCachedBlock(blockIndex: Long, data: ByteArray) {
            if (closeRequested.get()) return
            synchronized(cacheLock) {
                blockCache[blockIndex] = data
            }
        }

        fun isClosed(): Boolean = closeRequested.get()

        fun acquire(): Boolean {
            if (closeRequested.get()) return false
            activeReaders.incrementAndGet()
            if (closeRequested.get()) {
                release()
                return false
            }
            return true
        }

        fun release() {
            if (activeReaders.decrementAndGet() == 0 && closeRequested.get()) {
                closeResourcesOnce()
            }
        }

        fun requestClose() {
            closeRequested.set(true)
            synchronized(cacheLock) {
                blockCache.clear()
            }
            if (activeReaders.get() == 0) {
                closeResourcesOnce()
            }
        }

        private fun closeResourcesOnce() {
            if (resourcesClosed.compareAndSet(false, true)) {
                runCatching { fileStream?.close() }
                runCatching { pfd?.close() }
            }
        }
    }

    companion object {
        private const val TAG = "LocalHttpVideoServer"
        private const val LOOPBACK_HOST = "127.0.0.1"
        private const val VIDEO_PATH = "/video"
        private const val DEFAULT_MIME_TYPE = "video/mp4"
        private const val STREAM_BUFFER_SIZE = 1_048_576 // 1 MB
        private const val CACHE_BLOCK_SIZE = 1_048_576 // blocos alinhados de 1 MB
        private const val MAX_POOLED_BUFFERS = 16 // até 16 MB em buffers reutilizáveis
        private const val MAX_OPEN_RANGE_CHUNK_BYTES = Long.MAX_VALUE // sem corte artificial
        private const val CLIENT_TIMEOUT_MS = 30_000
        private const val MAX_HEADERS = 512

        internal data class ByteRange(val start: Long, val end: Long)

        /**
         * Faz o parse seguro de cabeçalhos HTTP Range (RFC 9110):
         * "bytes=start-end", "bytes=start-" (limitado a [maxOpenRangeBytes]) e "bytes=-suffix".
         */
        internal fun parseByteRange(
            rangeHeader: String,
            totalLength: Long,
            maxOpenRangeBytes: Long = Long.MAX_VALUE
        ): ByteRange? {
            if (totalLength <= 0L) return null
            val trimmed = rangeHeader.trim()
            if (!trimmed.startsWith("bytes=", ignoreCase = true)) return null

            val spec = trimmed.substringAfter("=").trim()
            if (spec.contains(",") || !spec.contains("-")) return null

            val parts = spec.split("-", limit = 2)
            val startText = parts[0].trim()
            val endText = parts[1].trim()

            return try {
                when {
                    startText.isEmpty() && endText.isNotEmpty() -> {
                        val suffix = endText.toLong()
                        if (suffix <= 0L) return null
                        ByteRange((totalLength - suffix).coerceAtLeast(0L), totalLength - 1L)
                    }
                    startText.isNotEmpty() && endText.isEmpty() -> {
                        val start = startText.toLong()
                        if (start < 0L || start >= totalLength) return null
                        val maxEnd = if (maxOpenRangeBytes > 0L && maxOpenRangeBytes < Long.MAX_VALUE) {
                            (start + maxOpenRangeBytes - 1L).coerceAtMost(totalLength - 1L)
                        } else {
                            totalLength - 1L
                        }
                        ByteRange(start, maxEnd)
                    }
                    startText.isNotEmpty() && endText.isNotEmpty() -> {
                        val start = startText.toLong()
                        val end = endText.toLong()
                        if (start < 0L || end < start || start >= totalLength) return null
                        ByteRange(start, end.coerceAtMost(totalLength - 1L))
                    }
                    else -> null
                }
            } catch (_: NumberFormatException) {
                null
            }
        }
    }
}

/**
 * Wrapper que limita a leitura ao número exato de bytes solicitados na resposta HTTP 206
 * e fecha corretamente o stream e o ParcelFileDescriptor associado.
 */
internal class BoundedRangeInputStream(
    private val delegate: InputStream,
    maxBytes: Long,
    private val extraCloseable: Closeable? = null
) : InputStream() {

    private var remaining: Long = maxBytes

    override fun read(): Int {
        if (remaining == 0L) return -1
        val b = delegate.read()
        if (b != -1 && remaining > 0L) remaining--
        return b
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return -1
        val allowed = if (remaining > 0L) minOf(length.toLong(), remaining).toInt() else length
        val readCount = delegate.read(buffer, offset, allowed)
        if (readCount > 0 && remaining > 0L) remaining -= readCount
        return readCount
    }

    override fun close() {
        var firstError: Throwable? = null
        try {
            delegate.close()
        } catch (t: Throwable) {
            firstError = t
        }
        try {
            extraCloseable?.close()
        } catch (t: Throwable) {
            if (firstError == null) firstError = t
        }
        if (firstError != null) throw firstError
    }
}
