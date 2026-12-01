package com.nhs.callcapture.bootstrap

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service that lets the user enter the 6-digit Wireless Debugging
 * pairing code directly from a notification RemoteInput while keeping the
 * System Settings pairing dialog visible on screen.
 */
class AdbPairingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SUBMIT_CODE -> {
                val reply = RemoteInput.getResultsFromIntent(intent)
                val code = reply?.getCharSequence(KEY_PAIRING_CODE)?.toString()?.trim().orEmpty()
                handlePairingCode(code)
            }
            ACTION_CANCEL -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            else -> {
                val notif = buildPromptNotification("Open Wireless Debugging → Pair device with pairing code")
                startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            }
        }
        return START_NOT_STICKY
    }

    private fun handlePairingCode(rawCode: String) {
        val code = rawCode.filter { it.isDigit() }
        if (code.length != 6) {
            updateNotification("Invalid code ($rawCode). Enter the 6-digit pairing code.")
            return
        }
        updateNotification("Discovering Wireless Debugging pairing service…")

        scope.launch {
            val endpoint = MdnsDiscovery.discoverPairing(this@AdbPairingService, 7000L)
            if (endpoint == null) {
                updateNotification("Pairing service not found. Keep the pairing code dialog open and retry.")
                return@launch
            }
            val adb = AdbShell.getInstance(this@AdbPairingService)
            val ok = runCatching {
                adb.pairAndConnect("127.0.0.1", endpoint.port, code) ||
                    (endpoint.host != "127.0.0.1" && adb.pairAndConnect(endpoint.host, endpoint.port, code))
            }.getOrDefault(false)

            if (!ok) {
                updateNotification("Pairing failed on port ${endpoint.port}. Re-open pairing code dialog and try again.")
                return@launch
            }

            val result = BootstrapManager.ensureDaemonRunning(this@AdbPairingService)
            val nm = getSystemService(NotificationManager::class.java)
            val doneNotif = NotificationCompat.Builder(this@AdbPairingService, CallCaptureApp.CHANNEL_PAIRING)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("CallCapture Paired")
                .setContentText(result.summary)
                .setAutoCancel(true)
                .build()
            stopForeground(STOP_FOREGROUND_DETACH)
            nm?.notify(NOTIF_ID, doneNotif)
            sendBroadcast(Intent(ACTION_PAIRING_RESULT).setPackage(packageName).putExtra("success", result.isReady))
            stopSelf()
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIF_ID, buildPromptNotification(text))
    }

    private fun buildPromptNotification(message: String): Notification {
        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel("6-digit pairing code")
            .build()

        val submitIntent = Intent(this, AdbPairingService::class.java).apply {
            action = ACTION_SUBMIT_CODE
        }
        val submitPi = PendingIntent.getService(
            this,
            1,
            submitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val pairAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "Enter Code",
            submitPi
        ).addRemoteInput(remoteInput).build()

        val cancelIntent = Intent(this, AdbPairingService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPi = PendingIntent.getService(
            this,
            2,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CallCaptureApp.CHANNEL_PAIRING)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Pair Wireless Debugging")
            .setContentText(message)
            .setOngoing(true)
            .addAction(pairAction)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPi)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.nhs.callcapture.ACTION_START_PAIRING"
        const val ACTION_SUBMIT_CODE = "com.nhs.callcapture.ACTION_SUBMIT_CODE"
        const val ACTION_CANCEL = "com.nhs.callcapture.ACTION_CANCEL_PAIRING"
        const val ACTION_PAIRING_RESULT = "com.nhs.callcapture.ACTION_PAIRING_RESULT"
        private const val KEY_PAIRING_CODE = "pairing_code"
        private const val NOTIF_ID = 4202

        fun start(context: Context) {
            val intent = Intent(context, AdbPairingService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }
    }
}
