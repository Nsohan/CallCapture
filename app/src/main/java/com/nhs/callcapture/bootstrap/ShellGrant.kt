package com.nhs.callcapture.bootstrap

data class ShellGrantReport(
    val writeSecureSettingsGranted: Boolean,
    val notificationListenerGranted: Boolean,
    val dozeWhitelistGranted: Boolean,
    val colorOsPermissionMonitoringEnabled: Boolean,
    val rawOutput: String
) {
    val needsColorOsToggle: Boolean
        get() = colorOsPermissionMonitoringEnabled && !writeSecureSettingsGranted
}

object ShellGrant {

    const val NOTIFICATION_LISTENER_COMPONENT =
        "com.nhs.callcapture/com.nhs.callcapture.calls.VoipNotificationListener"

    /**
     * Generates a shell snippet that checks ColorOS permission monitoring,
     * grants WRITE_SECURE_SETTINGS, notification listener access, and Doze exemption.
     */
    fun buildGrantCommands(packageName: String): String = buildString {
        appendLine("echo \"__PERM_MON=$(getprop persist.sys.permission.enable)\"")
        appendLine("pm grant $packageName android.permission.WRITE_SECURE_SETTINGS 2>&1 && echo '__WSS=OK' || echo '__WSS=FAIL'")
        appendLine("cmd notification allow_listener $NOTIFICATION_LISTENER_COMPONENT 2>&1 && echo '__NLS=OK' || echo '__NLS=FAIL'")
        appendLine("dumpsys deviceidle whitelist +$packageName 2>&1 && echo '__DOZE=OK' || echo '__DOZE=FAIL'")
    }

    fun parseReport(output: String): ShellGrantReport {
        val permLine = output.lineSequence()
            .firstOrNull { it.startsWith("__PERM_MON=") }
            ?.substringAfter("__PERM_MON=")
            ?.trim()
            ?: ""
        val permMonitoringOn = permLine.equals("true", ignoreCase = true) || permLine == "1"
        val wssOk = output.contains("__WSS=OK")
        val nlsOk = output.contains("__NLS=OK")
        val dozeOk = output.contains("__DOZE=OK")
        return ShellGrantReport(
            writeSecureSettingsGranted = wssOk,
            notificationListenerGranted = nlsOk,
            dozeWhitelistGranted = dozeOk,
            colorOsPermissionMonitoringEnabled = permMonitoringOn,
            rawOutput = output
        )
    }
}
