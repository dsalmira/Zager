package com.zager.app.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.zager.app.data.ZagerPreferences

class ZagerBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val prefs = ZagerPreferences(context.applicationContext)
            if (!prefs.getAuthToken().isNullOrBlank() && prefs.settings.value.notificationsEnabled) {
                ZagerBackgroundService.start(context.applicationContext)
            }
        }
    }
}
