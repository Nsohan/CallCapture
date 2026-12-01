package com.nhs.callcapture

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

enum class BootstrapMode(val key: String, val label: String) {
    AUTO("auto", "Auto (Root → Shizuku → ADB)"),
    ROOT("root", "Root (su)"),
    ADB_WIFI("adb_wifi", "ADB Wi-Fi (Wireless Debugging)"),
    SHIZUKU("shizuku", "Shizuku");

    companion object {
        fun fromKey(key: String?): BootstrapMode =
            entries.firstOrNull { it.key == key } ?: AUTO
    }
}

enum class AudioFormatOption(val ext: String, val mimeType: String, val label: String) {
    M4A("m4a", "audio/mp4", "M4A (AAC-LC 96 kbps)"),
    OGG("ogg", "audio/ogg", "OGG (Opus 40 kbps)"),
    AAC("aac", "audio/aac", "AAC (ADTS 96 kbps)"),
    WAV("wav", "audio/wav", "WAV (Uncompressed PCM)");

    companion object {
        fun fromExt(ext: String?): AudioFormatOption =
            entries.firstOrNull { it.ext.equals(ext, ignoreCase = true) } ?: M4A
    }
}

data class SavedRecording(
    val id: String,
    val contentUri: String,
    val fileName: String,
    val folderName: String,
    val appPackage: String,
    val appLabel: String,
    val callerName: String,
    val direction: String,
    val mode: String,
    val format: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val createdAtMs: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("contentUri", contentUri)
        put("fileName", fileName)
        put("folderName", folderName)
        put("appPackage", appPackage)
        put("appLabel", appLabel)
        put("callerName", callerName)
        put("direction", direction)
        put("mode", mode)
        put("format", format)
        put("durationMs", durationMs)
        put("sizeBytes", sizeBytes)
        put("createdAtMs", createdAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): SavedRecording = SavedRecording(
            id = obj.optString("id"),
            contentUri = obj.optString("contentUri"),
            fileName = obj.optString("fileName"),
            folderName = obj.optString("folderName"),
            appPackage = obj.optString("appPackage"),
            appLabel = obj.optString("appLabel"),
            callerName = obj.optString("callerName"),
            direction = obj.optString("direction"),
            mode = obj.optString("mode"),
            format = obj.optString("format", "m4a"),
            durationMs = obj.optLong("durationMs", 0L),
            sizeBytes = obj.optLong("sizeBytes", 0L),
            createdAtMs = obj.optLong("createdAtMs", 0L)
        )
    }
}

class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var autoEnabled: Boolean
        get() = sp.getBoolean(KEY_AUTO_ENABLED, true)
        set(value) { sp.edit().putBoolean(KEY_AUTO_ENABLED, value).apply() }

    var bootstrapMode: BootstrapMode
        get() = BootstrapMode.fromKey(sp.getString(KEY_BOOTSTRAP_MODE, BootstrapMode.AUTO.key))
        set(value) { sp.edit().putString(KEY_BOOTSTRAP_MODE, value.key).apply() }

    var audioFormat: AudioFormatOption
        get() = AudioFormatOption.fromExt(sp.getString(KEY_AUDIO_FORMAT, AudioFormatOption.M4A.ext))
        set(value) { sp.edit().putString(KEY_AUDIO_FORMAT, value.ext).apply() }

    var daemonPort: Int
        get() = sp.getInt(KEY_DAEMON_PORT, 47832)
        set(value) { sp.edit().putInt(KEY_DAEMON_PORT, value).apply() }

    var outputFolderUri: String?
        get() = sp.getString(KEY_OUTPUT_FOLDER_URI, null)
        set(value) { sp.edit().putString(KEY_OUTPUT_FOLDER_URI, value).apply() }

    var lastBootstrapMethod: String
        get() = sp.getString(KEY_LAST_METHOD, "none") ?: "none"
        set(value) { sp.edit().putString(KEY_LAST_METHOD, value).apply() }

    var lastBootstrapDetail: String
        get() = sp.getString(KEY_LAST_DETAIL, "") ?: ""
        set(value) { sp.edit().putString(KEY_LAST_DETAIL, value).apply() }

    var colorOsPermMonitorWarning: Boolean
        get() = sp.getBoolean(KEY_COLOROS_PERM_WARN, false)
        set(value) { sp.edit().putBoolean(KEY_COLOROS_PERM_WARN, value).apply() }

    var lastUpdateCheckMs: Long
        get() = sp.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
        set(value) { sp.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, value).apply() }

    var lastNotifiedUpdateTag: String
        get() = sp.getString(KEY_LAST_NOTIFIED_UPDATE_TAG, "") ?: ""
        set(value) { sp.edit().putString(KEY_LAST_NOTIFIED_UPDATE_TAG, value).apply() }

    var enabledVoipPackages: Set<String>
        get() = sp.getStringSet(KEY_ENABLED_VOIP_PKGS, DEFAULT_VOIP_PACKAGES)?.toSet()
            ?: DEFAULT_VOIP_PACKAGES
        set(value) { sp.edit().putStringSet(KEY_ENABLED_VOIP_PKGS, value.toSet()).apply() }

    fun getOrCreateDaemonToken(): String {
        val existing = sp.getString(KEY_DAEMON_TOKEN, null)
        if (!existing.isNullOrBlank()) return existing
        val fresh = generateRandomHex(32)
        sp.edit().putString(KEY_DAEMON_TOKEN, fresh).apply()
        return fresh
    }

    fun getLaunchToken(): String {
        val existing = sp.getString(KEY_LAUNCH_TOKEN, null)
        if (!existing.isNullOrBlank()) return existing
        return rotateLaunchToken()
    }

    fun rotateLaunchToken(): String {
        val fresh = generateRandomHex(16)
        sp.edit().putString(KEY_LAUNCH_TOKEN, fresh).apply()
        return fresh
    }

    @Synchronized
    fun getSavedRecordings(): List<SavedRecording> {
        val raw = sp.getString(KEY_RECORDINGS_JSON, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val list = ArrayList<SavedRecording>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(SavedRecording.fromJson(obj))
        }
        return list.sortedByDescending { it.createdAtMs }
    }

    @Synchronized
    fun addSavedRecording(item: SavedRecording) {
        val current = getSavedRecordings().filterNot { it.id == item.id }.toMutableList()
        current.add(0, item)
        saveRecordingsList(current)
    }

    @Synchronized
    fun removeSavedRecording(id: String) {
        val current = getSavedRecordings().filterNot { it.id == id }
        saveRecordingsList(current)
    }

    @Synchronized
    fun updateSavedRecording(updated: SavedRecording) {
        val current = getSavedRecordings().map { if (it.id == updated.id) updated else it }
        saveRecordingsList(current)
    }

    private fun saveRecordingsList(items: List<SavedRecording>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(item.toJson())
        }
        sp.edit().putString(KEY_RECORDINGS_JSON, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "callcapture_prefs"
        private const val KEY_AUTO_ENABLED = "auto_enabled"
        private const val KEY_BOOTSTRAP_MODE = "bootstrap_mode"
        private const val KEY_AUDIO_FORMAT = "audio_format"
        private const val KEY_DAEMON_PORT = "daemon_port"
        private const val KEY_DAEMON_TOKEN = "daemon_token"
        private const val KEY_LAUNCH_TOKEN = "launch_token"
        private const val KEY_OUTPUT_FOLDER_URI = "output_folder_uri"
        private const val KEY_LAST_METHOD = "last_method"
        private const val KEY_LAST_DETAIL = "last_detail"
        private const val KEY_COLOROS_PERM_WARN = "coloros_perm_warn"
        private const val KEY_LAST_UPDATE_CHECK_MS = "last_update_check_ms"
        private const val KEY_LAST_NOTIFIED_UPDATE_TAG = "last_notified_update_tag"
        private const val KEY_ENABLED_VOIP_PKGS = "enabled_voip_pkgs"
        private const val KEY_RECORDINGS_JSON = "saved_recordings_json"

        val DEFAULT_VOIP_PACKAGES: Set<String> = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.telegram.messenger.beta",
            "org.thunderdog.challegram",
            "org.thoughtcrime.securesms",
            "com.viber.voip",
            "com.google.android.apps.tachyon",
            "com.imo.android.imoim",
            "com.imo.android.imoimhd",
            "com.imo.android.imoimlite",
            "com.facebook.orca",
            "com.google.android.apps.googlevoice",
            "us.zoom.videomeetings",
            "com.tencent.mm"
        )

        private val RNG = SecureRandom()

        fun generateRandomHex(byteLen: Int): String {
            val bytes = ByteArray(byteLen)
            RNG.nextBytes(bytes)
            val sb = StringBuilder(byteLen * 2)
            for (b in bytes) {
                sb.append(String.format("%02x", b.toInt() and 0xFF))
            }
            return sb.toString()
        }
    }
}
