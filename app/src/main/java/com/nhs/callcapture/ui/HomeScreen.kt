package com.nhs.callcapture.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.nhs.callcapture.AudioFormatOption
import com.nhs.callcapture.SavedRecording
import com.nhs.callcapture.calls.FileNaming
import com.nhs.callcapture.playback.AudioPlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(
    recordings: List<SavedRecording>,
    daemonOnline: Boolean,
    onRenamed: (SavedRecording) -> Unit,
    onDeleted: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playback by AudioPlayerController.state.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("All") }
    var renameCandidate by remember { mutableStateOf<SavedRecording?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var locateCandidate by remember { mutableStateOf<SavedRecording?>(null) }
    var deleteCandidate by remember { mutableStateOf<SavedRecording?>(null) }

    val availableFilters = remember(recordings) {
        val base = linkedSetOf("All", "Phone", "WhatsApp", "Messenger", "Telegram", "Meet")
        recordings.forEach { if (it.appLabel.isNotBlank()) base.add(it.appLabel) }
        base.toList()
    }

    val filtered = remember(recordings, searchQuery, selectedFilter) {
        recordings.filter { rec ->
            val matchesFilter = selectedFilter == "All" ||
                rec.appLabel.equals(selectedFilter, ignoreCase = true)
            val q = searchQuery.trim()
            val matchesQuery = q.isEmpty() ||
                rec.callerName.contains(q, ignoreCase = true) ||
                rec.appLabel.contains(q, ignoreCase = true) ||
                rec.fileName.contains(q, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search caller, app, or file…") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(14.dp)
        )

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            availableFilters.forEach { label ->
                FilterChip(
                    selected = selectedFilter == label,
                    onClick = { selectedFilter = label },
                    label = { Text(label) }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.GraphicEq,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    )
                    Text(
                        text = if (recordings.isEmpty()) "No call recordings yet" else "No matching recordings",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (daemonOnline) {
                            "Calls will appear here automatically."
                        } else {
                            "Complete privilege setup in the Setup tab."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filtered, key = { it.id }) { rec ->
                    val isCurrent = playback.recordingId == rec.id
                    RecordingCard(
                        recording = rec,
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && playback.isPlaying,
                        positionMs = if (isCurrent) playback.positionMs else 0L,
                        durationMs = if (isCurrent && playback.durationMs > 0L) playback.durationMs else rec.durationMs,
                        onTogglePlay = { AudioPlayerController.togglePlay(context, rec) },
                        onSeek = { AudioPlayerController.seekTo(it) },
                        onRename = {
                            renameCandidate = rec
                            renameInput = rec.callerName.ifBlank { rec.fileName.substringBeforeLast('.') }
                        },
                        onLocate = {
                            locateCandidate = rec
                        },
                        onShare = {
                            scope.launch {
                                val shareUri = withContext(Dispatchers.IO) {
                                    prepareShareUri(context, rec)
                                }
                                if (shareUri == null) {
                                    Toast.makeText(context, "Unable to read recording file", Toast.LENGTH_SHORT).show()
                                    return@launch
                                }
                                val mime = AudioFormatOption.fromExt(rec.format).mimeType
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = mime
                                    putExtra(Intent.EXTRA_STREAM, shareUri)
                                    putExtra(Intent.EXTRA_TITLE, rec.fileName)
                                    putExtra(Intent.EXTRA_SUBJECT, rec.fileName)
                                    clipData = ClipData.newUri(context.contentResolver, rec.fileName, shareUri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                val chooser = Intent.createChooser(shareIntent, rec.fileName).apply {
                                    putExtra(Intent.EXTRA_TITLE, rec.fileName)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching { context.startActivity(chooser) }.onFailure {
                                    Toast.makeText(context, "No app available to share", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onDelete = { deleteCandidate = rec }
                    )
                }
            }
        }
    }

    renameCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { renameCandidate = null },
            title = { Text("Rename Recording") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = renameInput.trim()
                        if (trimmed.isNotEmpty()) {
                            val updated = renameRecording(context, target, trimmed)
                            onRenamed(updated)
                        }
                        renameCandidate = null
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameCandidate = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    locateCandidate?.let { target ->
        val fullPath = "/storage/emulated/0/Recordings/CallCapture/${target.folderName}/${target.fileName}"
        AlertDialog(
            onDismissRequest = { locateCandidate = null },
            title = { Text("Recording Location") },
            text = {
                Text(
                    "Folder: Recordings/CallCapture/${target.folderName}/\nFile: ${target.fileName}",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = { locateCandidate = null }) {
                    Text("Cancel")
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            tryOpenFolderInFiles(context, target)
                            locateCandidate = null
                        }
                    ) {
                        Text("Open Files")
                    }
                    TextButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Path", fullPath))
                            Toast.makeText(context, "Path copied", Toast.LENGTH_SHORT).show()
                            locateCandidate = null
                        }
                    ) {
                        Text("Copy Path")
                    }
                }
            }
        )
    }

    deleteCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Delete Recording?") },
            text = { Text("Delete ${target.fileName} from device storage?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (playback.recordingId == target.id) {
                            AudioPlayerController.stop(context)
                        }
                        val uri = Uri.parse(target.contentUri)
                        runCatching {
                            val deleted = context.contentResolver.delete(uri, null, null)
                            if (deleted <= 0) {
                                DocumentFile.fromSingleUri(context, uri)?.delete()
                            }
                        }
                        onDeleted(target.id)
                        deleteCandidate = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun RecordingCard(
    recording: SavedRecording,
    isCurrent: Boolean,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onRename: () -> Unit,
    onLocate: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val title = recording.callerName.ifBlank { recording.appLabel }
    val dateTimeText = remember(recording.createdAtMs) {
        formatRecordedDateTime(recording.createdAtMs)
    }
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        tonalElevation = if (isCurrent) 4.dp else 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(42.dp)
                ) {
                    IconButton(onClick = onTogglePlay) {
                        Icon(
                            imageVector = if (isPlaying) AppIcons.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (recording.direction == "incoming") {
                            Icon(
                                AppIcons.CallReceived,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = Color(0xFF22C55E)
                            )
                        } else if (recording.direction == "outgoing") {
                            Icon(
                                AppIcons.CallMade,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = "${recording.appLabel} · $dateTimeText · ${formatDuration(recording.durationMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Locate") },
                            onClick = {
                                menuExpanded = false
                                onLocate()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Share") },
                            onClick = {
                                menuExpanded = false
                                onShare()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }

            if (isCurrent && durationMs > 0L) {
                Spacer(Modifier.height(6.dp))
                Slider(
                    value = positionMs.coerceIn(0L, durationMs).toFloat(),
                    onValueChange = { onSeek(it.toLong()) },
                    valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
                    modifier = Modifier.padding(end = 8.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(formatDuration(positionMs), style = MaterialTheme.typography.labelSmall)
                    Text(formatDuration(durationMs), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

private fun prepareShareUri(context: Context, rec: SavedRecording): Uri? = runCatching {
    val cacheDir = File(context.cacheDir, "share_cache").apply { mkdirs() }
    val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
    cacheDir.listFiles()?.forEach { f ->
        if (f.lastModified() < cutoff) f.delete()
    }
    val outFile = File(cacheDir, rec.fileName)
    val srcUri = Uri.parse(rec.contentUri)
    context.contentResolver.openInputStream(srcUri)?.use { ins ->
        FileOutputStream(outFile).use { fos ->
            ins.copyTo(fos, 16384)
            fos.flush()
        }
    } ?: return null
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
}.getOrNull()

private fun renameRecording(
    context: Context,
    target: SavedRecording,
    newLabel: String
): SavedRecording {
    val newFileName = FileNaming.buildFileName(
        createdAtMs = target.createdAtMs,
        callerName = newLabel,
        appLabel = target.appLabel,
        direction = target.direction,
        ext = target.format
    )
    val uri = Uri.parse(target.contentUri)
    runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, newFileName)
        }
        val rows = context.contentResolver.update(uri, values, null, null)
        if (rows <= 0) {
            DocumentFile.fromSingleUri(context, uri)?.renameTo(newFileName)
        }
    }
    return target.copy(
        callerName = newLabel,
        fileName = newFileName
    )
}

private fun tryOpenFolderInFiles(context: Context, rec: SavedRecording): Boolean {
    val docUri = DocumentsContract.buildDocumentUri(
        "com.android.externalstorage.documents",
        "primary:Recordings/CallCapture/${rec.folderName}"
    )
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return runCatching {
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}

private fun formatRecordedDateTime(createdAtMs: Long): String {
    if (createdAtMs <= 0L) return ""
    val now = Calendar.getInstance()
    val target = Calendar.getInstance().apply { timeInMillis = createdAtMs }
    val timeText = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(createdAtMs))

    val sameYear = now.get(Calendar.YEAR) == target.get(Calendar.YEAR)
    val todayDay = now.get(Calendar.DAY_OF_YEAR)
    val targetDay = target.get(Calendar.DAY_OF_YEAR)

    return when {
        sameYear && todayDay == targetDay -> "Today - $timeText"
        sameYear && todayDay - 1 == targetDay -> "Yesterday - $timeText"
        sameYear -> "${SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(createdAtMs))} - $timeText"
        else -> "${SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(createdAtMs))} - $timeText"
    }
}

private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
