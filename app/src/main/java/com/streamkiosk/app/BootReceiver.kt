package com.streamkiosk.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Optionally launches StreamKiosk automatically when the device boots or updates.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val config = AppConfig(context)
            if (config.autoStartOnBoot && config.targetUrl.isNotEmpty()) {
                val launchIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                context.startActivity(launchIntent)
            }
        }
    }
}
