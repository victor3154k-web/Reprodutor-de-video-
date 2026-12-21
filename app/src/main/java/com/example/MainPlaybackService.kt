package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper

/**
 * Serviço leve em primeiro plano (`mediaPlayback`) dedicado aos controles de mídia
 * em segundo plano e na tela bloqueada do player principal.
 *
 * Não cria um segundo ExoPlayer: reutiliza a [MediaSession] ligada diretamente ao
 * player ativo da [MainActivity], mantendo ID de notificação separado (4101) para
 * não interferir com o [MultiPipOverlayService] (4102).
 */
@OptIn(UnstableApi::class)
class MainPlaybackService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                activeCallbacks?.onStop()
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
            ACTION_PLAY_PAUSE -> {
                activeCallbacks?.onPlayPause()
                updateForegroundIfActive()
            }
            ACTION_PREV -> {
                activeCallbacks?.onPrev()
                updateForegroundIfActive()
            }
            ACTION_NEXT -> {
                activeCallbacks?.onNext()
                updateForegroundIfActive()
            }
            ACTION_SYNC -> {
                if (!updateForegroundIfActive()) {
                    stopForegroundAndSelf()
                    return START_NOT_STICKY
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun updateForegroundIfActive(): Boolean {
        val session = activeMediaSession ?: return false
        val player = session.player
        if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
            return false
        }
        val title = PlaybackDiagnostics.sanitizeFileName(currentSanitizedTitle)
        val notification = buildNotification(session, title, player.isPlaying)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        return runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            true
        }.onFailure { err ->
            Log.w(TAG, "Não foi possível promover notificação de mídia", err)
        }.getOrDefault(false)
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.media_notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.media_notif_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        session: MediaSession,
        safeTitle: String,
        isPlaying: Boolean
    ): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            10,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevPi = serviceActionPendingIntent(ACTION_PREV, 11)
        val playPausePi = serviceActionPendingIntent(ACTION_PLAY_PAUSE, 12)
        val nextPi = serviceActionPendingIntent(ACTION_NEXT, 13)
        val stopPi = serviceActionPendingIntent(ACTION_STOP, 14)

        val stateText = getString(
            if (isPlaying) R.string.media_state_playing else R.string.media_state_paused
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_play_film)
            .setContentTitle(safeTitle)
            .setContentText(stateText)
            .setContentIntent(openPi)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(isPlaying)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_skip_prev, getString(R.string.cd_player_prev), prevPi)
            .addAction(
                if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
                getString(R.string.cd_player_play_pause),
                playPausePi
            )
            .addAction(R.drawable.ic_skip_next, getString(R.string.cd_player_next), nextPi)
            .addAction(R.drawable.ic_close, getString(R.string.close), stopPi)
            .setStyle(
                MediaStyleNotificationHelper.MediaStyle(session)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, MainPlaybackService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    interface SessionCallbacks {
        fun onPlayPause()
        fun onPrev()
        fun onNext()
        fun onStop()
    }

    companion object {
        private const val TAG = "MainPlaybackService"
        const val CHANNEL_ID = "mediadoc_main_playback_channel"
        const val NOTIFICATION_ID = 4101

        const val ACTION_SYNC = "com.example.media.ACTION_SYNC"
        const val ACTION_PLAY_PAUSE = "com.example.media.ACTION_PLAY_PAUSE"
        const val ACTION_PREV = "com.example.media.ACTION_PREV"
        const val ACTION_NEXT = "com.example.media.ACTION_NEXT"
        const val ACTION_STOP = "com.example.media.ACTION_STOP"

        @Volatile
        private var activeMediaSession: MediaSession? = null

        @Volatile
        private var activeCallbacks: SessionCallbacks? = null

        @Volatile
        private var currentSanitizedTitle: String = "MediaDoc Player"

        fun attachAndSync(
            context: Context,
            session: MediaSession,
            rawTitle: String,
            callbacks: SessionCallbacks
        ) {
            activeMediaSession = session
            activeCallbacks = callbacks
            currentSanitizedTitle = PlaybackDiagnostics.sanitizeFileName(rawTitle)
            val intent = Intent(context, MainPlaybackService::class.java).apply {
                action = ACTION_SYNC
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { err ->
                Log.w(TAG, "Falha ao sincronizar serviço de mídia", err)
            }
        }

        fun updateTitle(context: Context, rawTitle: String) {
            currentSanitizedTitle = PlaybackDiagnostics.sanitizeFileName(rawTitle)
            if (activeMediaSession == null) return
            val intent = Intent(context, MainPlaybackService::class.java).apply {
                action = ACTION_SYNC
            }
            runCatching { context.startService(intent) }
        }

        fun detachAndStop(context: Context) {
            activeMediaSession = null
            activeCallbacks = null
            runCatching { context.stopService(Intent(context, MainPlaybackService::class.java)) }
        }
    }
}
