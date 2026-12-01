package com.nhs.callcapture.calls

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import kotlin.math.abs

data class CellularCallInfo(
    val displayName: String,
    val number: String,
    val direction: String
)

/**
 * Optional CallLog + Contacts enrichment for cellular calls.
 * Gracefully returns null if READ_CALL_LOG is not granted, and excludes
 * self-managed VoIP rows (e.g. Google Meet) via PHONE_ACCOUNT_COMPONENT_NAME.
 */
object CallLogLookup {

    fun findMatch(
        context: Context,
        createdAtMs: Long,
        durationMs: Long
    ): CellularCallInfo? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        val windowStart = (createdAtMs - 120_000L).coerceAtLeast(0L)
        val windowEnd = createdAtMs + durationMs + 120_000L

        val projection = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME
        )

        val selection = "${CallLog.Calls.DATE} >= ? AND ${CallLog.Calls.DATE} <= ?"
        val selectionArgs = arrayOf(windowStart.toString(), windowEnd.toString())

        var bestInfo: CellularCallInfo? = null
        var bestDelta = Long.MAX_VALUE

        runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                val colNum = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val colName = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val colType = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val colDate = cursor.getColumnIndex(CallLog.Calls.DATE)
                val colAcct = cursor.getColumnIndex(CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME)

                while (cursor.moveToNext()) {
                    val acctRaw = if (colAcct >= 0) cursor.getString(colAcct).orEmpty() else ""
                    if (isSelfManagedVoipAccount(acctRaw)) {
                        continue
                    }

                    val rowDate = if (colDate >= 0) cursor.getLong(colDate) else 0L
                    val delta = abs(rowDate - createdAtMs)
                    if (delta >= bestDelta) continue

                    val number = if (colNum >= 0) cursor.getString(colNum).orEmpty().trim() else ""
                    var name = if (colName >= 0) cursor.getString(colName).orEmpty().trim() else ""
                    if (name.isEmpty() && number.isNotEmpty()) {
                        name = lookupContactName(context, number)
                    }
                    val type = if (colType >= 0) cursor.getInt(colType) else 0
                    val direction = when (type) {
                        CallLog.Calls.INCOMING_TYPE -> "incoming"
                        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                        CallLog.Calls.MISSED_TYPE -> "missed"
                        CallLog.Calls.REJECTED_TYPE -> "rejected"
                        else -> ""
                    }
                    val display = name.ifBlank { number }
                    if (display.isNotEmpty() || direction.isNotEmpty()) {
                        bestDelta = delta
                        bestInfo = CellularCallInfo(display, number, direction)
                    }
                }
            }
        }
        return bestInfo
    }

    private fun isSelfManagedVoipAccount(componentRaw: String): Boolean {
        if (componentRaw.isBlank()) return false
        val pkg = ComponentName.unflattenFromString(componentRaw)?.packageName
            ?: componentRaw.substringBefore('/')
        return VoipApps.isKnownVoipPackage(pkg)
    }

    private fun lookupContactName(context: Context, number: String): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return ""
        }
        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(number)
        )
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty().trim() else ""
            } ?: ""
        }.getOrDefault("")
    }
}
