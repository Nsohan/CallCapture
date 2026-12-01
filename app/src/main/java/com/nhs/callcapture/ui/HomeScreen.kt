package com.nhs.callcapture.ui

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.nhs.callcapture.SavedRecording
import com.nhs.callcapture.capture.DaemonStatus
import com.nhs.callcapture.playback.AudioPlayerController
import java.util.Locale

@Composable
fun HomeScreen(
    recordings: List<SavedRecording>,
    daemonOnline: Boolean,
    daemonMethod: String,
    daemonStatus: DaemonStatus?,
    autoEnabled: Boolean,
    onToggleAuto: (Boolean) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onSyncPending: () -> Unit,
    onManualToggleRecord: () -> Unit,
    onDeleted: (String) -> Unit
) {
    val context = LocalContext.current
    val playback by AudioPlayerController.state.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("All") }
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

        // Top Status Pill + Master Toggle
        StatusHeaderPill(
            daemonOnline = daemonOnline,
            daemonMethod = daemonMethod,
            daemonStatus = daemonStatus,
            autoEnabled = autoEnabled,
            onToggleAuto = onToggleAuto,
            onOpenDiagnostics = onOpenDiagnostics,
            onSyncPending = onSyncPending,
            onManualToggleRecord = onManualToggleRecord
        )

        Spacer(Modifier.height(12.dp))

        // Search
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

        // Filter chips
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
                        imageVector = Icons.Default.GraphicEq,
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
                        onShare = {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "audio/*"
                                putExtra(Intent.EXTRA_STREAM, Uri.parse(rec.contentUri))
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(shareIntent, "Share recording"))
                        },
                        onDelete = { deleteCandidate = rec }
                    )
                }
            }
        }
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
private fun StatusHeaderPill(
    daemonOnline: Boolean,
    daemonMethod: String,
    daemonStatus: DaemonStatus?,
    autoEnabled: Boolean,
    onToggleAuto: (Boolean) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onSyncPending: () -> Unit,
    onManualToggleRecord: () -> Unit
) {
    val isRecording = daemonStatus?.recording == true
    val badgeText = when {
        isRecording -> "Recording (${daemonStatus?.recMode})"
        daemonOnline -> "Active · ${daemonMethod.uppercase(Locale.ROOT).ifBlank { "DAEMON" }}"
        else -> "Setup Needed"
    }
    val dotColor = when {
        isRecording -> Color(0xFFFF2929)
        daemonOnline -> Color(0xFF22C55E)
        else -> Color(0xFFF59E0B)
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenDiagnostics),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Tap for audio self-test",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (daemonOnline) {
                IconButton(onClick = onSyncPending) {
                    Icon(Icons.Default.Sync, contentDescription = "Sync staged recordings")
                }
                IconButton(onClick = onManualToggleRecord) {
                    Icon(
                        imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                        contentDescription = if (isRecording) "Stop recording" else "Start manual recording",
                        tint = if (isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                }
            }

            Switch(
                checked = autoEnabled,
                onCheckedChange = onToggleAuto
            )
        }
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
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val title = recording.callerName.ifBlank { recording.appLabel }
    val relTime = remember(recording.createdAtMs) {
        DateUtils.getRelativeTimeSpanString(
            recording.createdAtMs,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS
        ).toString()
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        tonalElevation = if (isCurrent) 4.dp else 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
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
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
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
                                Icons.Default.CallReceived,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = Color(0xFF22C55E)
                            )
                        } else if (recording.direction == "outgoing") {
                            Icon(
                                Icons.Default.CallMade,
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
                        text = "${recording.appLabel} · $relTime · ${formatDuration(recording.durationMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = recording.format.uppercase(Locale.ROOT),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                IconButton(onClick = onShare, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Share, contentDescription = "Share", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            if (isCurrent && durationMs > 0L) {
                Spacer(Modifier.height(6.dp))
                Slider(
                    value = positionMs.coerceIn(0L, durationMs).toFloat(),
                    onValueChange = { onSeek(it.toLong()) },
                    valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(formatDuration(positionMs), style = MaterialTheme.typography.labelSmall)
                    Text(formatDuration(durationMs), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
