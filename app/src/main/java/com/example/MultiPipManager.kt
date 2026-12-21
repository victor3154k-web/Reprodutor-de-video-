package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

/**
 * Gerenciador de múltiplas janelas Picture-in-Picture (PiP) flutuantes e redimensionáveis
 * dentro do aplicativo (sem exigir permissão SYSTEM_ALERT_WINDOW).
 *
 * Cada janela mantém seu próprio ExoPlayer isolado com TextureView para suportar:
 * - Reprodução simultânea de vários vídeos com controles individuais (Play/Pause, Som, Loop, Fechar)
 * - Arrastar livremente para mover (header ou área do vídeo)
 * - Redimensionar pelo canto inferior direito ou por gesto de pinça (dois dedos)
 * - Foco visual e bringToFront() ao tocar na janela
 */
internal class MultiPipManager(
    private val context: Context,
    private val container: FrameLayout,
    private val onWindowCountChanged: (Int) -> Unit,
    private val onOpenInPlayer: ((uri: Uri, mimeType: String?, positionMs: Long) -> Unit)? = null
) {
    private val windows = mutableListOf<PipWindowEntry>()
    private var nextWindowId = 1

    // Margens de segurança (status bar / navigation bar / cutouts)
    private var safeLeft = 0
    private var safeTop = 0
    private var safeRight = 0
    private var safeBottom = 0

    private val density = context.resources.displayMetrics.density
    private val minWidthPx = (MIN_WIDTH_DP * density).toInt()
    private val minHeightPx = (MIN_HEIGHT_DP * density).toInt()
    private val defaultWidthPx = (DEFAULT_WIDTH_DP * density).toInt()
    private val defaultHeightPx = (DEFAULT_HEIGHT_DP * density).toInt()
    private val cascadeOffsetPx = (CASCADE_OFFSET_DP * density)

    init {
        container.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                windows.forEach { clampWindowBounds(it.view) }
            }
        }
    }

    fun windowCount(): Int = windows.size

    fun updateSafeInsets(left: Int, top: Int, right: Int, bottom: Int) {
        safeLeft = left
        safeTop = top
        safeRight = right
        safeBottom = bottom
        windows.forEach { clampWindowBounds(it.view) }
    }

    /**
     * Abre um novo vídeo em janela PiP flutuante redimensionável.
     * Por padrão, o primeiro vídeo fica com áudio ativo e os seguintes iniciam silenciados
     * para evitar mistura de áudio (o usuário pode ativar o som individualmente).
     */
    @OptIn(UnstableApi::class)
    fun addWindow(
        uri: Uri,
        preferFfmpeg: Boolean,
        startPositionMs: Long = 0L,
        loopEnabled: Boolean = true,
        playWhenReady: Boolean = true,
        startMuted: Boolean = windows.isNotEmpty(),
        mimeType: String? = null
    ) {
        val windowNumber = nextWindowId++
        val inflater = LayoutInflater.from(context)
        val windowView = inflater.inflate(R.layout.item_pip_window, container, false) as FrameLayout

        val tvTitle = windowView.findViewById<TextView>(R.id.tvPipTitle)
        val activeDot = windowView.findViewById<View>(R.id.pipActiveDot)
        val btnOpenPlayer = windowView.findViewById<ImageButton>(R.id.btnPipOpenPlayer)
        val btnMute = windowView.findViewById<ImageButton>(R.id.btnPipMute)
        val btnPlayPause = windowView.findViewById<ImageButton>(R.id.btnPipPlayPause)
        val btnLoop = windowView.findViewById<ImageButton>(R.id.btnPipLoop)
        val btnClose = windowView.findViewById<ImageButton>(R.id.btnPipClose)
        val headerBar = windowView.findViewById<View>(R.id.pipHeaderBar)
        val playerView = windowView.findViewById<PlayerView>(R.id.pipPlayerView)
        val resizeHandle = windowView.findViewById<ImageView>(R.id.pipResizeHandle)

        tvTitle.text = context.getString(R.string.pip_window_label_numbered, windowNumber)

        val mediaItem = MediaItem.Builder().setUri(uri).apply {
            if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
        }.build()

        val initialMode = AdaptivePlaybackSupport.initialMode(preferFfmpeg)
        val player = AdaptivePlaybackSupport.buildExoPlayer(
            context = context,
            mode = initialMode,
            isPipWindow = true
        )

        val entry = PipWindowEntry(
            id = windowNumber,
            view = windowView,
            activeDot = activeDot,
            player = player,
            playerView = playerView,
            mediaItem = mediaItem,
            sourceUri = uri,
            sourceMimeType = mimeType,
            decoderMode = initialMode,
            btnPlayPause = btnPlayPause,
            isMuted = startMuted,
            isLooping = loopEnabled
        )

        attachPlayerCallbacksAndStart(
            entry = entry,
            player = player,
            startPositionMs = startPositionMs,
            playWhenReady = playWhenReady
        )

        updateMuteIcon(btnMute, entry.isMuted)
        updateLoopIcon(btnLoop, entry.isLooping)
        btnPlayPause.setImageResource(if (playWhenReady) R.drawable.ic_pause else R.drawable.ic_play)

        btnMute.setOnClickListener {
            bringToFront(entry)
            entry.isMuted = !entry.isMuted
            entry.player.volume = if (entry.isMuted) 0f else 1f
            updateMuteIcon(btnMute, entry.isMuted)
        }

        btnPlayPause.setOnClickListener {
            bringToFront(entry)
            if (entry.player.isPlaying) {
                entry.player.pause()
            } else {
                entry.player.play()
            }
        }

        btnLoop.setOnClickListener {
            bringToFront(entry)
            entry.isLooping = !entry.isLooping
            entry.player.repeatMode =
                if (entry.isLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            updateLoopIcon(btnLoop, entry.isLooping)
        }

        btnOpenPlayer.setOnClickListener {
            val pos = entry.player.currentPosition.coerceAtLeast(0L)
            removeWindow(entry)
            onOpenInPlayer?.invoke(entry.sourceUri, entry.sourceMimeType, pos)
        }

        btnClose.setOnClickListener {
            removeWindow(entry)
        }

        // Posiciona as novas janelas em cascata para que fiquem todas visíveis
        val index = windows.size
        val layoutParams = FrameLayout.LayoutParams(defaultWidthPx, defaultHeightPx)
        windowView.layoutParams = layoutParams
        val initialX = safeLeft + (16 * density) + (index % 4) * cascadeOffsetPx
        val initialY = safeTop + (72 * density) + (index % 4) * cascadeOffsetPx
        windowView.x = initialX
        windowView.y = initialY

        attachDragListener(headerBar, entry)
        attachDragAndPinchListener(playerView, entry)
        attachResizeHandleListener(resizeHandle, entry)

        container.visibility = View.VISIBLE
        container.addView(windowView)
        windows.add(entry)
        bringToFront(entry)

        // Garante que fique dentro dos limites assim que o container tiver dimensões reais
        windowView.post { clampWindowBounds(windowView) }
        onWindowCountChanged(windows.size)
    }

    @OptIn(UnstableApi::class)
    private fun attachPlayerCallbacksAndStart(
        entry: PipWindowEntry,
        player: ExoPlayer,
        startPositionMs: Long,
        playWhenReady: Boolean
    ) {
        player.repeatMode = if (entry.isLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.volume = if (entry.isMuted) 0f else 1f
        player.setMediaItem(entry.mediaItem)
        if (startPositionMs > 0L) player.seekTo(startPositionMs)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (!entry.released && AdaptivePlaybackSupport.isRecoverableDecoderError(error)) {
                    val nextMode = AdaptivePlaybackSupport.nextFallbackMode(entry.decoderMode)
                    if (nextMode != null) {
                        Log.w(
                            TAG,
                            "PiP #${entry.id}: erro de codec (${error.errorCodeName}); " +
                                "alternando ${entry.decoderMode} -> $nextMode"
                        )
                        retryWithFallback(entry, nextMode)
                        return
                    }
                }
                val msg = if (AdaptivePlaybackSupport.isRecoverableDecoderError(error)) {
                    context.getString(R.string.error_codec_exhausted)
                } else {
                    context.getString(R.string.error_playback_failed, error.localizedMessage ?: error.errorCodeName)
                }
                Log.e(TAG, "Erro definitivo no PiP #${entry.id}: ${error.message}", error)
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                entry.btnPlayPause.setImageResource(
                    if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                )
            }
        })
        player.playWhenReady = playWhenReady
        entry.playerView.player = player
        player.prepare()
    }

    @OptIn(UnstableApi::class)
    private fun retryWithFallback(
        entry: PipWindowEntry,
        nextMode: AdaptivePlaybackSupport.DecoderMode
    ) {
        if (entry.released) return
        val resumePos = entry.player.currentPosition.coerceAtLeast(0L)
        val shouldPlay = entry.player.playWhenReady

        entry.playerView.player = null
        entry.player.release()

        entry.decoderMode = nextMode
        val replacement = AdaptivePlaybackSupport.buildExoPlayer(
            context = context,
            mode = nextMode,
            isPipWindow = true
        )
        entry.player = replacement
        attachPlayerCallbacksAndStart(
            entry = entry,
            player = replacement,
            startPositionMs = resumePos,
            playWhenReady = shouldPlay
        )
        if (!entry.notifiedSoftwareFallback) {
            entry.notifiedSoftwareFallback = true
            Toast.makeText(context, R.string.toast_sw_fallback_auto, Toast.LENGTH_SHORT).show()
        }
    }

    fun pauseAll() {
        windows.forEach { it.player.pause() }
    }

    fun closeAll() {
        val snapshot = windows.toList()
        windows.clear()
        snapshot.forEach { entry ->
            entry.released = true
            entry.playerView.player = null
            entry.player.release()
            container.removeView(entry.view)
        }
        container.visibility = View.GONE
        onWindowCountChanged(0)
    }

    private fun removeWindow(entry: PipWindowEntry) {
        if (!windows.remove(entry)) return
        entry.released = true
        entry.playerView.player = null
        entry.player.release()
        container.removeView(entry.view)
        if (windows.isEmpty()) {
            container.visibility = View.GONE
        } else {
            bringToFront(windows.last())
        }
        onWindowCountChanged(windows.size)
    }

    private fun bringToFront(target: PipWindowEntry) {
        val activeColor = ContextCompat.getColor(context, R.color.accent_primary)
        val inactiveColor = ContextCompat.getColor(context, R.color.player_text_secondary)
        target.view.bringToFront()
        windows.forEach { entry ->
            val focused = entry === target
            entry.view.setBackgroundResource(
                if (focused) R.drawable.bg_pip_window_focused else R.drawable.bg_pip_window
            )
            entry.activeDot?.backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (focused) activeColor else inactiveColor
            )
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(handle: View, entry: PipWindowEntry) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f

        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    bringToFront(entry)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = entry.view.x
                    startY = entry.view.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    entry.view.x = startX + (event.rawX - downRawX)
                    entry.view.y = startY + (event.rawY - downRawY)
                    clampWindowBounds(entry.view)
                    true
                }
                else -> false
            }
        }
    }

    /**
     * Permite mover a janela arrastando a área do vídeo e redimensionar com gesto de pinça.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragAndPinchListener(surface: View, entry: PipWindowEntry) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        var isScaling = false

        val scaleDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    isScaling = true
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val factor = detector.scaleFactor
                    val lp = entry.view.layoutParams
                    val newWidth = (lp.width * factor).toInt()
                    val newHeight = (lp.height * factor).toInt()
                    resizeWindow(entry.view, newWidth, newHeight)
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    isScaling = false
                }
            }
        )

        surface.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    bringToFront(entry)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = entry.view.x
                    startY = entry.view.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isScaling && event.pointerCount == 1) {
                        entry.view.x = startX + (event.rawX - downRawX)
                        entry.view.y = startY + (event.rawY - downRawY)
                        clampWindowBounds(entry.view)
                    }
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    isScaling = true
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isScaling = false
                    true
                }
                else -> true
            }
        }
    }

    /**
     * Redimensiona livremente largura e altura ao arrastar o canto inferior direito.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachResizeHandleListener(handle: View, entry: PipWindowEntry) {
        var downRawX = 0f
        var downRawY = 0f
        var startWidth = 0
        var startHeight = 0

        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    bringToFront(entry)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startWidth = entry.view.width.takeIf { it > 0 } ?: entry.view.layoutParams.width
                    startHeight = entry.view.height.takeIf { it > 0 } ?: entry.view.layoutParams.height
                    handle.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaX = (event.rawX - downRawX).toInt()
                    val deltaY = (event.rawY - downRawY).toInt()
                    resizeWindow(entry.view, startWidth + deltaX, startHeight + deltaY)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handle.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }
    }

    private fun resizeWindow(view: FrameLayout, targetWidth: Int, targetHeight: Int) {
        val parentWidth = container.width
        val parentHeight = container.height
        val maxWidth = if (parentWidth > 0) (parentWidth - safeLeft - safeRight).coerceAtLeast(minWidthPx) else Int.MAX_VALUE
        val maxHeight = if (parentHeight > 0) (parentHeight - safeTop - safeBottom).coerceAtLeast(minHeightPx) else Int.MAX_VALUE

        val lp = view.layoutParams
        lp.width = targetWidth.coerceIn(minWidthPx, maxWidth)
        lp.height = targetHeight.coerceIn(minHeightPx, maxHeight)
        view.layoutParams = lp
        clampWindowBounds(view)
    }

    private fun clampWindowBounds(view: FrameLayout) {
        val parentWidth = container.width
        val parentHeight = container.height
        if (parentWidth <= 0 || parentHeight <= 0) return

        val width = view.layoutParams.width.coerceAtLeast(minWidthPx)
            .coerceAtMost((parentWidth - safeLeft - safeRight).coerceAtLeast(minWidthPx))
        val height = view.layoutParams.height.coerceAtLeast(minHeightPx)
            .coerceAtMost((parentHeight - safeTop - safeBottom).coerceAtLeast(minHeightPx))

        if (view.layoutParams.width != width || view.layoutParams.height != height) {
            view.layoutParams.width = width
            view.layoutParams.height = height
            view.requestLayout()
        }

        val maxX = (parentWidth - safeRight - width).toFloat().coerceAtLeast(safeLeft.toFloat())
        val maxY = (parentHeight - safeBottom - height).toFloat().coerceAtLeast(safeTop.toFloat())

        view.x = view.x.coerceIn(safeLeft.toFloat(), maxX)
        view.y = view.y.coerceIn(safeTop.toFloat(), maxY)
    }

    private fun updateMuteIcon(button: ImageButton, muted: Boolean) {
        button.setImageResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on)
        val color = ContextCompat.getColor(
            context,
            if (muted) R.color.player_text_secondary else R.color.accent_primary
        )
        button.setColorFilter(color)
    }

    private fun updateLoopIcon(button: ImageButton, looping: Boolean) {
        val color = ContextCompat.getColor(
            context,
            if (looping) R.color.accent_primary else R.color.player_text_secondary
        )
        button.setColorFilter(color)
    }

    private class PipWindowEntry(
        val id: Int,
        val view: FrameLayout,
        val activeDot: View?,
        var player: ExoPlayer,
        val playerView: PlayerView,
        val mediaItem: MediaItem,
        val sourceUri: Uri,
        val sourceMimeType: String?,
        var decoderMode: AdaptivePlaybackSupport.DecoderMode,
        val btnPlayPause: ImageButton,
        var isMuted: Boolean,
        var isLooping: Boolean,
        var released: Boolean = false,
        var notifiedSoftwareFallback: Boolean = false
    )

    companion object {
        private const val TAG = "MultiPipManager"
        private const val MIN_WIDTH_DP = 220
        private const val MIN_HEIGHT_DP = 156
        private const val DEFAULT_WIDTH_DP = 264
        private const val DEFAULT_HEIGHT_DP = 200
        private const val CASCADE_OFFSET_DP = 26
    }
}
