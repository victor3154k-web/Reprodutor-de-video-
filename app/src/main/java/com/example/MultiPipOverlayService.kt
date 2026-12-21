package com.example

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Serviço em primeiro plano (mediaPlayback) que mantém múltiplas janelas PiP flutuantes
 * e redimensionáveis abertas sobre outros aplicativos, mesmo com o MediaDoc Player em segundo plano.
 * Sem limite artificial de quantidade de janelas.
 */
class MultiPipOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var themedContext: Context
    private val windows = mutableListOf<OverlayPipEntry>()
    private var nextWindowId = 1

    private var density = 1f
    private var minWidthPx = 0
    private var minHeightPx = 0
    private var defaultWidthPx = 0
    private var defaultHeightPx = 0
    private var cascadeOffsetPx = 0

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        themedContext = ContextThemeWrapper(this, R.style.Theme_MyApplication)
        density = resources.displayMetrics.density
        minWidthPx = (MIN_WIDTH_DP * density).toInt()
        minHeightPx = (MIN_HEIGHT_DP * density).toInt()
        defaultWidthPx = (DEFAULT_WIDTH_DP * density).toInt()
        defaultHeightPx = (DEFAULT_HEIGHT_DP * density).toInt()
        cascadeOffsetPx = (CASCADE_OFFSET_DP * density).toInt()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CLOSE_ALL -> {
                closeAllWindows()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_ADD_WINDOW -> {
                if (!canDrawOverlays(this)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                promoteToForeground()
                val uri = IntentCompat.getParcelableExtra(intent, EXTRA_URI, Uri::class.java)
                if (uri != null) {
                    val mimeType = intent.getStringExtra(EXTRA_MIME_TYPE)
                    val preferFfmpeg = intent.getBooleanExtra(EXTRA_PREFER_FFMPEG, false)
                    val startPositionMs = intent.getLongExtra(EXTRA_START_POSITION_MS, 0L)
                    val loopEnabled = intent.getBooleanExtra(EXTRA_LOOP_ENABLED, true)
                    val playWhenReady = intent.getBooleanExtra(EXTRA_PLAY_WHEN_READY, true)
                    val startMuted = intent.getBooleanExtra(EXTRA_START_MUTED, windows.isNotEmpty())
                    addOverlayWindow(
                        uri = uri,
                        mimeType = mimeType,
                        preferFfmpeg = preferFfmpeg,
                        startPositionMs = startPositionMs,
                        loopEnabled = loopEnabled,
                        playWhenReady = playWhenReady,
                        startMuted = startMuted
                    )
                }
            }
        }
        if (windows.isEmpty()) {
            stopSelf()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        closeAllWindows()
        super.onDestroy()
    }

    private fun promoteToForeground() {
        val notification = buildNotification(windows.size.coerceAtLeast(1))
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        }.onFailure { error ->
            Log.e(TAG, "Falha ao iniciar foreground service de PiP", error)
        }
    }

    private fun updateNotification() {
        if (windows.isEmpty()) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(windows.size))
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.pip_notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.pip_notif_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(count: Int): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val closeAllIntent = Intent(this, MultiPipOverlayService::class.java).apply {
            action = ACTION_CLOSE_ALL
        }
        val closePendingIntent = PendingIntent.getService(
            this,
            1,
            closeAllIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pip)
            .setContentTitle(getString(R.string.pip_notif_title, count))
            .setContentText(getString(R.string.pip_notif_text))
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                R.drawable.ic_close,
                getString(R.string.pip_notif_action_close),
                closePendingIntent
            )
            .build()
    }

    @OptIn(UnstableApi::class)
    private fun addOverlayWindow(
        uri: Uri,
        mimeType: String?,
        preferFfmpeg: Boolean,
        startPositionMs: Long,
        loopEnabled: Boolean,
        playWhenReady: Boolean,
        startMuted: Boolean
    ) {
        val windowNumber = nextWindowId++
        val inflater = LayoutInflater.from(themedContext)
        val windowView = inflater.inflate(R.layout.item_pip_window, null) as FrameLayout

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

        tvTitle.text = getString(R.string.pip_window_label_numbered, windowNumber)

        val mediaItem = MediaItem.Builder().setUri(uri).apply {
            if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
        }.build()

        val initialMode = AdaptivePlaybackSupport.initialMode(preferFfmpeg)
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val index = windows.size
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val layoutParams = WindowManager.LayoutParams(
            defaultWidthPx.coerceAtMost(screenWidth),
            defaultHeightPx.coerceAtMost(screenHeight),
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (((16 * density).toInt()) + (index % 5) * cascadeOffsetPx)
                .coerceIn(0, (screenWidth - width).coerceAtLeast(0))
            y = (((80 * density).toInt()) + (index % 5) * cascadeOffsetPx)
                .coerceIn(0, (screenHeight - height).coerceAtLeast(0))
        }

        val placeholderPlayer = AdaptivePlaybackSupport.buildExoPlayer(
            context = this,
            mode = initialMode,
            isPipWindow = true
        )

        val entry = OverlayPipEntry(
            id = windowNumber,
            view = windowView,
            activeDot = activeDot,
            params = layoutParams,
            player = placeholderPlayer,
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
            player = placeholderPlayer,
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
            val intent = Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_FROM_PIP
                data = entry.sourceUri
                putExtra(MainActivity.EXTRA_RESUME_POS_MS, pos)
                putExtra(MainActivity.EXTRA_MIME_TYPE_HINT, entry.sourceMimeType)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            removeWindow(entry)
            runCatching { startActivity(intent) }
        }

        btnClose.setOnClickListener {
            removeWindow(entry)
        }

        attachDragListener(headerBar, entry)
        attachDragAndPinchListener(playerView, entry)
        attachResizeHandleListener(resizeHandle, entry)

        val added = runCatching {
            windowManager.addView(windowView, layoutParams)
        }.onFailure { error ->
            Log.e(TAG, "Erro ao adicionar janela overlay", error)
            entry.playerView.player = null
            entry.player.release()
        }.isSuccess

        if (!added) return

        windows.add(entry)
        highlightFocus(entry)
        _windowCountFlow.value = windows.size
        updateNotification()
    }

    @OptIn(UnstableApi::class)
    private fun attachPlayerCallbacksAndStart(
        entry: OverlayPipEntry,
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
                        retryOverlayWithFallback(entry, nextMode)
                        return
                    }
                }
                val msg = if (AdaptivePlaybackSupport.isRecoverableDecoderError(error)) {
                    getString(R.string.error_codec_exhausted)
                } else {
                    getString(R.string.error_playback_failed, error.localizedMessage ?: error.errorCodeName)
                }
                Log.e(TAG, "Erro definitivo no PiP overlay #${entry.id}: ${error.message}", error)
                Toast.makeText(this@MultiPipOverlayService, msg, Toast.LENGTH_LONG).show()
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
    private fun retryOverlayWithFallback(
        entry: OverlayPipEntry,
        nextMode: AdaptivePlaybackSupport.DecoderMode
    ) {
        if (entry.released) return
        val resumePos = entry.player.currentPosition.coerceAtLeast(0L)
        val shouldPlay = entry.player.playWhenReady

        entry.playerView.player = null
        entry.player.release()

        entry.decoderMode = nextMode
        val replacement = AdaptivePlaybackSupport.buildExoPlayer(
            context = this,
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
            Toast.makeText(this, R.string.toast_sw_fallback_auto, Toast.LENGTH_SHORT).show()
        }
    }

    private fun removeWindow(entry: OverlayPipEntry) {
        if (!windows.remove(entry)) return
        entry.released = true
        entry.playerView.player = null
        entry.player.release()
        runCatching { windowManager.removeView(entry.view) }
        _windowCountFlow.value = windows.size
        if (windows.isEmpty()) {
            stopSelf()
        } else {
            highlightFocus(windows.last())
            updateNotification()
        }
    }

    private fun closeAllWindows() {
        val snapshot = windows.toList()
        windows.clear()
        snapshot.forEach { entry ->
            entry.released = true
            entry.playerView.player = null
            entry.player.release()
            runCatching { windowManager.removeView(entry.view) }
        }
        _windowCountFlow.value = 0
    }

    private fun bringToFront(target: OverlayPipEntry) {
        if (windows.lastOrNull() !== target && windows.remove(target)) {
            windows.add(target)
            runCatching {
                windowManager.removeView(target.view)
                windowManager.addView(target.view, target.params)
            }
        }
        highlightFocus(target)
    }

    private fun highlightFocus(target: OverlayPipEntry) {
        val activeColor = ContextCompat.getColor(themedContext, R.color.accent_primary)
        val inactiveColor = ContextCompat.getColor(themedContext, R.color.player_text_secondary)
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
    private fun attachDragListener(handle: View, entry: OverlayPipEntry) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0

        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    bringToFront(entry)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = entry.params.x
                    startY = entry.params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    moveWindow(entry, startX + (event.rawX - downRawX).toInt(), startY + (event.rawY - downRawY).toInt())
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragAndPinchListener(surface: View, entry: OverlayPipEntry) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var isScaling = false

        val scaleDetector = ScaleGestureDetector(
            themedContext,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    isScaling = true
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val factor = detector.scaleFactor
                    resizeWindow(
                        entry,
                        (entry.params.width * factor).toInt(),
                        (entry.params.height * factor).toInt()
                    )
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
                    startX = entry.params.x
                    startY = entry.params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isScaling && event.pointerCount == 1) {
                        moveWindow(
                            entry,
                            startX + (event.rawX - downRawX).toInt(),
                            startY + (event.rawY - downRawY).toInt()
                        )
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

    @SuppressLint("ClickableViewAccessibility")
    private fun attachResizeHandleListener(handle: View, entry: OverlayPipEntry) {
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
                    startWidth = entry.params.width
                    startHeight = entry.params.height
                    handle.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    resizeWindow(
                        entry,
                        startWidth + (event.rawX - downRawX).toInt(),
                        startHeight + (event.rawY - downRawY).toInt()
                    )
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

    private fun moveWindow(entry: OverlayPipEntry, targetX: Int, targetY: Int) {
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val maxX = (screenWidth - entry.params.width).coerceAtLeast(0)
        val maxY = (screenHeight - entry.params.height).coerceAtLeast(0)
        entry.params.x = targetX.coerceIn(0, maxX)
        entry.params.y = targetY.coerceIn(0, maxY)
        runCatching { windowManager.updateViewLayout(entry.view, entry.params) }
    }

    private fun resizeWindow(entry: OverlayPipEntry, targetWidth: Int, targetHeight: Int) {
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        entry.params.width = targetWidth.coerceIn(minWidthPx, screenWidth.coerceAtLeast(minWidthPx))
        entry.params.height = targetHeight.coerceIn(minHeightPx, screenHeight.coerceAtLeast(minHeightPx))
        val maxX = (screenWidth - entry.params.width).coerceAtLeast(0)
        val maxY = (screenHeight - entry.params.height).coerceAtLeast(0)
        entry.params.x = entry.params.x.coerceIn(0, maxX)
        entry.params.y = entry.params.y.coerceIn(0, maxY)
        runCatching { windowManager.updateViewLayout(entry.view, entry.params) }
    }

    private fun updateMuteIcon(button: ImageButton, muted: Boolean) {
        button.setImageResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on)
        val color = ContextCompat.getColor(
            themedContext,
            if (muted) R.color.player_text_secondary else R.color.accent_primary
        )
        button.setColorFilter(color)
    }

    private fun updateLoopIcon(button: ImageButton, looping: Boolean) {
        val color = ContextCompat.getColor(
            themedContext,
            if (looping) R.color.accent_primary else R.color.player_text_secondary
        )
        button.setColorFilter(color)
    }

    private class OverlayPipEntry(
        val id: Int,
        val view: FrameLayout,
        val activeDot: View?,
        val params: WindowManager.LayoutParams,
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
        private const val TAG = "MultiPipOverlayService"
        private const val CHANNEL_ID = "multi_pip_overlay_channel"
        private const val NOTIFICATION_ID = 4102

        const val ACTION_ADD_WINDOW = "com.example.action.ADD_PIP_WINDOW"
        const val ACTION_CLOSE_ALL = "com.example.action.CLOSE_ALL_PIP"

        private const val EXTRA_URI = "extra_uri"
        private const val EXTRA_MIME_TYPE = "extra_mime_type"
        private const val EXTRA_PREFER_FFMPEG = "extra_prefer_ffmpeg"
        private const val EXTRA_START_POSITION_MS = "extra_start_position_ms"
        private const val EXTRA_LOOP_ENABLED = "extra_loop_enabled"
        private const val EXTRA_PLAY_WHEN_READY = "extra_play_when_ready"
        private const val EXTRA_START_MUTED = "extra_start_muted"

        private const val MIN_WIDTH_DP = 220
        private const val MIN_HEIGHT_DP = 156
        private const val DEFAULT_WIDTH_DP = 264
        private const val DEFAULT_HEIGHT_DP = 200
        private const val CASCADE_OFFSET_DP = 24

        private val _windowCountFlow = MutableStateFlow(0)
        val windowCountFlow: StateFlow<Int> = _windowCountFlow.asStateFlow()

        fun canDrawOverlays(context: Context): Boolean {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        }

        fun addWindow(
            context: Context,
            uri: Uri,
            mimeType: String? = null,
            preferFfmpeg: Boolean = false,
            startPositionMs: Long = 0L,
            loopEnabled: Boolean = true,
            playWhenReady: Boolean = true,
            startMuted: Boolean = _windowCountFlow.value > 0
        ) {
            val intent = Intent(context, MultiPipOverlayService::class.java).apply {
                action = ACTION_ADD_WINDOW
                putExtra(EXTRA_URI, uri)
                putExtra(EXTRA_MIME_TYPE, mimeType)
                putExtra(EXTRA_PREFER_FFMPEG, preferFfmpeg)
                putExtra(EXTRA_START_POSITION_MS, startPositionMs)
                putExtra(EXTRA_LOOP_ENABLED, loopEnabled)
                putExtra(EXTRA_PLAY_WHEN_READY, playWhenReady)
                putExtra(EXTRA_START_MUTED, startMuted)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun closeAll(context: Context) {
            if (_windowCountFlow.value == 0) return
            val intent = Intent(context, MultiPipOverlayService::class.java).apply {
                action = ACTION_CLOSE_ALL
            }
            runCatching { context.startService(intent) }
        }
    }
}
