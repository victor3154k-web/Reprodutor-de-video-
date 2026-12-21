package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.abs

/**
 * Controlador modular de gestos, HUD e barra de controles do player escuro One UI 6/7:
 * - Toque simples: mostra/oculta controles (auto-oculta durante a reprodução)
 * - Duplo toque esquerda/direita: retrocede/avança 10s com animação circular sutil
 * - Arrasto horizontal: busca precisa na linha do tempo
 * - Arrasto vertical esquerda: brilho da tela
 * - Arrasto vertical direita: volume de mídia
 * - Bloqueio temporário da tela e repetição A-B
 */
internal class PlayerGestureController(
    private val activity: Activity,
    private val gestureSurface: View,
    private val controlsOverlay: View,
    private val btnUnlock: ImageButton,
    private val btnLock: ImageButton,
    private val btnPlayPause: ImageButton,
    private val seekBar: SeekBar,
    private val tvPosition: TextView,
    private val tvDuration: TextView,
    private val doubleTapLeft: View,
    private val doubleTapRight: View,
    private val tvDoubleTapLeft: TextView,
    private val tvDoubleTapRight: TextView,
    private val gestureHud: View,
    private val ivHudIcon: ImageView,
    private val tvHudText: TextView,
    private val pbHud: ProgressBar,
    private val getPlayer: () -> ExoPlayer?,
    private val onAbStateChanged: (pointA: Long?, pointB: Long?) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    var isLocked: Boolean = false
        private set

    var abPointA: Long? = null
        private set

    var abPointB: Long? = null
        private set

    private var controlsVisible = true
    private var isScrubbingSeekBar = false
    private var currentBrightness: Float = 0.5f
    private var accumulatedLeftSec = 0
    private var accumulatedRightSec = 0

    private val autoHideRunnable = Runnable {
        val player = getPlayer()
        if (!isScrubbingSeekBar && player != null && player.isPlaying) {
            setControlsVisible(false)
        }
    }

    private val hideHudRunnable = Runnable {
        gestureHud.animate().alpha(0f).setDuration(150L).withEndAction {
            gestureHud.visibility = View.GONE
            gestureHud.alpha = 1f
        }.start()
    }

    private val resetDoubleTapLeft = Runnable {
        accumulatedLeftSec = 0
        doubleTapLeft.animate().alpha(0f).setDuration(180L).withEndAction {
            doubleTapLeft.visibility = View.GONE
        }.start()
    }

    private val resetDoubleTapRight = Runnable {
        accumulatedRightSec = 0
        doubleTapRight.animate().alpha(0f).setDuration(180L).withEndAction {
            doubleTapRight.visibility = View.GONE
        }.start()
    }

    private val tickerRunnable = object : Runnable {
        override fun run() {
            val player = getPlayer()
            if (player != null) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                val dur = player.duration.takeIf { it > 0L } ?: 0L

                // Repetição A-B automática
                val pointA = abPointA
                val pointB = abPointB
                if (pointA != null && pointB != null && pointB > pointA + 300L && pos >= pointB) {
                    player.seekTo(pointA)
                }

                if (!isScrubbingSeekBar) {
                    tvPosition.text = VideoLibraryRepository.formatDuration(pos)
                    tvDuration.text = VideoLibraryRepository.formatDuration(dur)
                    if (dur > 0L) {
                        seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                    } else {
                        seekBar.progress = 0
                    }
                }
                updatePlayPauseIcon(player.isPlaying)
            }
            handler.postDelayed(this, 300L)
        }
    }

    init {
        val attrs = activity.window.attributes
        currentBrightness = if (attrs.screenBrightness in 0.01f..1f) attrs.screenBrightness else 0.5f

        btnLock.setOnClickListener { setLocked(true) }
        btnUnlock.setOnClickListener { setLocked(false) }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val dur = getPlayer()?.duration?.takeIf { it > 0L } ?: return
                val target = (dur * progress) / 1000L
                tvPosition.text = VideoLibraryRepository.formatDuration(target)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                isScrubbingSeekBar = true
                handler.removeCallbacks(autoHideRunnable)
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
                isScrubbingSeekBar = false
                val player = getPlayer()
                val dur = player?.duration?.takeIf { it > 0L } ?: 0L
                if (player != null && dur > 0L) {
                    val target = (dur * (bar?.progress ?: 0)) / 1000L
                    player.seekTo(target)
                }
                scheduleAutoHide()
            }
        })

        attachGestures()
    }

    fun startTicker() {
        handler.removeCallbacks(tickerRunnable)
        handler.post(tickerRunnable)
        setControlsVisible(true)
        scheduleAutoHide()
    }

    fun stopTicker() {
        handler.removeCallbacks(tickerRunnable)
        handler.removeCallbacks(autoHideRunnable)
        handler.removeCallbacks(hideHudRunnable)
    }

    fun resetAbRepeat() {
        abPointA = null
        abPointB = null
        onAbStateChanged(null, null)
    }

    /**
     * Avança o ciclo de repetição A-B: sem ponto -> define A -> define B (ativa) -> limpa.
     */
    fun cycleAbRepeat(): String {
        val player = getPlayer() ?: return activity.getString(R.string.ab_cleared)
        val pos = player.currentPosition.coerceAtLeast(0L)
        return when {
            abPointA == null -> {
                abPointA = pos
                abPointB = null
                onAbStateChanged(abPointA, abPointB)
                activity.getString(R.string.ab_set_a, VideoLibraryRepository.formatDuration(pos))
            }
            abPointB == null -> {
                val a = abPointA ?: 0L
                if (pos > a + 500L) {
                    abPointB = pos
                    onAbStateChanged(abPointA, abPointB)
                    activity.getString(
                        R.string.ab_set_b,
                        VideoLibraryRepository.formatDuration(a),
                        VideoLibraryRepository.formatDuration(pos)
                    )
                } else {
                    abPointA = pos
                    onAbStateChanged(abPointA, null)
                    activity.getString(R.string.ab_set_a, VideoLibraryRepository.formatDuration(pos))
                }
            }
            else -> {
                resetAbRepeat()
                activity.getString(R.string.ab_cleared)
            }
        }
    }

    fun setLocked(locked: Boolean) {
        isLocked = locked
        if (locked) {
            setControlsVisible(false)
            btnUnlock.visibility = View.VISIBLE
            btnUnlock.alpha = 1f
            showHud(R.drawable.ic_lock, activity.getString(R.string.player_locked_toast), -1)
        } else {
            btnUnlock.visibility = View.GONE
            setControlsVisible(true)
            scheduleAutoHide()
            showHud(R.drawable.ic_unlock, activity.getString(R.string.player_unlocked_toast), -1)
        }
    }

    fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        if (visible) {
            controlsOverlay.visibility = View.VISIBLE
            controlsOverlay.animate().alpha(1f).setDuration(180L).start()
            scheduleAutoHide()
        } else {
            handler.removeCallbacks(autoHideRunnable)
            controlsOverlay.animate().alpha(0f).setDuration(180L).withEndAction {
                if (!controlsVisible) controlsOverlay.visibility = View.GONE
            }.start()
        }
    }

    fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideRunnable)
        if (!isLocked && controlsVisible && getPlayer()?.isPlaying == true) {
            handler.postDelayed(autoHideRunnable, 3_400L)
        }
    }

    fun updatePlayPauseIcon(isPlaying: Boolean) {
        btnPlayPause.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachGestures() {
        var downX = 0f
        var downY = 0f
        var gestureMode = GestureMode.NONE
        var startPositionMs = 0L
        var startVolumeFloat = 0f
        var startBrightness = 0.5f
        val slopPx = (18f * activity.resources.displayMetrics.density)

        val tapDetector = GestureDetector(
            activity,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (isLocked) {
                        val show = btnUnlock.visibility != View.VISIBLE
                        btnUnlock.visibility = if (show) View.VISIBLE else View.GONE
                        return true
                    }
                    setControlsVisible(!controlsVisible)
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (isLocked) return true
                    val width = gestureSurface.width.coerceAtLeast(1)
                    if (e.x < width * 0.45f) {
                        performRelativeSeek(-10_000L, isLeft = true)
                    } else if (e.x > width * 0.55f) {
                        performRelativeSeek(10_000L, isLeft = false)
                    } else {
                        val player = getPlayer()
                        if (player != null) {
                            if (player.isPlaying) player.pause() else player.play()
                            setControlsVisible(true)
                        }
                    }
                    return true
                }

                override fun onDown(e: MotionEvent): Boolean = true
            }
        )

        gestureSurface.setOnTouchListener { _, event ->
            tapDetector.onTouchEvent(event)
            if (isLocked) return@setOnTouchListener true

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    gestureMode = GestureMode.NONE
                    startPositionMs = getPlayer()?.currentPosition?.coerceAtLeast(0L) ?: 0L
                    startVolumeFloat = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                    startBrightness = currentBrightness
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (gestureMode == GestureMode.NONE && (abs(dx) > slopPx || abs(dy) > slopPx)) {
                        gestureMode = if (abs(dx) > abs(dy) * 1.15f) {
                            GestureMode.SEEK
                        } else if (downX < gestureSurface.width / 2f) {
                            GestureMode.BRIGHTNESS
                        } else {
                            GestureMode.VOLUME
                        }
                    }

                    when (gestureMode) {
                        GestureMode.SEEK -> {
                            val player = getPlayer() ?: return@setOnTouchListener true
                            val dur = player.duration.takeIf { it > 0L } ?: return@setOnTouchListener true
                            val width = gestureSurface.width.coerceAtLeast(1).toFloat()
                            val deltaMs = ((dx / width) * 90_000f).toLong()
                            val targetMs = (startPositionMs + deltaMs).coerceIn(0L, dur)
                            val deltaSec = (deltaMs / 1000L).toInt()
                            val label = if (deltaSec >= 0) {
                                "${VideoLibraryRepository.formatDuration(targetMs)}  (+${deltaSec}s)"
                            } else {
                                "${VideoLibraryRepository.formatDuration(targetMs)}  (${deltaSec}s)"
                            }
                            player.seekTo(targetMs)
                            showHud(
                                if (deltaSec >= 0) R.drawable.ic_forward_10 else R.drawable.ic_replay_10,
                                label,
                                ((targetMs * 100L) / dur).toInt().coerceIn(0, 100)
                            )
                        }
                        GestureMode.BRIGHTNESS -> {
                            val height = gestureSurface.height.coerceAtLeast(1).toFloat()
                            val delta = (-dy / (height * 0.72f))
                            currentBrightness = (startBrightness + delta).coerceIn(0.05f, 1f)
                            val lp = activity.window.attributes
                            lp.screenBrightness = currentBrightness
                            activity.window.attributes = lp
                            val pct = (currentBrightness * 100f).toInt().coerceIn(5, 100)
                            showHud(
                                R.drawable.ic_brightness,
                                activity.getString(R.string.player_brightness_format, pct),
                                pct
                            )
                        }
                        GestureMode.VOLUME -> {
                            val height = gestureSurface.height.coerceAtLeast(1).toFloat()
                            val delta = (-dy / (height * 0.72f)) * maxVolume
                            val newVol = (startVolumeFloat + delta).toInt().coerceIn(0, maxVolume)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0)
                            val pct = ((newVol.toFloat() / maxVolume.toFloat()) * 100f).toInt().coerceIn(0, 100)
                            showHud(
                                if (newVol == 0) R.drawable.ic_volume_off else R.drawable.ic_volume_on,
                                activity.getString(R.string.player_volume_format, pct),
                                pct
                            )
                        }
                        GestureMode.NONE -> Unit
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (gestureMode != GestureMode.NONE) {
                        gestureMode = GestureMode.NONE
                        scheduleAutoHide()
                    }
                }
            }
            true
        }
    }

    private fun performRelativeSeek(deltaMs: Long, isLeft: Boolean) {
        val player = getPlayer() ?: return
        val dur = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = (player.currentPosition + deltaMs).coerceIn(0L, dur)
        player.seekTo(target)

        if (isLeft) {
            accumulatedLeftSec += 10
            tvDoubleTapLeft.text = activity.getString(R.string.player_seek_delta_minus, accumulatedLeftSec)
            doubleTapLeft.visibility = View.VISIBLE
            doubleTapLeft.scaleX = 0.85f
            doubleTapLeft.scaleY = 0.85f
            doubleTapLeft.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140L).start()
            handler.removeCallbacks(resetDoubleTapLeft)
            handler.postDelayed(resetDoubleTapLeft, 650L)
        } else {
            accumulatedRightSec += 10
            tvDoubleTapRight.text = activity.getString(R.string.player_seek_delta_plus, accumulatedRightSec)
            doubleTapRight.visibility = View.VISIBLE
            doubleTapRight.scaleX = 0.85f
            doubleTapRight.scaleY = 0.85f
            doubleTapRight.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140L).start()
            handler.removeCallbacks(resetDoubleTapRight)
            handler.postDelayed(resetDoubleTapRight, 650L)
        }
    }

    private fun showHud(iconRes: Int, label: String, progress: Int) {
        ivHudIcon.setImageResource(iconRes)
        ivHudIcon.setColorFilter(ContextCompat.getColor(activity, R.color.player_text_primary))
        tvHudText.text = label
        if (progress in 0..100) {
            pbHud.visibility = View.VISIBLE
            pbHud.progress = progress
        } else {
            pbHud.visibility = View.GONE
        }
        gestureHud.visibility = View.VISIBLE
        gestureHud.alpha = 1f
        handler.removeCallbacks(hideHudRunnable)
        handler.postDelayed(hideHudRunnable, 750L)
    }

    private enum class GestureMode { NONE, SEEK, BRIGHTNESS, VOLUME }
}
