package com.nhs.callcapture.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.Prefs
import com.nhs.callcapture.calls.VoipNotificationListener
import com.nhs.callcapture.capture.DaemonClient
import com.nhs.callcapture.capture.DaemonPing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsSheet(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { (context.applicationContext as? CallCaptureApp)?.prefs ?: Prefs(context) }
    val scope = rememberCoroutineScope()

    var loading by remember { mutableStateOf(true) }
    var ping by remember { mutableStateOf<DaemonPing?>(null) }
    var notifListenerOk by remember { mutableStateOf(false) }

    fun runCheck() {
        loading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                DaemonClient(context, prefs).ping()
            }
            notifListenerOk = VoipNotificationListener.isEnabled(context)
            ping = result
            loading = false
        }
    }

    LaunchedEffect(Unit) { runCheck() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Audio & Daemon Self-Test",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Button(onClick = { runCheck() }, enabled = !loading) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Retest")
                }
            }

            if (loading) {
                Row(
                    modifier = Modifier.padding(vertical = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    Text("Pinging daemon and probing audio sources…")
                }
            } else {
                val p = ping
                DiagRow(
                    label = "Loopback Daemon",
                    ok = p != null,
                    detail = if (p != null) {
                        "uid=${p.uid} pid=${p.pid} (${prefs.lastBootstrapMethod}) state=${p.state}"
                    } else {
                        "Not reachable (${prefs.lastBootstrapDetail.ifBlank { "start via Setup" }})"
                    }
                )
                DiagRow(
                    label = "Cellular VOICE_CALL",
                    ok = p?.voiceCallDiag == "ok",
                    detail = p?.voiceCallDiag ?: "Daemon offline"
                )
                DiagRow(
                    label = "VoIP AudioPolicy Loopback",
                    ok = p?.audioPolicyDiag == "ok",
                    detail = p?.audioPolicyDiag ?: "Daemon offline"
                )
                DiagRow(
                    label = "Non-Privacy-Sensitive MIC",
                    ok = p?.micDiag == "ok",
                    detail = p?.micDiag ?: "Daemon offline"
                )
                DiagRow(
                    label = "TelephonyCallback & Telecom",
                    ok = p?.telephonyCallback == true,
                    detail = if (p != null) {
                        "callback=${p.telephonyCallback}, managed=${p.managedCall}, mode=${p.audioMode}"
                    } else {
                        "Daemon offline"
                    }
                )
                DiagRow(
                    label = "VoIP Caller ID Listener",
                    ok = notifListenerOk,
                    warningOnly = !notifListenerOk,
                    detail = if (notifListenerOk) "Enabled" else "Optional — enable in Setup for VoIP caller names"
                )
                if (prefs.colorOsPermMonitorWarning) {
                    DiagRow(
                        label = "ColorOS Permission Monitoring",
                        ok = false,
                        warningOnly = true,
                        detail = "Enabled on device; disable in Developer Options if ADB grants fail"
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun DiagRow(
    label: String,
    ok: Boolean,
    detail: String,
    warningOnly: Boolean = false
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = when {
                    ok -> Icons.Default.CheckCircle
                    warningOnly -> Icons.Default.Warning
                    else -> Icons.Default.Error
                },
                contentDescription = null,
                tint = when {
                    ok -> Color(0xFF22C55E)
                    warningOnly -> Color(0xFFF59E0B)
                    else -> Color(0xFFEF4444)
                }
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
