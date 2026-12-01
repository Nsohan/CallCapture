package com.nhs.callcapture.capture

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.nhs.callcapture.AudioFormatOption
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.Prefs
import com.nhs.callcapture.SavedRecording
import com.nhs.callcapture.calls.FileNaming
import com.nhs.callcapture.calls.VoipApps
import java.io.File
import java.io.FileInputStream

data class AppFolderMeta(
    val folderName: String,
    val displayLabel: String
)

/**
 * Crash-safe saver that transfers staged daemon recordings into either:
 * - A user-picked SAF folder (`Prefs.outputFolderUri`) under `<AppFolder>/`, OR
 * - Android MediaStore (`Recordings/CallCapture/<AppFolder>/`) with `IS_PENDING` atomic commit.
 */
object RecordingSaver {

    private const val JOURNAL_DIR_NAME = "save_journal"

    fun appMetaFor(mode: String, pkg: String): AppFolderMeta {
        if (mode == "voice_call" || pkg == "com.android.phone") {
            return AppFolderMeta("PhoneCalls", "Phone")
        }
        val known = VoipApps.findByPackage(pkg)
        if (known != null) {
            return AppFolderMeta(known.folderName, known.displayName)
        }
        return AppFolderMeta("Other", pkg.ifBlank { "Call" })
    }

    fun cleanupAbandonedJournal(context: Context) {
        val journalDir = File(context.noBackupFilesDir, JOURNAL_DIR_NAME)
        if (!journalDir.exists()) return
        val cutoffMs = System.currentTimeMillis() - 10 * 60 * 1000L
        journalDir.listFiles()?.forEach { f ->
            if (f.lastModified() < cutoffMs) {
                f.delete()
            }
        }
    }

    fun getTempFile(context: Context, id: String, ext: String): File {
        val journalDir = File(context.noBackupFilesDir, JOURNAL_DIR_NAME)
        journalDir.mkdirs()
        return File(journalDir, "$id.$ext.part")
    }

    fun saveStagedRecording(
        context: Context,
        staged: StagedRecording,
        tempFile: File,
        callerName: String = "",
        direction: String = ""
    ): SavedRecording? {
        if (!tempFile.exists() || tempFile.length() == 0L) {
            tempFile.delete()
            return null
        }

        val prefs = (context.applicationContext as? CallCaptureApp)?.prefs ?: Prefs(context)
        val format = AudioFormatOption.fromExt(staged.format)
        val appMeta = appMetaFor(staged.mode, staged.pkg)
        val fileName = FileNaming.buildFileName(
            createdAtMs = staged.createdAtMs,
            callerName = callerName,
            appLabel = appMeta.displayLabel,
            direction = direction,
            ext = format.ext
        )

        val customUriStr = prefs.outputFolderUri
        val savedUri: Uri? = if (!customUriStr.isNullOrBlank()) {
            saveToSafTree(context, Uri.parse(customUriStr), appMeta.folderName, fileName, format.mimeType, tempFile)
                ?: saveToMediaStore(context, appMeta.folderName, fileName, format.mimeType, staged.durationMs, tempFile)
        } else {
            saveToMediaStore(context, appMeta.folderName, fileName, format.mimeType, staged.durationMs, tempFile)
        }

        if (savedUri == null) {
            return null
        }

        val item = SavedRecording(
            id = staged.id,
            contentUri = savedUri.toString(),
            fileName = fileName,
            folderName = appMeta.folderName,
            appPackage = staged.pkg.ifBlank { "com.android.phone" },
            appLabel = appMeta.displayLabel,
            callerName = callerName,
            direction = direction,
            mode = staged.mode,
            format = format.ext,
            durationMs = staged.durationMs,
            sizeBytes = tempFile.length(),
            createdAtMs = if (staged.createdAtMs > 0L) staged.createdAtMs else System.currentTimeMillis()
        )
        prefs.addSavedRecording(item)
        tempFile.delete()
        return item
    }

    private fun saveToSafTree(
        context: Context,
        treeUri: Uri,
        folderName: String,
        fileName: String,
        mimeType: String,
        sourceFile: File
    ): Uri? = runCatching {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        val sub = root.findFile(folderName) ?: root.createDirectory(folderName) ?: return null
        val doc = sub.createFile(mimeType, fileName) ?: return null
        val out = context.contentResolver.openOutputStream(doc.uri) ?: run {
            doc.delete()
            return null
        }
        out.use { os ->
            FileInputStream(sourceFile).use { fis ->
                fis.copyTo(os, 16384)
            }
            os.flush()
        }
        doc.uri
    }.getOrNull()

    private fun saveToMediaStore(
        context: Context,
        folderName: String,
        fileName: String,
        mimeType: String,
        durationMs: Long,
        sourceFile: File
    ): Uri? {
        val resolver = context.contentResolver
        val relPath = "${Environment.DIRECTORY_RECORDINGS}/CallCapture/$folderName"
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(MediaStore.Audio.Media.RELATIVE_PATH, relPath)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
            if (durationMs > 0L) {
                put(MediaStore.Audio.Media.DURATION, durationMs)
            }
        }

        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: return null
        return try {
            val out = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("openOutputStream returned null")
            out.use { os ->
                FileInputStream(sourceFile).use { fis ->
                    fis.copyTo(os, 16384)
                }
                os.flush()
            }
            val commit = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            resolver.update(uri, commit, null, null)
            uri
        } catch (_: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }
}
