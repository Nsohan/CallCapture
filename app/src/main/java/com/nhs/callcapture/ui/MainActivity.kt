package com.nhs.callcapture.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nhs.callcapture.BootstrapMode
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.Prefs
import com.nhs.callcapture.bootstrap.AdbPairingService
import com.nhs.callcapture.bootstrap.BootstrapManager
import com.nhs.callcapture.bootstrap.BootstrapResult
import com.nhs.callcapture.capture.CallMonitorService
import com.nhs.callcapture.capture.DaemonClient
import com.nhs.callcapture.capture.DaemonStatus
import com.nhs.callcapture.capture.RecorderKeepAlive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val prefs = (application as? CallCaptureApp)?.prefs ?: Prefs(this)

        setContent {
            CallCaptureTheme {
                val scope = rememberCoroutineScope()
                var selectedTab by remember { mutableIntStateOf(0) }
                var showDiagnostics by remember { mutableStateOf(false) }

                var recordings by remember { mutableStateOf(prefs.getSavedRecordings()) }
                var autoEnabled by remember { mutableStateOf(prefs.autoEnabled) }
                var bootstrapMode by remember { mutableStateOf(prefs.bootstrapMode) }
                var audioFormat by remember { mutableStateOf(prefs.audioFormat) }
                var dropSilent by remember { mutableStateOf(prefs.dropSilent) }
                var outputFolderUri by remember { mutableStateOf(prefs.outputFolderUri) }
                var enabledVoipPackages by remember { mutableStateOf(prefs.enabledVoipPackages) }

                var daemonOnline by remember { mutableStateOf(false) }
                var daemonMethod by remember { mutableStateOf(prefs.lastBootstrapMethod) }
                var daemonDetail by remember { mutableStateOf(prefs.lastBootstrapDetail) }
                var daemonStatus by remember { mutableStateOf<DaemonStatus?>(null) }
                var colorOsWarning by remember { mutableStateOf(prefs.colorOsPermMonitorWarning) }
                var busy by remember { mutableStateOf(false) }

                fun refreshState(runBootstrap: Boolean = false) {
                    if (busy) return
                    scope.launch {
                        if (runBootstrap) busy = true
                        val status = withContext(Dispatchers.IO) {
                            if (runBootstrap) {
                                val res = BootstrapManager.ensureDaemonRunning(this@MainActivity, forceRestart = false)
                                if (res is BootstrapResult.NeedsAdbPairing) {
                                    AdbPairingService.start(this@MainActivity)
                                }
                            }
                            DaemonClient(this@MainActivity, prefs).status()
                        }
                        daemonStatus = status
                        daemonOnline = status != null
                        daemonMethod = prefs.lastBootstrapMethod
                        daemonDetail = prefs.lastBootstrapDetail
                        colorOsWarning = prefs.colorOsPermMonitorWarning
                        recordings = prefs.getSavedRecordings()
                        if (runBootstrap) busy = false
                    }
                }

                // Listen for saved-recording & pairing updates
                androidx.compose.runtime.DisposableEffect(Unit) {
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context?, intent: Intent?) {
                            when (intent?.action) {
                                CallMonitorService.ACTION_RECORDINGS_UPDATED -> {
                                    recordings = prefs.getSavedRecordings()
                                    refreshState(false)
                                }
                                AdbPairingService.ACTION_PAIRING_RESULT -> {
                                    refreshState(false)
                                }
                            }
                        }
                    }
                    val filter = IntentFilter().apply {
                        addAction(CallMonitorService.ACTION_RECORDINGS_UPDATED)
                        addAction(AdbPairingService.ACTION_PAIRING_RESULT)
                    }
                    ContextCompat.registerReceiver(
                        this@MainActivity,
                        receiver,
                        filter,
                        ContextCompat.RECEIVER_NOT_EXPORTED
                    )
                    onDispose {
                        unregisterReceiver(receiver)
                    }
                }

                LaunchedEffect(Unit) {
                    refreshState(runBootstrap = prefs.autoEnabled)
                }

                val lifecycleOwner = LocalLifecycleOwner.current
                androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            refreshState(runBootstrap = prefs.autoEnabled && !daemonOnline)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                icon = { Icon(Icons.Default.GraphicEq, contentDescription = null) },
                                label = { Text("Recordings") }
                            )
                            NavigationBarItem(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                icon = { Icon(Icons.Default.Security, contentDescription = null) },
                                label = { Text("Setup") }
                            )
                            NavigationBarItem(
                                selected = selectedTab == 2,
                                onClick = { selectedTab = 2 },
                                icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                label = { Text("Settings") }
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding)) {
                        when (selectedTab) {
                            0 -> HomeScreen(
                                recordings = recordings,
                                daemonOnline = daemonOnline,
                                daemonMethod = daemonMethod,
                                daemonStatus = daemonStatus,
                                autoEnabled = autoEnabled,
                                onToggleAuto = { enabled ->
                                    autoEnabled = enabled
                                    prefs.autoEnabled = enabled
                                    if (enabled) {
                                        RecorderKeepAlive.schedulePeriodic(this@MainActivity)
                                        refreshState(runBootstrap = true)
                                    } else {
                                        RecorderKeepAlive.cancelPeriodic(this@MainActivity)
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                DaemonClient(this@MainActivity, prefs).syncConfig()
                                            }
                                            refreshState(false)
                                        }
                                    }
                                },
                                onOpenDiagnostics = { showDiagnostics = true },
                                onSyncPending = {
                                    CallMonitorService.syncNow(this@MainActivity)
                                },
                                onManualToggleRecord = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            val client = DaemonClient(this@MainActivity, prefs)
                                            if (daemonStatus?.recording == true) {
                                                client.stopRecording()
                                            } else {
                                                client.startRecording("auto")
                                            }
                                        }
                                        refreshState(false)
                                    }
                                },
                                onDeleted = { id ->
                                    prefs.removeSavedRecording(id)
                                    recordings = prefs.getSavedRecordings()
                                }
                            )

                            1 -> SetupScreen(
                                selectedMode = bootstrapMode,
                                daemonOnline = daemonOnline,
                                lastMethod = daemonMethod,
                                lastDetail = daemonDetail,
                                colorOsWarning = colorOsWarning,
                                busy = busy,
                                onSelectMode = { mode: BootstrapMode ->
                                    bootstrapMode = mode
                                    prefs.bootstrapMode = mode
                                },
                                onStartOrReconnect = {
                                    refreshState(runBootstrap = true)
                                },
                                onOpenDiagnostics = { showDiagnostics = true }
                            )

                            2 -> SettingsScreen(
                                audioFormat = audioFormat,
                                dropSilent = dropSilent,
                                outputFolderUri = outputFolderUri,
                                enabledVoipPackages = enabledVoipPackages,
                                onSelectFormat = { fmt ->
                                    audioFormat = fmt
                                    prefs.audioFormat = fmt
                                    scope.launch(Dispatchers.IO) {
                                        DaemonClient(this@MainActivity, prefs).syncConfig()
                                    }
                                },
                                onToggleDropSilent = { ds ->
                                    dropSilent = ds
                                    prefs.dropSilent = ds
                                    scope.launch(Dispatchers.IO) {
                                        DaemonClient(this@MainActivity, prefs).syncConfig()
                                    }
                                },
                                onSetOutputFolderUri = { uri ->
                                    outputFolderUri = uri
                                    prefs.outputFolderUri = uri
                                },
                                onToggleVoipPackage = { pkg, checked ->
                                    val next = enabledVoipPackages.toMutableSet()
                                    if (checked) next.add(pkg) else next.remove(pkg)
                                    enabledVoipPackages = next
                                    prefs.enabledVoipPackages = next
                                    scope.launch(Dispatchers.IO) {
                                        DaemonClient(this@MainActivity, prefs).syncConfig()
                                    }
                                },
                                onOpenDiagnostics = { showDiagnostics = true }
                            )
                        }
                    }

                    if (showDiagnostics) {
                        DiagnosticsSheet(onDismiss = {
                            showDiagnostics = false
                            refreshState(false)
                        })
                    }
                }
            }
        }
    }
}
