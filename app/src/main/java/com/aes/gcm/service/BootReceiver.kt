package com.aes.gcm.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts direct sensor reading after the phone reboots, if it was on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && SensorService.isEnabled(context)) {
            runCatching { SensorService.start(context) }
        }
    }
}
