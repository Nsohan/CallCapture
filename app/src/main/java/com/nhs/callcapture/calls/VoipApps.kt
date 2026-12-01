package com.nhs.callcapture.calls

import android.content.pm.PackageManager

data class VoipAppEntry(
    val packageName: String,
    val displayName: String,
    val folderName: String,
    val groupKey: String,
    val caveat: String? = null
)

/**
 * Complete 16-package calling app registry adopted from jemcik/JemRec.
 */
object VoipApps {

    val KNOWN: List<VoipAppEntry> = listOf(
        VoipAppEntry("com.whatsapp", "WhatsApp", "WhatsApp", "whatsapp"),
        VoipAppEntry("com.whatsapp.w4b", "WhatsApp Business", "WhatsAppBusiness", "whatsapp_w4b"),
        VoipAppEntry("org.telegram.messenger", "Telegram", "Telegram", "telegram"),
        VoipAppEntry("org.telegram.messenger.web", "Telegram (Direct)", "Telegram", "telegram"),
        VoipAppEntry("org.telegram.messenger.beta", "Telegram Beta", "Telegram", "telegram"),
        VoipAppEntry("org.thunderdog.challegram", "Telegram X", "TelegramX", "telegram_x"),
        VoipAppEntry("org.thoughtcrime.securesms", "Signal", "Signal", "signal"),
        VoipAppEntry("com.viber.voip", "Viber", "Viber", "viber"),
        VoipAppEntry("com.google.android.apps.tachyon", "Google Meet", "Meet", "meet"),
        VoipAppEntry(
            "com.imo.android.imoim",
            "imo",
            "imo",
            "imo",
            caveat = "Bluetooth SCO audio may not route through the voice-communication mixer on some devices."
        ),
        VoipAppEntry(
            "com.imo.android.imoimhd",
            "imo HD",
            "imo",
            "imo",
            caveat = "Bluetooth SCO audio may not route through the voice-communication mixer on some devices."
        ),
        VoipAppEntry(
            "com.imo.android.imoimlite",
            "imo Lite",
            "imo",
            "imo",
            caveat = "Bluetooth SCO audio may not route through the voice-communication mixer on some devices."
        ),
        VoipAppEntry("com.facebook.orca", "Messenger", "Messenger", "messenger"),
        VoipAppEntry("com.google.android.apps.googlevoice", "Google Voice", "GoogleVoice", "google_voice"),
        VoipAppEntry(
            "us.zoom.videomeetings",
            "Zoom",
            "Zoom",
            "zoom",
            caveat = "Enable 'Original Sound' in Zoom settings if near-side voice is suppressed."
        ),
        VoipAppEntry("com.tencent.mm", "WeChat", "WeChat", "wechat")
    )

    private val BY_PACKAGE: Map<String, VoipAppEntry> = KNOWN.associateBy { it.packageName }

    fun findByPackage(pkg: String?): VoipAppEntry? =
        if (pkg.isNullOrBlank()) null else BY_PACKAGE[pkg]

    fun isKnownVoipPackage(pkg: String?): Boolean = findByPackage(pkg) != null

    fun allPackages(): Set<String> = BY_PACKAGE.keys

    fun isInstalled(pm: PackageManager, pkg: String): Boolean = runCatching {
        pm.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)
}
