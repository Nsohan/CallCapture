package com.nhs.callcapture.capture

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.Prefs
import com.nhs.callcapture.R
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val tagName: String,
    val title: String,
    val notes: String,
    val releaseUrl: String,
    val downloadUrl: String,
    val isNewer: Boolean
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

object UpdateChecker {

    const val REPO_URL = "https://github.com/Nsohan/CallCapture"
    private const val LATEST_API = "https://api.github.com/repos/Nsohan/CallCapture/releases/latest"
    private const val CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private const val UPDATE_NOTIF_ID = 4204

    fun getCurrentVersionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
    }.getOrDefault("1.0.0")

    fun checkIfDueAndNotify(context: Context) {
        val prefs = (context.applicationContext as? CallCaptureApp)?.prefs ?: Prefs(context)
        val now = System.currentTimeMillis()
        if (now - prefs.lastUpdateCheckMs < CHECK_INTERVAL_MS) return

        val res = checkLatest(context, notifyIfNewer = true)
        if (res !is UpdateCheckResult.Error) {
            prefs.lastUpdateCheckMs = now
        }
    }

    fun checkLatest(context: Context, notifyIfNewer: Boolean): UpdateCheckResult {
        val prefs = (context.applicationContext as? CallCaptureApp)?.prefs ?: Prefs(context)
        val currentVersion = getCurrentVersionName(context)

        return runCatching {
            val conn = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "CallCapture-Android/$currentVersion")
            }
            val code = conn.responseCode
            if (code == 404) {
                conn.disconnect()
                return UpdateCheckResult.UpToDate(currentVersion)
            }
            if (code !in 200..299) {
                conn.disconnect()
                return UpdateCheckResult.Error("GitHub returned HTTP $code")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val json = JSONObject(body)
            val tagName = json.optString("tag_name").trim()
            val title = json.optString("name").ifBlank { tagName }
            val notes = json.optString("body").trim()
            val htmlUrl = json.optString("html_url").ifBlank { "$REPO_URL/releases" }

            var apkUrl = ""
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
            }

            val newer = isNewerVersion(tagName, currentVersion)
            val release = ReleaseInfo(
                tagName = tagName,
                title = title,
                notes = notes,
                releaseUrl = htmlUrl,
                downloadUrl = apkUrl.ifBlank { htmlUrl },
                isNewer = newer
            )

            prefs.lastUpdateCheckMs = System.currentTimeMillis()
            if (newer) {
                if (notifyIfNewer && prefs.lastNotifiedUpdateTag != tagName) {
                    showUpdateNotification(context, release)
                    prefs.lastNotifiedUpdateTag = tagName
                }
                UpdateCheckResult.UpdateAvailable(release)
            } else {
                UpdateCheckResult.UpToDate(currentVersion)
            }
        }.getOrElse { err ->
            UpdateCheckResult.Error(err.message ?: "Unable to check for updates")
        }
    }

    fun showUpdateNotification(context: Context, release: ReleaseInfo) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pi = PendingIntent.getActivity(
            context,
            UPDATE_NOTIF_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CallCaptureApp.CHANNEL_UPDATES)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("CallCapture Update Available")
            .setContentText("${release.title} is available on GitHub. Tap to download.")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        context.getSystemService(NotificationManager::class.java)?.notify(UPDATE_NOTIF_ID, notif)
    }

    internal fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = parseVersionParts(remoteTag)
        val localParts = parseVersionParts(currentVersion)
        if (remoteParts.isEmpty() || localParts.isEmpty()) return false
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }

    private fun parseVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split('.').mapNotNull { it.toIntOrNull() }
    }
}
