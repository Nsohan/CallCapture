package com.nhs.callcapture.playback

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.R
import com.nhs.callcapture.ui.MainActivity

/**
 * Media-playback foreground service so recordings continue playing reliably when the screen turns off.
 */
class PlaybackService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                AudioPlayerController.toggleCurrentPauseResume(this)
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                AudioPlayerController.stop(this)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: AudioPlayerController.state.value.title
                val playing = intent?.getBooleanExtra(EXTRA_PLAYING, true) ?: true
                startForeground(
                    NOTIF_ID,
                    buildNotification(title.ifBlank { "Recording" }, playing),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(title: String, isPlaying: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = Intent(this, PlaybackService::class.java).apply { action = ACTION_TOGGLE }
        val togglePi = PendingIntent.getService(
            this,
            1,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, PlaybackService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CallCaptureApp.CHANNEL_PLAYBACK)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(if (isPlaying) "Playing call recording" else "Paused")
            .setContentIntent(openPi)
            .setOngoing(isPlaying)
            .setSilent(true)
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "Pause" else "Play",
                togglePi
            )
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPi)
            .build()
    }

    companion object {
        private const val NOTIF_ID = 4203
        private const val ACTION_PLAY_UPDATE = "com.nhs.callcapture.PLAYBACK_UPDATE"
        private const val ACTION_TOGGLE = "com.nhs.callcapture.PLAYBACK_TOGGLE"
        private const val ACTION_STOP = "com.nhs.callcapture.PLAYBACK_STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PLAYING = "playing"

        fun startOrUpdate(context: Context, title: String, isPlaying: Boolean) {
            val intent = Intent(context, PlaybackService::class.java).apply {
                action = ACTION_PLAY_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PLAYING, isPlaying)
            }
            context.startForegroundService(intent)
        }

        fun updateNotification(context: Context, title: String, isPlaying: Boolean) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val svcIntent = Intent(context, PlaybackService::class.java).apply {
                action = ACTION_PLAY_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PLAYING, isPlaying)
            }
            runCatching { context.startService(svcIntent) }.onFailure {
                nm.cancel(NOTIF_ID)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, PlaybackService::class.java))
            }
        }
    }
}
