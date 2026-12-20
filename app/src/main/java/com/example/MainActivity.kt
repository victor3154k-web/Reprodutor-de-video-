package com.example

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/**
 * Activity principal (Views/XML, sem Jetpack Compose) para reproduzir vídeos locais
 * usando o player nativo MediaDocument do Chromium/WebView com suporte a HTTP Range.
 */
class MainActivity : ComponentActivity() {

    private lateinit var webView: WebView
    private lateinit var emptyStateLayout: LinearLayout
    private lateinit var btnSelectVideo: LinearLayout
    private lateinit var playerControlsBar: HorizontalScrollView
    private lateinit var btnToggleLoop: LinearLayout
    private lateinit var ivLoopIcon: ImageView
    private lateinit var tvLoopLabel: TextView
    private lateinit var btnToggleSoftwareMode: LinearLayout
    private lateinit var ivCompatIcon: ImageView
    private lateinit var tvCompatLabel: TextView
    private lateinit var btnChangeVideo: LinearLayout
    private lateinit var fullscreenContainer: FrameLayout

    // Loop ativado por padrão e injetado no elemento <video> do MediaDocument
    private var isLoopEnabled: Boolean = true

    // Alterna renderização por software vs hardware no WebView (útil para vídeos 2K)
    private var isSoftwareMode: Boolean = false

    // URI ativa compartilhada com a thread de background do shouldInterceptRequest
    @Volatile
    private var currentVideoUri: Uri? = null

    // Estado da view de vídeo em tela cheia gerenciada pelo WebChromeClient
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    // Contrato oficial do Photo Picker filtrado exclusivamente para vídeos (sem permissões manuais)
    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
            if (uri != null) {
                loadVideoUri(uri)
            }
        }

    // Intercepta o botão Voltar para sair da tela cheia antes de fechar o aplicativo
    private val backPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            hideCustomView()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Garante que os diretórios de Code Cache do WebView existam antes da inicialização do Chromium
        ensureWebViewCacheDirs()
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        emptyStateLayout = findViewById(R.id.emptyStateLayout)
        btnSelectVideo = findViewById(R.id.btnSelectVideo)
        playerControlsBar = findViewById(R.id.playerControlsBar)
        btnToggleLoop = findViewById(R.id.btnToggleLoop)
        ivLoopIcon = findViewById(R.id.ivLoopIcon)
        tvLoopLabel = findViewById(R.id.tvLoopLabel)
        btnToggleSoftwareMode = findViewById(R.id.btnToggleSoftwareMode)
        ivCompatIcon = findViewById(R.id.ivCompatIcon)
        tvCompatLabel = findViewById(R.id.tvCompatLabel)
        btnChangeVideo = findViewById(R.id.btnChangeVideo)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)

        onBackPressedDispatcher.addCallback(this, backPressedCallback)

        // Garante barras do sistema visíveis e ícones claros no estado inicial
        setFullscreen(false)
        setupWindowInsets()
        configureWebView()
        updateLoopButtonUi()
        updateSoftwareModeUi()

        btnSelectVideo.setOnClickListener { openVideoPicker() }
        btnChangeVideo.setOnClickListener { openVideoPicker() }
        btnToggleLoop.setOnClickListener { toggleLoop() }
        btnToggleSoftwareMode.setOnClickListener { toggleSoftwareMode() }

        // Processa vídeo recebido diretamente ao abrir o app via ACTION_VIEW ou ACTION_SEND
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onPause() {
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        hideCustomView()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Liberação segura da instância do WebView para evitar vazamento de memória
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        webView.removeAllViews()
        webView.destroy()

        super.onDestroy()
    }

    /**
     * Garante que a estrutura de diretórios do Simple Cache usada pelo Chromium exista
     * e esteja acessível no cache privado do app antes da criação do WebView.
     */
    private fun ensureWebViewCacheDirs() {
        runCatching {
            val baseCache = File(cacheDir, "WebView/Default/HTTP Cache/Code Cache")
            File(baseCache, "js").apply { if (!exists()) mkdirs() }
            File(baseCache, "wasm").apply { if (!exists()) mkdirs() }
        }
    }

    /**
     * Aplica margens/padding de segurança para evitar sobreposição com status bar,
     * barra de navegação ou recortes de câmera (cutouts) fora do modo tela cheia.
     */
    private fun setupWindowInsets() {
        val baseEmptyTop = emptyStateLayout.paddingTop
        val baseEmptyBottom = emptyStateLayout.paddingBottom
        val baseEmptyLeft = emptyStateLayout.paddingLeft
        val baseEmptyRight = emptyStateLayout.paddingRight
        val baseControlsTop = playerControlsBar.paddingTop
        val baseControlsLeft = playerControlsBar.paddingLeft
        val baseControlsRight = playerControlsBar.paddingRight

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
            playerControlsBar.updatePadding(
                left = baseControlsLeft + bars.left,
                top = baseControlsTop + bars.top,
                right = baseControlsRight + bars.right
            )
            insets
        }
    }

    /**
     * Abre o seletor oficial de mídia do Android filtrado apenas para vídeos.
     */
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
     * Trata Intents externas (ACTION_VIEW e ACTION_SEND) vindas da galeria ou gerenciador.
     */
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
                loadVideoUri(uri)
            } else {
                Toast.makeText(this, R.string.error_no_video_uri, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Define a URI selecionada e carrega diretamente a URL virtual para acionar
     * o reprodutor MediaDocument nativo do Chromium (sem HTML customizado).
     */
    private fun loadVideoUri(uri: Uri) {
        if (customView != null) {
            hideCustomView()
        }

        currentVideoUri = uri
        emptyStateLayout.visibility = View.GONE
        webView.visibility = View.VISIBLE
        playerControlsBar.visibility = View.VISIBLE

        webView.stopLoading()
        webView.loadUrl(VIRTUAL_VIDEO_URL)
    }

    /**
     * Alterna o estado de repetição automática (Loop) e injeta o comando via JavaScript
     * no elemento <video> criado pelo MediaDocument do Chromium.
     */
    private fun toggleLoop() {
        isLoopEnabled = !isLoopEnabled
        updateLoopButtonUi()
        applyLoopStateToVideo()

        val messageRes = if (isLoopEnabled) R.string.toast_loop_enabled else R.string.toast_loop_disabled
        Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
    }

    /**
     * Injeta JavaScript com escopo isolado (IIFE) para evitar erro de redeclaração
     * de `const v` ao alternar o Loop repetidamente na mesma página.
     */
    private fun applyLoopStateToVideo() {
        val script = "(() => { const v = document.querySelector('video'); if (v) { v.loop = $isLoopEnabled; } })();"
        webView.evaluateJavascript(script, null)
    }

    /**
     * Atualiza o visual do botão de Loop para refletir se está ativo ou desativado.
     */
    private fun updateLoopButtonUi() {
        val accentColor = ContextCompat.getColor(
            this,
            if (isLoopEnabled) R.color.accent_cyan else R.color.text_primary
        )
        btnToggleLoop.setBackgroundResource(
            if (isLoopEnabled) R.drawable.bg_control_pill_active else R.drawable.bg_floating_pill
        )
        btnToggleLoop.isSelected = isLoopEnabled
        ivLoopIcon.setColorFilter(accentColor)
        tvLoopLabel.setTextColor(accentColor)
        tvLoopLabel.setText(if (isLoopEnabled) R.string.loop_on else R.string.loop_off)
    }

    /**
     * Alterna o WebView entre LAYER_TYPE_SOFTWARE (compatibilidade para decodificação
     * de vídeos 2K bloqueados pelo hardware) e LAYER_TYPE_HARDWARE.
     */
    private fun toggleSoftwareMode() {
        isSoftwareMode = !isSoftwareMode
        val layerType = if (isSoftwareMode) View.LAYER_TYPE_SOFTWARE else View.LAYER_TYPE_HARDWARE
        webView.setLayerType(layerType, null)
        webView.invalidate()
        updateSoftwareModeUi()

        val messageRes = if (isSoftwareMode) {
            R.string.toast_software_enabled
        } else {
            R.string.toast_hardware_enabled
        }
        Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
    }

    /**
     * Atualiza o visual do botão Modo Compatibilidade (Software).
     */
    private fun updateSoftwareModeUi() {
        val accentColor = ContextCompat.getColor(
            this,
            if (isSoftwareMode) R.color.accent_cyan else R.color.text_primary
        )
        btnToggleSoftwareMode.setBackgroundResource(
            if (isSoftwareMode) R.drawable.bg_control_pill_active else R.drawable.bg_floating_pill
        )
        btnToggleSoftwareMode.isSelected = isSoftwareMode
        ivCompatIcon.setColorFilter(accentColor)
        tvCompatLabel.setTextColor(accentColor)
    }

    /**
     * Configura o WebView, o WebViewClient com suporte completo a HTTP Range
     * e o WebChromeClient responsável pela transição de tela cheia.
     */
    @Suppress("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.setBackgroundColor(Color.BLACK)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowContentAccess = true
            allowFileAccess = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val requestUri = request?.url ?: return null
                val host = requestUri.host?.lowercase(Locale.ROOT)
                val path = requestUri.path

                if (host == VIRTUAL_HOST && path == VIRTUAL_PATH) {
                    return serveVideoResponse(request)
                }

                // Evita requisições externas para favicon
                if (host == VIRTUAL_HOST && path == "/favicon.ico") {
                    return emptyResponse(204, "No Content")
                }

                return emptyResponse(404, "Not Found")
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                // Reaplica a configuração de Loop sempre que o MediaDocument termina de carregar
                if (url == VIRTUAL_VIDEO_URL) {
                    applyLoopStateToVideo()
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    runOnUiThread {
                        Toast.makeText(
                            this@MainActivity,
                            R.string.error_playback_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) {
                    callback?.onCustomViewHidden()
                    return
                }
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }

                customView = view
                customViewCallback = callback
                backPressedCallback.isEnabled = true

                webView.visibility = View.GONE
                playerControlsBar.visibility = View.GONE
                fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                fullscreenContainer.visibility = View.VISIBLE
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                setFullscreen(true)
            }

            override fun onHideCustomView() {
                hideCustomView()
            }

            // Substitui o poster cinza padrão do Chromium por um frame preto discreto
            override fun getDefaultVideoPoster(): Bitmap {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.BLACK)
                }
            }
        }
    }

    /**
     * Remove a view de vídeo em tela cheia e restaura as barras do sistema.
     */
    private fun hideCustomView() {
        val activeView = customView ?: return

        fullscreenContainer.removeView(activeView)
        fullscreenContainer.visibility = View.GONE

        customView = null
        val callback = customViewCallback
        customViewCallback = null
        callback?.onCustomViewHidden()

        backPressedCallback.isEnabled = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (currentVideoUri != null) {
            webView.visibility = View.VISIBLE
            playerControlsBar.visibility = View.VISIBLE
        }
        setFullscreen(false)
    }

    /**
     * Controla centralizadamente o modo tela cheia imersivo usando AndroidX WindowInsets.
     */
    private fun setFullscreen(enabled: Boolean) {
        WindowCompat.setDecorFitsSystemWindows(window, !enabled)
        val controller = WindowInsetsControllerCompat(window, window.decorView)

        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
    }

    /**
     * Intercepta a requisição de vídeo e responde com suporte completo a HTTP Range
     * (206 Partial Content, Accept-Ranges: bytes, Content-Range e Content-Length),
     * permitindo que o MediaDocument do Chromium exiba duração e busque na linha do tempo.
     */
    private fun serveVideoResponse(request: WebResourceRequest): WebResourceResponse {
        val videoUri = currentVideoUri ?: return emptyResponse(404, "Not Found")
        val mimeType = resolveMimeType(videoUri)
        val isHead = request.method.equals("HEAD", ignoreCase = true)

        val totalLength = queryContentLength(videoUri)
        val rangeHeader = request.requestHeaders?.entries
            ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
            ?.value

        // Caso não exista cabeçalho Range ou o tamanho total seja desconhecido
        if (rangeHeader.isNullOrBlank() || totalLength <= 0L) {
            val headers = mutableMapOf(
                "Accept-Ranges" to "bytes",
                "Cache-Control" to "no-store, no-cache, must-revalidate",
                "Pragma" to "no-cache",
                "Expires" to "0"
            )
            if (totalLength > 0L) {
                headers["Content-Length"] = totalLength.toString()
            }

            val stream = if (isHead) {
                ByteArrayInputStream(ByteArray(0))
            } else {
                openStreamAt(videoUri, 0L, totalLength) ?: return emptyResponse(404, "Not Found")
            }

            return WebResourceResponse(
                mimeType,
                null,
                200,
                "OK",
                headers,
                stream
            )
        }

        // Faz o parse do cabeçalho Range: bytes=start-end / bytes=start- / bytes=-suffix
        val range = parseByteRange(rangeHeader, totalLength)
            ?: return WebResourceResponse(
                "text/plain",
                "UTF-8",
                416,
                "Range Not Satisfiable",
                mapOf(
                    "Accept-Ranges" to "bytes",
                    "Content-Range" to "bytes */$totalLength",
                    "Cache-Control" to "no-store"
                ),
                ByteArrayInputStream(ByteArray(0))
            )

        val contentLength = (range.end - range.start) + 1L
        val headers = mapOf(
            "Accept-Ranges" to "bytes",
            "Content-Range" to "bytes ${range.start}-${range.end}/$totalLength",
            "Content-Length" to contentLength.toString(),
            "Cache-Control" to "no-store, no-cache, must-revalidate",
            "Pragma" to "no-cache",
            "Expires" to "0"
        )

        val stream = if (isHead) {
            ByteArrayInputStream(ByteArray(0))
        } else {
            openStreamAt(videoUri, range.start, contentLength)
                ?: return emptyResponse(404, "Not Found")
        }

        return WebResourceResponse(
            mimeType,
            null,
            206,
            "Partial Content",
            headers,
            stream
        )
    }

    /**
     * Detecta o MIME type real via ContentResolver, com fallback por extensão e "video/mp4".
     */
    private fun resolveMimeType(uri: Uri): String {
        val resolverType = runCatching { contentResolver.getType(uri) }.getOrNull()
        if (!resolverType.isNullOrBlank() && resolverType != "application/octet-stream") {
            return resolverType
        }

        val extension = MimeTypeMap.getFileExtensionFromUrl(uri.toString())
        val mapped = extension?.takeIf { it.isNotBlank() }?.let {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase(Locale.ROOT))
        }
        return if (!mapped.isNullOrBlank()) mapped else DEFAULT_MIME_TYPE
    }

    /**
     * Obtém o tamanho exato em bytes do arquivo apontado pela URI.
     */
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
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && cursor.moveToFirst() && !cursor.isNull(sizeIndex)) {
                        cursor.getLong(sizeIndex)
                    } else {
                        -1L
                    }
                } ?: -1L
        }.getOrDefault(-1L)
    }

    /**
     * Abre o InputStream posicionado diretamente em [startOffset] via FileChannel
     * (evitando leitura sequencial lenta ao avançar vídeos grandes) e limitado a [bytesToRead].
     */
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
                    return BoundedRangeInputStream(
                        delegate = fileStream,
                        maxBytes = bytesToRead,
                        extraCloseable = afd
                    )
                } catch (seekError: IOException) {
                    Log.w(TAG, "FileChannel seek indisponível; usando fallback via skip()", seekError)
                    runCatching { fileStream.close() }
                    runCatching { afd.close() }
                    afd = null
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "Falha ao abrir AssetFileDescriptor para $uri", e)
            runCatching { afd?.close() }
        } catch (e: SecurityException) {
            Log.e(TAG, "Sem permissão de leitura para $uri", e)
            runCatching { afd?.close() }
            return null
        }

        // Fallback para providers não-buscáveis via FileChannel
        val inputStream = runCatching { contentResolver.openInputStream(uri) }.getOrNull()
            ?: return null
        return try {
            if (startOffset > 0L) {
                skipFully(inputStream, startOffset)
            }
            BoundedRangeInputStream(delegate = inputStream, maxBytes = bytesToRead)
        } catch (e: IOException) {
            Log.e(TAG, "Erro ao posicionar stream em $startOffset", e)
            runCatching { inputStream.close() }
            null
        }
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val discardBuffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = stream.read(discardBuffer, 0, minOf(remaining, discardBuffer.size.toLong()).toInt())
                if (read == -1) throw EOFException("Fim inesperado do arquivo ao avançar para $bytesToSkip")
                remaining -= read
            }
        }
    }

    private fun emptyResponse(statusCode: Int, reasonPhrase: String): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            statusCode,
            reasonPhrase,
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    companion object {
        private const val TAG = "MediaDocPlayer"
        private const val VIRTUAL_HOST = "appassets.androidplatform.net"
        private const val VIRTUAL_PATH = "/video"
        private const val VIRTUAL_VIDEO_URL = "https://$VIRTUAL_HOST$VIRTUAL_PATH"
        private const val DEFAULT_MIME_TYPE = "video/mp4"

        /**
         * Representa um intervalo de bytes inclusivo [start..end].
         */
        internal data class ByteRange(val start: Long, val end: Long)

        /**
         * Faz o parse seguro de cabeçalhos HTTP Range no formato RFC 9110:
         * - "bytes=start-end"
         * - "bytes=start-"
         * - "bytes=-suffix"
         */
        internal fun parseByteRange(rangeHeader: String, totalLength: Long): ByteRange? {
            if (totalLength <= 0L) return null
            val trimmed = rangeHeader.trim()
            if (!trimmed.startsWith("bytes=", ignoreCase = true)) return null

            val spec = trimmed.substringAfter("=").trim()
            // Suporta apenas intervalo único (formato padrão usado pelo player do Chromium)
            if (spec.contains(",") || !spec.contains("-")) return null

            val parts = spec.split("-", limit = 2)
            val startText = parts[0].trim()
            val endText = parts[1].trim()

            return try {
                when {
                    // Sufixo: bytes=-500 (últimos 500 bytes)
                    startText.isEmpty() && endText.isNotEmpty() -> {
                        val suffix = endText.toLong()
                        if (suffix <= 0L) return null
                        val start = (totalLength - suffix).coerceAtLeast(0L)
                        ByteRange(start = start, end = totalLength - 1L)
                    }
                    // Aberto à direita: bytes=1024-
                    startText.isNotEmpty() && endText.isEmpty() -> {
                        val start = startText.toLong()
                        if (start < 0L || start >= totalLength) return null
                        ByteRange(start = start, end = totalLength - 1L)
                    }
                    // Fechado: bytes=0-1023
                    startText.isNotEmpty() && endText.isNotEmpty() -> {
                        val start = startText.toLong()
                        val requestedEnd = endText.toLong()
                        if (start < 0L || requestedEnd < start || start >= totalLength) return null
                        val end = requestedEnd.coerceAtMost(totalLength - 1L)
                        ByteRange(start = start, end = end)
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
 * Wrapper de InputStream que limita a leitura ao número exato de bytes solicitados
 * na resposta HTTP 206 Partial Content e fecha todos os descritores ao finalizar.
 */
internal class BoundedRangeInputStream(
    private val delegate: InputStream,
    maxBytes: Long,
    private val extraCloseable: Closeable? = null
) : InputStream() {

    private var remaining: Long = maxBytes // valor < 0 indica tamanho desconhecido (sem limite)

    override fun read(): Int {
        if (remaining == 0L) return -1
        val byteRead = delegate.read()
        if (byteRead != -1 && remaining > 0L) {
            remaining--
        }
        return byteRead
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return -1

        val allowed = if (remaining > 0L) {
            minOf(length.toLong(), remaining).toInt()
        } else {
            length
        }

        val readCount = delegate.read(buffer, offset, allowed)
        if (readCount > 0 && remaining > 0L) {
            remaining -= readCount
        }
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
