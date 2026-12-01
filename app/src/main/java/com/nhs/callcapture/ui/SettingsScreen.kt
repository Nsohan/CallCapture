package com.nhs.callcapture.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import com.nhs.callcapture.AudioFormatOption
import com.nhs.callcapture.calls.VoipApps
import com.nhs.callcapture.capture.DaemonStatus
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    daemonOnline: Boolean,
    daemonMethod: String,
    daemonStatus: DaemonStatus?,
    autoEnabled: Boolean,
    audioFormat: AudioFormatOption,
    outputFolderUri: String?,
    enabledVoipPackages: Set<String>,
    onToggleAuto: (Boolean) -> Unit,
    onSyncPending: () -> Unit,
    onSelectFormat: (AudioFormatOption) -> Unit,
    onSetOutputFolderUri: (String?) -> Unit,
    onToggleVoipPackage: (String, Boolean) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenAbout: () -> Unit
) {
    val context = LocalContext.current
    val pm = remember { context.packageManager }
    var formatMenuExpanded by remember { mutableStateOf(false) }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            onSetOutputFolderUri(uri.toString())
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Recording Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            OutlinedButton(onClick = onOpenAbout) {
                Text("About")
            }
        }

        SettingsStatusPill(
            daemonOnline = daemonOnline,
            daemonMethod = daemonMethod,
            daemonStatus = daemonStatus,
            autoEnabled = autoEnabled,
            onToggleAuto = onToggleAuto,
            onOpenDiagnostics = onOpenDiagnostics,
            onSyncPending = onSyncPending
        )

        // Audio format dropdown
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Audio Format", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                ExposedDropdownMenuBox(
                    expanded = formatMenuExpanded,
                    onExpandedChange = { formatMenuExpanded = it }
                ) {
                    OutlinedTextField(
                        value = audioFormat.label,
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = formatMenuExpanded)
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                    )
                    ExposedDropdownMenu(
                        expanded = formatMenuExpanded,
                        onDismissRequest = { formatMenuExpanded = false }
                    ) {
                        AudioFormatOption.entries.forEach { fmt ->
                            DropdownMenuItem(
                                text = { Text(fmt.label) },
                                onClick = {
                                    formatMenuExpanded = false
                                    onSelectFormat(fmt)
                                }
                            )
                        }
                    }
                }
            }
        }

        // Output folder
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Output Folder", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = outputFolderUri ?: "Default: Recordings/CallCapture/<AppFolder>/",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { folderPicker.launch(null) }) {
                        Text("Choose Folder")
                    }
                    if (outputFolderUri != null) {
                        TextButton(onClick = { onSetOutputFolderUri(null) }) {
                            Text("Reset Default")
                        }
                    }
                }
            }
        }

        // All 16 JemRec VoIP apps
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Supported Calling Apps (${VoipApps.KNOWN.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                VoipApps.KNOWN.forEach { app ->
                    val installed = remember(app.packageName) { VoipApps.isInstalled(pm, app.packageName) }
                    val enabled = enabledVoipPackages.contains(app.packageName)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = if (installed) app.displayName else "${app.displayName} (not installed)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (installed) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Text(
                                text = app.caveat ?: app.packageName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = enabled,
                            onCheckedChange = { onToggleVoipPackage(app.packageName, it) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsStatusPill(
    daemonOnline: Boolean,
    daemonMethod: String,
    daemonStatus: DaemonStatus?,
    autoEnabled: Boolean,
    onToggleAuto: (Boolean) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onSyncPending: () -> Unit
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
                    Icon(AppIcons.Sync, contentDescription = "Sync staged recordings")
                }
            }

            Switch(
                checked = autoEnabled,
                onCheckedChange = onToggleAuto
            )
        }
    }
}
