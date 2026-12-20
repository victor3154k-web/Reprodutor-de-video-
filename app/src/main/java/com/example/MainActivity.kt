package com.example

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.HorizontalScrollView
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
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.Closeable
import java.io.EOFException
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.Locale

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

    // Estado do player e da reprodução
    private var selectedEngine: PlaybackEngine = PlaybackEngine.EXOPLAYER_HARDWARE
    private var isLoopEnabled: Boolean = false
    private var isFullscreen: Boolean = false
    private var currentVideoUri: Uri? = null
    private var exoPlayer: ExoPlayer? = null

    // Escopo dedicado de I/O para o servidor HTTP local do Chrome Custom Tabs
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

    // Intercepta o botão Voltar para sair da tela cheia antes de fechar o aplicativo
    private val backPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            setFullscreen(false)
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        localVideoServer = LocalHttpVideoServer(contentResolver, serverScope)

        bindViews()
        setupWindowInsets()
        onBackPressedDispatcher.addCallback(this, backPressedCallback)

        // Conecta o botão de tela cheia nativo do PlayerView à função centralizada
        playerView.setFullscreenButtonClickListener { enabled ->
            setFullscreen(enabled)
        }

        // Restaura barras do sistema no estado inicial
        setFullscreen(false)
        updateEngineSelectionUi()
        updateLoopUi()

        bindListeners()

        // Trata vídeos recebidos via ACTION_VIEW ou ACTION_SEND ao abrir o app
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onPause() {
        exoPlayer?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        releasePlayer()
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

        btnSelectVideo.setOnClickListener { openVideoPicker() }
        btnChangeVideo.setOnClickListener { openVideoPicker() }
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
            if (!isFullscreen) {
                playerTopBar.updatePadding(
                    left = baseTopBarLeft + bars.left,
                    top = baseTopBarTop + bars.top,
                    right = baseTopBarRight + bars.right
                )
            }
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
                currentVideoUri = uri
                playWithSelectedEngine(uri, startPositionMs = 0L, playWhenReady = true)
            } else {
                Toast.makeText(this, R.string.error_no_video_uri, Toast.LENGTH_SHORT).show()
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
            playWithSelectedEngine(activeUri, startPositionMs = resumePos, playWhenReady = wasPlaying)
        }
    }

    private fun playWithSelectedEngine(uri: Uri, startPositionMs: Long, playWhenReady: Boolean) {
        when (selectedEngine) {
            PlaybackEngine.EXOPLAYER_HARDWARE -> {
                startExoPlayer(uri, useFfmpegPreferred = false, startPositionMs, playWhenReady)
                Toast.makeText(this, R.string.toast_engine_hw, Toast.LENGTH_SHORT).show()
            }
            PlaybackEngine.EXOPLAYER_FFMPEG -> {
                startExoPlayer(uri, useFfmpegPreferred = true, startPositionMs, playWhenReady)
                Toast.makeText(this, R.string.toast_engine_ffmpeg, Toast.LENGTH_SHORT).show()
            }
            PlaybackEngine.CHROME_CUSTOM_TABS -> {
                openInChromeCustomTabs(uri)
            }
        }
    }

    /**
     * Inicializa o ExoPlayer alternando entre hardware nativo (EXTENSION_RENDERER_MODE_OFF)
     * e extensão FFmpeg preferencial com fallback de decodificador (EXTENSION_RENDERER_MODE_PREFER).
     */
    @OptIn(UnstableApi::class)
    private fun startExoPlayer(
        uri: Uri,
        useFfmpegPreferred: Boolean,
        startPositionMs: Long,
        playWhenReady: Boolean
    ) {
        releasePlayer()

        emptyStateScroll.visibility = View.GONE
        playerContainer.visibility = View.VISIBLE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val renderersFactory = DefaultRenderersFactory(this).apply {
            if (useFfmpegPreferred) {
                setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                setEnableDecoderFallback(true)
            } else {
                setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            }
        }

        val player = ExoPlayer.Builder(this, renderersFactory).build().apply {
            repeatMode = if (isLoopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            setMediaItem(MediaItem.fromUri(uri))
            if (startPositionMs > 0L) {
                seekTo(startPositionMs)
            }
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    val reason = error.localizedMessage ?: error.errorCodeName
                    Log.e(TAG, "Erro ExoPlayer: $reason", error)
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.error_playback_failed, reason),
                        Toast.LENGTH_LONG
                    ).show()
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
     * Inicia o servidor HTTP local em loopback (127.0.0.1) com suporte a HTTP Range (206)
     * e abre a URL resultante no Chrome Custom Tabs (com fallback para navegador padrão).
     */
    private fun openInChromeCustomTabs(uri: Uri) {
        exoPlayer?.pause()
        if (isFullscreen) {
            setFullscreen(false)
        }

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
        backPressedCallback.isEnabled = enabled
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
    }
}

/**
 * Servidor HTTP local leve baseado exclusivamente em java.net.ServerSocket (sem libs externas).
 * Escuta apenas na interface de loopback 127.0.0.1 em uma porta livre e serve vídeos do
 * ContentResolver com suporte completo a HTTP Range (206 Partial Content).
 */
internal class LocalHttpVideoServer(
    private val contentResolver: ContentResolver,
    private val scope: CoroutineScope
) {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var activeVideoUri: Uri? = null

    @Volatile
    private var running: Boolean = false

    private val lock = Any()

    /**
     * Atualiza a URI servida, inicia o ServerSocket se necessário e retorna a URL local.
     */
    fun serveUri(uri: Uri): String {
        activeVideoUri = uri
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
        return "http://$LOOPBACK_HOST:${socket.localPort}$VIDEO_PATH"
    }

    /**
     * Encerra o ServerSocket e interrompe o loop de conexões.
     */
    fun stop() {
        synchronized(lock) {
            running = false
            runCatching { serverSocket?.close() }
            serverSocket = null
        }
    }

    private fun startAcceptLoop(socket: ServerSocket) {
        scope.launch {
            while (isActive && running && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (e: IOException) {
                    Log.w(TAG, "Erro ao aceitar conexão local", e)
                    break
                }

                // Cada requisição Range do Chrome é atendida em paralelo em Dispatchers.IO
                launch {
                    handleClient(client)
                }
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = CLIENT_TIMEOUT_MS
                val reader = BufferedReader(
                    InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)
                )
                val output = BufferedOutputStream(socket.getOutputStream(), STREAM_BUFFER_SIZE)

                val requestLine = reader.readLine() ?: return
                val requestParts = requestLine.split(" ")
                if (requestParts.size < 2) {
                    writeSimpleResponse(output, 400, "Bad Request", null)
                    return
                }

                val method = requestParts[0].uppercase(Locale.ROOT)
                val rawPath = requestParts[1].substringBefore('?')

                if (method != "GET" && method != "HEAD") {
                    writeSimpleResponse(output, 405, "Method Not Allowed", null)
                    return
                }

                // Lê cabeçalhos HTTP com limite defensivo para evitar consumo excessivo de memória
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

                if (rawPath != VIDEO_PATH) {
                    writeSimpleResponse(output, 404, "Not Found", null)
                    return
                }

                val videoUri = activeVideoUri ?: run {
                    writeSimpleResponse(output, 404, "Not Found", null)
                    return
                }

                serveVideo(output, videoUri, method == "HEAD", headers["range"])
            } catch (_: SocketException) {
                // Normal quando o Chrome cancela uma requisição Range ao avançar o vídeo
            } catch (_: IOException) {
                // Conexão encerrada pelo cliente
            }
        }
    }

    private fun serveVideo(
        output: BufferedOutputStream,
        uri: Uri,
        isHead: Boolean,
        rangeHeader: String?
    ) {
        val mimeType = resolveMimeType(uri)
        val totalLength = queryContentLength(uri)

        if (rangeHeader.isNullOrBlank() || totalLength <= 0L) {
            val headerBuilder = StringBuilder()
                .append("HTTP/1.1 200 OK\r\n")
                .append("Content-Type: ").append(mimeType).append("\r\n")
                .append("Accept-Ranges: bytes\r\n")
                .append("Cache-Control: no-store\r\n")
                .append("Connection: close\r\n")
            if (totalLength > 0L) {
                headerBuilder.append("Content-Length: ").append(totalLength).append("\r\n")
            }
            headerBuilder.append("\r\n")

            output.write(headerBuilder.toString().toByteArray(StandardCharsets.US_ASCII))
            if (!isHead) {
                openStreamAt(uri, 0L, totalLength)?.use { stream ->
                    copyStream(stream, output)
                }
            }
            output.flush()
            return
        }

        val range = parseByteRange(rangeHeader, totalLength)
        if (range == null) {
            writeSimpleResponse(
                output,
                416,
                "Range Not Satisfiable",
                mapOf(
                    "Accept-Ranges" to "bytes",
                    "Content-Range" to "bytes */$totalLength"
                )
            )
            return
        }

        val chunkLength = (range.end - range.start) + 1L
        val responseHeaders = StringBuilder()
            .append("HTTP/1.1 206 Partial Content\r\n")
            .append("Content-Type: ").append(mimeType).append("\r\n")
            .append("Accept-Ranges: bytes\r\n")
            .append("Content-Range: bytes ").append(range.start).append('-').append(range.end)
            .append('/').append(totalLength).append("\r\n")
            .append("Content-Length: ").append(chunkLength).append("\r\n")
            .append("Cache-Control: no-store\r\n")
            .append("Connection: close\r\n\r\n")

        output.write(responseHeaders.toString().toByteArray(StandardCharsets.US_ASCII))
        if (!isHead) {
            openStreamAt(uri, range.start, chunkLength)?.use { stream ->
                copyStream(stream, output)
            }
        }
        output.flush()
    }

    private fun copyStream(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        while (running) {
            val read = input.read(buffer)
            if (read == -1) break
            output.write(buffer, 0, read)
        }
    }

    private fun writeSimpleResponse(
        output: BufferedOutputStream,
        status: Int,
        reason: String,
        extraHeaders: Map<String, String>?
    ) {
        val builder = StringBuilder()
            .append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            .append("Content-Length: 0\r\n")
            .append("Cache-Control: no-store\r\n")
            .append("Connection: close\r\n")
        extraHeaders?.forEach { (key, value) ->
            builder.append(key).append(": ").append(value).append("\r\n")
        }
        builder.append("\r\n")
        output.write(builder.toString().toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun resolveMimeType(uri: Uri): String {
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

    private fun queryContentLength(uri: Uri): Long {
        runCatching {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length >= 0L) return afd.length
                val statSize = afd.parcelFileDescriptor.statSize
                if (statSize >= 0L) return statSize
            }
        }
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

    private fun openStreamAt(uri: Uri, startOffset: Long, bytesToRead: Long): InputStream? {
        var afd: AssetFileDescriptor? = null
        try {
            afd = contentResolver.openAssetFileDescriptor(uri, "r")
            if (afd != null) {
                val fileStream = FileInputStream(afd.fileDescriptor)
                try {
                    if (startOffset > 0L || afd.startOffset > 0L) {
                        fileStream.channel.position(afd.startOffset + startOffset)
                    }
                    return BoundedRangeInputStream(fileStream, bytesToRead, afd)
                } catch (_: IOException) {
                    runCatching { fileStream.close() }
                    runCatching { afd.close() }
                    afd = null
                }
            }
        } catch (_: IOException) {
            runCatching { afd?.close() }
        } catch (e: SecurityException) {
            Log.e(TAG, "Sem permissão de leitura para $uri", e)
            runCatching { afd?.close() }
            return null
        }

        val inputStream = runCatching { contentResolver.openInputStream(uri) }.getOrNull()
            ?: return null
        return try {
            if (startOffset > 0L) skipFully(inputStream, startOffset)
            BoundedRangeInputStream(inputStream, bytesToRead)
        } catch (_: IOException) {
            runCatching { inputStream.close() }
            null
        }
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val discard = ByteArray(DEFAULT_BUFFER_SIZE)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = stream.read(discard, 0, minOf(remaining, discard.size.toLong()).toInt())
                if (read == -1) throw EOFException("Fim inesperado ao avançar para $bytesToSkip")
                remaining -= read
            }
        }
    }

    companion object {
        private const val TAG = "LocalHttpVideoServer"
        private const val LOOPBACK_HOST = "127.0.0.1"
        private const val VIDEO_PATH = "/video"
        private const val DEFAULT_MIME_TYPE = "video/mp4"
        private const val STREAM_BUFFER_SIZE = 64 * 1024
        private const val CLIENT_TIMEOUT_MS = 15_000
        private const val MAX_HEADERS = 128

        internal data class ByteRange(val start: Long, val end: Long)

        /**
         * Faz o parse seguro de cabeçalhos HTTP Range (RFC 9110):
         * "bytes=start-end", "bytes=start-" e "bytes=-suffix".
         */
        internal fun parseByteRange(rangeHeader: String, totalLength: Long): ByteRange? {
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
                        ByteRange(start, totalLength - 1L)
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
 * e fecha corretamente o stream e o AssetFileDescriptor associado.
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
