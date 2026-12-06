package com.earguard.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.earguard.app.data.EarGuardPrefs
import com.earguard.app.service.EarGuardService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val prefs = EarGuardPrefs(context)
            if (prefs.autoStartOnBoot && prefs.monitoringEnabled) {
                EarGuardService.start(context)
            }
        }
    }
}
