package com.nhs.callcapture.bootstrap

import android.content.Context
import android.util.Base64
import com.nhs.callcapture.BootstrapMode
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.Prefs
import com.nhs.callcapture.capture.DaemonClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed class BootstrapResult(val isReady: Boolean, val summary: String) {
    data class Ready(val method: String, val grantReport: ShellGrantReport?) :
        BootstrapResult(true, "Daemon active via $method")

    data object NeedsAdbPairing :
        BootstrapResult(false, "Wireless Debugging pairing required")

    data object NeedsShizukuPermission :
        BootstrapResult(false, "Shizuku permission required")

    data class Failed(val reason: String) :
        BootstrapResult(false, reason)
}

object BootstrapManager {

    private const val DAEMON_ASSET = "callcapture-daemon.jar"
    private const val DEVICE_DIR = "/data/local/tmp/callcapture"
    private const val DEVICE_JAR = "$DEVICE_DIR/callcapture-daemon.jar"
    private const val DEVICE_STAGING = "$DEVICE_DIR/staging"
    private const val DEVICE_PORT_FILE = "$DEVICE_DIR/daemon.port"
    private const val DEVICE_PID_FILE = "$DEVICE_DIR/daemon.pid"
    private const val DEVICE_LOG_FILE = "$DEVICE_DIR/daemon.log"

    private val bootstrapMutex = Mutex()

    suspend fun ensureDaemonRunning(context: Context, forceRestart: Boolean = false): BootstrapResult =
        bootstrapMutex.withLock {
            ensureDaemonRunningLocked(context, forceRestart)
        }

    private suspend fun ensureDaemonRunningLocked(context: Context, forceRestart: Boolean): BootstrapResult {
        val appCtx = context.applicationContext
        val prefs = (appCtx as? CallCaptureApp)?.prefs ?: Prefs(appCtx)

        // 1. Fast path: daemon already running and reachable
        if (!forceRestart) {
            val client = DaemonClient(appCtx, prefs)
            if (client.ping() != null) {
                client.syncConfig()
                return BootstrapResult.Ready(prefs.lastBootstrapMethod.ifBlank { "existing" }, null)
            }
        }

        val order = when (prefs.bootstrapMode) {
            BootstrapMode.AUTO -> listOf(BootstrapMode.ROOT, BootstrapMode.SHIZUKU, BootstrapMode.ADB_WIFI)
            else -> listOf(prefs.bootstrapMode)
        }

        val jarBytes = runCatching {
            appCtx.assets.open(DAEMON_ASSET).use { it.readBytes() }
        }.getOrElse {
            return BootstrapResult.Failed("Missing asset $DAEMON_ASSET: ${it.message}")
        }

        val launchToken = prefs.rotateLaunchToken()
        val daemonToken = prefs.getOrCreateDaemonToken()
        val script = buildLaunchScript(
            context = appCtx,
            prefs = prefs,
            jarBytes = jarBytes,
            daemonToken = daemonToken,
            launchToken = launchToken
        )

        var lastError = "No privilege provider available"

        for (mode in order) {
            when (mode) {
                BootstrapMode.ROOT -> {
                    if (!RootShell.isAvailable()) {
                        lastError = "Root (su) not available"
                        continue
                    }
                    val execRes = RootShell.exec(script)
                    val grant = ShellGrant.parseReport(execRes.output)
                    prefs.colorOsPermMonitorWarning = grant.needsColorOsToggle
                    val ready = waitForDaemon(appCtx, prefs)
                    if (ready) {
                        prefs.lastBootstrapMethod = "root"
                        prefs.lastBootstrapDetail = "Active via Root (su)"
                        return BootstrapResult.Ready("root", grant)
                    }
                    lastError = "Root launched daemon but ping failed: ${execRes.output.takeLast(300)}"
                }

                BootstrapMode.SHIZUKU -> {
                    if (!ShizukuShell.isAvailable()) {
                        lastError = "Shizuku service not running"
                        continue
                    }
                    if (!ShizukuShell.hasPermission()) {
                        if (prefs.bootstrapMode == BootstrapMode.SHIZUKU) {
                            return BootstrapResult.NeedsShizukuPermission
                        }
                        lastError = "Shizuku permission not granted"
                        continue
                    }
                    val execRes = runCatching { ShizukuShell.exec(script) }
                        .getOrElse { ShellExecResult(-1, it.message ?: "Shizuku exec failed") }
                    val grant = ShellGrant.parseReport(execRes.output)
                    prefs.colorOsPermMonitorWarning = grant.needsColorOsToggle
                    val ready = waitForDaemon(appCtx, prefs)
                    if (ready) {
                        prefs.lastBootstrapMethod = "shizuku"
                        prefs.lastBootstrapDetail = "Active via Shizuku"
                        return BootstrapResult.Ready("shizuku", grant)
                    }
                    lastError = "Shizuku launched daemon but ping failed: ${execRes.output.takeLast(300)}"
                }

                BootstrapMode.ADB_WIFI -> {
                    val adb = AdbShell.getInstance(appCtx)
                    when (val outcome = adb.exec(script)) {
                        is AdbExecOutcome.PairingRequired -> {
                            if (prefs.bootstrapMode == BootstrapMode.ADB_WIFI || order.last() == mode) {
                                return BootstrapResult.NeedsAdbPairing
                            }
                            lastError = "ADB Wi-Fi pairing required"
                        }
                        is AdbExecOutcome.Error -> {
                            lastError = outcome.message
                        }
                        is AdbExecOutcome.Success -> {
                            val grant = ShellGrant.parseReport(outcome.result.output)
                            prefs.colorOsPermMonitorWarning = grant.needsColorOsToggle
                            val ready = waitForDaemon(appCtx, prefs)
                            if (ready) {
                                prefs.lastBootstrapMethod = "adb_wifi"
                                prefs.lastBootstrapDetail = if (grant.needsColorOsToggle) {
                                    "Active via ADB Wi-Fi (ColorOS permission monitoring is ON)"
                                } else {
                                    "Active via ADB Wi-Fi"
                                }
                                return BootstrapResult.Ready("adb_wifi", grant)
                            }
                            lastError = "ADB Wi-Fi launched daemon but ping failed: ${outcome.result.output.takeLast(300)}"
                        }
                    }
                }

                BootstrapMode.AUTO -> Unit
            }
        }

        prefs.lastBootstrapDetail = lastError
        return BootstrapResult.Failed(lastError)
    }

    private suspend fun waitForDaemon(context: Context, prefs: Prefs): Boolean {
        val client = DaemonClient(context, prefs)
        repeat(15) {
            delay(200L)
            if (client.ping() != null) {
                client.syncConfig()
                return true
            }
        }
        return false
    }

    private fun buildLaunchScript(
        context: Context,
        prefs: Prefs,
        jarBytes: ByteArray,
        daemonToken: String,
        launchToken: String
    ): String {
        val b64 = Base64.encodeToString(jarBytes, Base64.NO_WRAP)
        val pkgList = prefs.enabledVoipPackages.joinToString(",")
        val formatExt = prefs.audioFormat.ext
        val port = prefs.daemonPort
        val component = "${context.packageName}/.capture.CallMonitorService"
        val autoFlag = if (prefs.autoEnabled) "--auto-watch" else ""
        val silentFlag = if (prefs.dropSilent) "--drop-silent" else ""

        return buildString {
            appendLine("mkdir -p $DEVICE_STAGING")
            appendLine("chmod 700 $DEVICE_DIR $DEVICE_STAGING")
            appendLine("pkill -f 'com\\.nhs\\.callcapture\\.shell\\.Main' >/dev/null 2>&1 || true")
            appendLine("rm -f $DEVICE_PORT_FILE $DEVICE_PID_FILE")
            appendLine("cat <<'__JAR_B64__' | base64 -d > $DEVICE_JAR")
            appendLine(b64)
            appendLine("__JAR_B64__")
            appendLine("chmod 644 $DEVICE_JAR")
            append(ShellGrant.buildGrantCommands(context.packageName))
            append("CALLCAPTURE_TOKEN='$daemonToken' CLASSPATH=$DEVICE_JAR ")
            append("nohup app_process /data/local/tmp com.nhs.callcapture.shell.Main ")
            append("--mode daemon --port $port --workdir $DEVICE_STAGING ")
            append("--portfile $DEVICE_PORT_FILE --pidfile $DEVICE_PID_FILE ")
            append("--app-component $component --launch-token '$launchToken' ")
            append("--format $formatExt ")
            if (pkgList.isNotEmpty()) append("--pkg '$pkgList' ")
            if (autoFlag.isNotEmpty()) append("$autoFlag ")
            if (silentFlag.isNotEmpty()) append("$silentFlag ")
            appendLine(">$DEVICE_LOG_FILE 2>&1 </dev/null &")
            appendLine("sleep 0.3")
        }
    }
}
