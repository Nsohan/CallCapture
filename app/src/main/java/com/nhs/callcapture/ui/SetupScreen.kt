package com.nhs.callcapture.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nhs.callcapture.BootstrapMode
import com.nhs.callcapture.bootstrap.AdbPairingService
import com.nhs.callcapture.bootstrap.RootShell
import com.nhs.callcapture.bootstrap.ShizukuShell
import com.nhs.callcapture.calls.VoipNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SetupScreen(
    selectedMode: BootstrapMode,
    daemonOnline: Boolean,
    lastMethod: String,
    lastDetail: String,
    colorOsWarning: Boolean,
    busy: Boolean,
    onSelectMode: (BootstrapMode) -> Unit,
    onStartOrReconnect: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var rootAvailable by remember { mutableStateOf(false) }
    var shizukuRunning by remember { mutableStateOf(ShizukuShell.isAvailable()) }
    var shizukuGranted by remember { mutableStateOf(ShizukuShell.hasPermission()) }
    var notifListenerOn by remember { mutableStateOf(VoipNotificationListener.isEnabled(context)) }
    var callLogGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    fun refreshCapabilities() {
        scope.launch {
            rootAvailable = withContext(Dispatchers.IO) { RootShell.isAvailable() }
            shizukuRunning = ShizukuShell.isAvailable()
            shizukuGranted = ShizukuShell.hasPermission()
            notifListenerOn = VoipNotificationListener.isEnabled(context)
            callLogGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    LaunchedEffect(Unit) { refreshCapabilities() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshCapabilities()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        callLogGranted = result[Manifest.permission.READ_CALL_LOG] == true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Privilege & Permissions Setup",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )

        // Daemon status card
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (daemonOnline) Icons.Default.CheckCircle else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (daemonOnline) Color(0xFF22C55E) else Color(0xFFF59E0B)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (daemonOnline) "Daemon Running ($lastMethod)" else "Daemon Offline",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (lastDetail.isNotBlank()) {
                            Text(
                                text = lastDetail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onStartOrReconnect,
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(8.dp))
                        } else {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                        }
                        Text(if (daemonOnline) "Reconnect" else "Start Daemon")
                    }
                    OutlinedButton(onClick = onOpenDiagnostics) {
                        Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Self-Test")
                    }
                }
            }
        }

        // Privilege mode selector
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Privilege Mode",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(6.dp))
                BootstrapMode.entries.forEach { mode ->
                    val subtitle = when (mode) {
                        BootstrapMode.AUTO -> "Tries Root → Shizuku → ADB Wi-Fi"
                        BootstrapMode.ROOT -> if (rootAvailable) "su available" else "su not detected"
                        BootstrapMode.ADB_WIFI -> "Wireless Debugging (no root required)"
                        BootstrapMode.SHIZUKU -> when {
                            !shizukuRunning -> "Shizuku service not running"
                            shizukuGranted -> "Shizuku ready"
                            else -> "Shizuku running (permission needed)"
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selectedMode == mode,
                            onClick = { onSelectMode(mode) }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(mode.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // ADB Wi-Fi guided pairing
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(AppIcons.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text("ADB Wi-Fi Self-Pairing", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    "1. Tap Start Pairing below.\n" +
                        "2. Open Developer Options → Wireless Debugging → Pair device with pairing code.\n" +
                        "3. Enter the 6-digit code in the notification shade.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val buttonPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                    Button(
                        onClick = { AdbPairingService.start(context) },
                        modifier = Modifier.weight(1f),
                        contentPadding = buttonPadding
                    ) {
                        Text("Start Pairing", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                            }
                        },
                        contentPadding = buttonPadding
                    ) {
                        Text("Dev Options", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (colorOsWarning) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        "ColorOS / Realme UI Notice",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "\"Disable permission monitoring\" is currently OFF in Developer Options. Enable it if ADB Wi-Fi fails to grant WRITE_SECURE_SETTINGS.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        if (shizukuRunning && !shizukuGranted) {
            Button(
                onClick = { ShizukuShell.requestPermission() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Grant Shizuku Permission")
            }
        }

        // Caller ID optional permissions
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(AppIcons.NotificationsActive, contentDescription = null)
                    Text("Caller ID (Optional)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("VoIP Notification Listener", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (notifListenerOn) "Enabled (reads call notifications only)" else "Disabled",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }
                        notifListenerOn = VoipNotificationListener.isEnabled(context)
                    }) {
                        Text(if (notifListenerOn) "Manage" else "Enable")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Cellular Call Log & Contacts", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (callLogGranted) "Granted" else "Not granted (filenames use Phone)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            permLauncher.launch(
                                arrayOf(
                                    Manifest.permission.READ_CALL_LOG,
                                    Manifest.permission.READ_CONTACTS
                                )
                            )
                        },
                        enabled = !callLogGranted
                    ) {
                        Text(if (callLogGranted) "Granted" else "Grant")
                    }
                }
            }
        }
    }
}
