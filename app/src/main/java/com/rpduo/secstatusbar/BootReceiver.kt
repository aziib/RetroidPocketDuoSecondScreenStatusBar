package com.rpduo.secstatusbar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Settings.canDrawOverlays(context)) return
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            RootShell.ACTION_ROOT_READY -> {
                safeStartService(context, openShade = false)
            }
            RootShell.ACTION_OPEN_SHADE -> {
                if (!SecStatusBarService.isRunning) {
                    safeStartService(context, openShade = true)
                }
            }
        }
    }

    private fun safeStartService(context: Context, openShade: Boolean) {
        val serviceIntent = Intent(context, SecStatusBarService::class.java).apply {
            if (openShade) putExtra(SecStatusBarService.EXTRA_OPEN_SHADE, true)
        }
        try {
            context.startForegroundService(serviceIntent)
        } catch (_: Throwable) {
            // Android 16 may block FGS start from a background broadcast before the
            // NotificationListenerService binds; SecNotificationListener will auto-start it.
        }
    }
}
