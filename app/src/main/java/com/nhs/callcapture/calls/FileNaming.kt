package com.nhs.callcapture.calls

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FileNaming {

    fun buildFileName(
        createdAtMs: Long,
        callerName: String,
        appLabel: String,
        direction: String,
        ext: String
    ): String {
        val ts = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
            .format(Date(if (createdAtMs > 0L) createdAtMs else System.currentTimeMillis()))
        val label = sanitize(callerName.ifBlank { appLabel })
        val dirSuffix = when (direction.lowercase(Locale.ROOT)) {
            "incoming" -> "_in"
            "outgoing" -> "_out"
            else -> ""
        }
        return "${ts}_${label}${dirSuffix}.${ext.lowercase(Locale.ROOT)}"
    }

    fun sanitize(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .take(40)
        return cleaned.ifEmpty { "Call" }
    }
}
