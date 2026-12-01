package com.nhs.callcapture.capture

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.Prefs
import com.nhs.callcapture.R
import com.nhs.callcapture.calls.CallLogLookup
import com.nhs.callcapture.calls.VoipCallNotes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * On-demand foreground service woken by the privileged daemon via `am start-foreground-service`
 * when a call starts or a recording finishes, so CallCapture needs no permanent 24/7 notification.
 */
class CallMonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = (application as? CallCaptureApp)?.prefs ?: Prefs(this)
        val action = intent?.action.orEmpty()

        // Always enter foreground immediately to satisfy Android 12+ startForegroundService contract
        startForeground(
            NOTIF_ID,
            buildStatusNotification("CallCapture", "Syncing call recording…"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )

        val externalWake = action == ACTION_CALL_STARTED || action == ACTION_RECORDING_READY
        if (externalWake) {
            val providedToken = intent?.getStringExtra("token").orEmpty()
            val expectedToken = prefs.getLaunchToken()
            if (providedToken != expectedToken) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }

        when (action) {
            ACTION_CALL_STARTED -> {
                val mode = intent?.getStringExtra("mode").orEmpty()
                val pkg = intent?.getStringExtra("pkg").orEmpty()
                val label = RecordingSaver.appMetaFor(mode, pkg).displayLabel
                val nm = getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIF_ID, buildStatusNotification("Recording $label call", "Two-way capture active"))
            }

            ACTION_RECORDING_READY, ACTION_SYNC_PENDING -> {
                val callerHint = intent?.getStringExtra("caller_name").orEmpty()
                val directionHint = intent?.getStringExtra("direction").orEmpty()
                scope.launch {
                    try {
                        syncPendingRecordings(prefs, callerHint, directionHint)
                    } finally {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(startId)
                    }
                }
            }

            else -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }

        return START_NOT_STICKY
    }

    private fun syncPendingRecordings(prefs: Prefs, callerHint: String, directionHint: String) {
        RecordingSaver.cleanupAbandonedJournal(this)
        val client = DaemonClient(this, prefs)
        val stagedList = client.listRecordings()
        if (stagedList.isEmpty()) return

        var savedCount = 0
        for (staged in stagedList) {
            val partFile = RecordingSaver.getTempFile(this, staged.id, staged.format)
            if (client.fetchRecording(staged.id, partFile)) {
                val (resolvedCaller, resolvedDir) = resolveCallerMetadata(
                    staged = staged,
                    callerHint = callerHint,
                    directionHint = directionHint
                )
                val saved = RecordingSaver.saveStagedRecording(
                    context = this,
                    staged = staged,
                    tempFile = partFile,
                    callerName = resolvedCaller,
                    direction = resolvedDir
                )
                if (saved != null) {
                    savedCount++
                    client.deleteRecording(staged.id)
                } else {
                    partFile.delete()
                }
            } else {
                partFile.delete()
            }
        }

        if (savedCount > 0) {
            sendBroadcast(
                Intent(ACTION_RECORDINGS_UPDATED)
                    .setPackage(packageName)
                    .putExtra("saved_count", savedCount)
            )
        }
    }

    private fun resolveCallerMetadata(
        staged: StagedRecording,
        callerHint: String,
        directionHint: String
    ): Pair<String, String> {
        if (callerHint.isNotBlank() || directionHint.isNotBlank()) {
            return callerHint to directionHint
        }
        return if (staged.mode == "voice_call") {
            val match = CallLogLookup.findMatch(this, staged.createdAtMs, staged.durationMs)
            (match?.displayName.orEmpty()) to (match?.direction.orEmpty())
        } else {
            val note = VoipCallNotes.consumeRecentNote(staged.pkg)
            (note?.callerName.orEmpty()) to (note?.direction.orEmpty())
        }
    }

    private fun buildStatusNotification(title: String, body: String): Notification =
        NotificationCompat.Builder(this, CallCaptureApp.CHANNEL_MONITOR)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setSilent(true)
            .build()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CALL_STARTED = "com.nhs.callcapture.ACTION_CALL_STARTED"
        const val ACTION_RECORDING_READY = "com.nhs.callcapture.ACTION_RECORDING_READY"
        const val ACTION_SYNC_PENDING = "com.nhs.callcapture.ACTION_SYNC_PENDING"
        const val ACTION_RECORDINGS_UPDATED = "com.nhs.callcapture.ACTION_RECORDINGS_UPDATED"
        private const val NOTIF_ID = 4201

        fun syncNow(context: Context) {
            val intent = Intent(context, CallMonitorService::class.java).apply {
                action = ACTION_SYNC_PENDING
            }
            context.startForegroundService(intent)
        }
    }
}
