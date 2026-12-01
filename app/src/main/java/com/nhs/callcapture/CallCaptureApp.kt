package com.nhs.callcapture

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.nhs.callcapture.capture.RecorderKeepAlive
import org.conscrypt.Conscrypt
import java.security.Security

class CallCaptureApp : Application() {

    lateinit var prefs: Prefs
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        installConscrypt()
        createNotificationChannels()
        if (prefs.autoEnabled) {
            RecorderKeepAlive.schedulePeriodic(this)
        }
    }

    private fun installConscrypt() {
        runCatching {
            if (Security.getProvider("Conscrypt") == null) {
                Security.insertProviderAt(Conscrypt.newProvider(), 1)
            }
        }
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val monitor = NotificationChannel(
            CHANNEL_MONITOR,
            "Call Recording Status",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shown briefly while capturing or saving a call recording"
            setShowBadge(false)
        }
        val pairing = NotificationChannel(
            CHANNEL_PAIRING,
            "Wireless Debugging Setup",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Used to enter the 6-digit Wireless Debugging pairing code"
        }
        val playback = NotificationChannel(
            CHANNEL_PLAYBACK,
            "Recording Playback",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Audio playback controls for saved recordings"
            setShowBadge(false)
        }
        val updates = NotificationChannel(
            CHANNEL_UPDATES,
            "App Updates",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notifications when a new CallCapture release is available on GitHub"
        }
        nm.createNotificationChannels(listOf(monitor, pairing, playback, updates))
    }

    companion object {
        const val CHANNEL_MONITOR = "callcapture_monitor"
        const val CHANNEL_PAIRING = "callcapture_pairing"
        const val CHANNEL_PLAYBACK = "callcapture_playback"
        const val CHANNEL_UPDATES = "callcapture_updates"

        @Volatile
        lateinit var instance: CallCaptureApp
            private set
    }
}
