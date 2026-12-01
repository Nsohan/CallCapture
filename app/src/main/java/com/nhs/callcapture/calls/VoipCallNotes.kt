package com.nhs.callcapture.calls

import android.app.Notification
import android.app.Person
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.Prefs
import java.util.concurrent.ConcurrentHashMap

data class VoipCallNote(
    val pkg: String,
    val callerName: String,
    val direction: String,
    val updatedAtMs: Long,
    val endedAtMs: Long = 0L
)

/**
 * Extracts caller name & direction strictly from active call notifications of enabled VoIP apps.
 * Never persists raw notification text to disk.
 */
object VoipCallNotes {

    private const val STALE_TTL_MS = 10 * 60 * 1000L
    private val notes = ConcurrentHashMap<String, VoipCallNote>()

    fun onNotificationPosted(context: Context, sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        val appEntry = VoipApps.findByPackage(pkg) ?: return
        val prefs = (context.applicationContext as? CallCaptureApp)?.prefs ?: Prefs(context)
        if (!prefs.enabledVoipPackages.contains(pkg)) return

        val notification = sbn.notification ?: return
        if (!isCallNotification(notification)) return

        val note = parseCallNotification(pkg, appEntry.displayName, notification) ?: return
        notes[pkg] = note
    }

    fun onNotificationRemoved(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        val current = notes[pkg] ?: return
        notes[pkg] = current.copy(endedAtMs = System.currentTimeMillis())
    }

    fun consumeRecentNote(pkg: String, maxAgeMs: Long = STALE_TTL_MS): VoipCallNote? {
        val now = System.currentTimeMillis()
        val note = notes[pkg] ?: return null
        val refTime = if (note.endedAtMs > 0L) note.endedAtMs else note.updatedAtMs
        if (now - refTime > maxAgeMs) {
            notes.remove(pkg)
            return null
        }
        return note
    }

    internal fun isCallNotification(n: Notification): Boolean {
        if (n.category == Notification.CATEGORY_CALL) return true
        val extras = n.extras ?: return false
        if (extras.containsKey(Notification.EXTRA_CALL_TYPE)) return true
        if (extras.containsKey(Notification.EXTRA_CALL_PERSON)) return true
        if (n.fullScreenIntent != null) return true
        val isFgs = (n.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        if (isFgs) {
            val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
            if (template != "android.app.Notification\$MediaStyle") {
                return true
            }
        }
        return false
    }

    private fun parseCallNotification(
        pkg: String,
        appLabel: String,
        n: Notification
    ): VoipCallNote? {
        val extras = n.extras ?: return null
        val callType = if (extras.containsKey(Notification.EXTRA_CALL_TYPE)) {
            extras.getInt(Notification.EXTRA_CALL_TYPE, -1)
        } else {
            -1
        }
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        val direction = when (callType) {
            1, 3 -> "incoming" // CALL_TYPE_INCOMING / CALL_TYPE_SCREENING
            2 -> "outgoing"    // CALL_TYPE_OUTGOING
            else -> inferDirectionFromText("$text $subText")
        }

        val personName = extractCallPersonName(n)
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString().orEmpty()

        val candidate = listOf(personName, convTitle, rawTitle)
            .map { cleanCallerCandidate(it, appLabel) }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()

        if (candidate.isEmpty() && direction.isEmpty()) {
            return null
        }

        return VoipCallNote(
            pkg = pkg,
            callerName = candidate,
            direction = direction,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    @Suppress("DEPRECATION")
    private fun extractCallPersonName(n: Notification): String {
        val extras = n.extras ?: return ""
        val person = if (Build.VERSION.SDK_INT >= 33) {
            extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
        } else {
            extras.getParcelable(Notification.EXTRA_CALL_PERSON)
        }
        return person?.name?.toString().orEmpty()
    }

    private fun inferDirectionFromText(combined: String): String {
        val lower = combined.lowercase()
        return when {
            lower.contains("incoming") || lower.contains("ringing") -> "incoming"
            lower.contains("outgoing") || lower.contains("calling") || lower.contains("dialing") -> "outgoing"
            else -> ""
        }
    }

    internal fun cleanCallerCandidate(raw: String, appLabel: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        if (namesApp(s, appLabel)) {
            // Strip app label prefix/suffix like "WhatsApp voice call" or "Alice · WhatsApp"
            s = s.replace(Regex("(?i)\\b${Regex.escape(appLabel)}\\b"), " ")
                .replace(Regex("[·•|\\-–—:]+"), " ")
                .trim()
        }
        val genericPhrases = listOf(
            "ongoing voice call",
            "ongoing video call",
            "ongoing call",
            "incoming voice call",
            "incoming video call",
            "incoming call",
            "outgoing call",
            "voice call",
            "video call",
            "calling",
            "ringing"
        )
        for (phrase in genericPhrases) {
            if (s.equals(phrase, ignoreCase = true)) {
                return ""
            }
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    internal fun namesApp(text: String, appLabel: String): Boolean {
        if (appLabel.isBlank()) return false
        return Regex("(?i)\\b${Regex.escape(appLabel)}\\b").containsMatchIn(text)
    }
}
