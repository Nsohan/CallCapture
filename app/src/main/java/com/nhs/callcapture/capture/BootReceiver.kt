package com.nhs.callcapture.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.Prefs

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            val prefs = (context.applicationContext as? CallCaptureApp)?.prefs ?: Prefs(context)
            if (prefs.autoEnabled) {
                RecorderKeepAlive.schedulePeriodic(context)
                RecorderKeepAlive.triggerOnce(context)
            }
        }
    }
}
