package com.rpduo.secstatusbar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            RootShell.ACTION_ROOT_READY -> {
                if (Settings.canDrawOverlays(context)) {
                    val serviceIntent = Intent(context, SecStatusBarService::class.java)
                    context.startForegroundService(serviceIntent)
                }
            }
            RootShell.ACTION_OPEN_SHADE -> {
                if (Settings.canDrawOverlays(context) && !SecStatusBarService.isRunning) {
                    val serviceIntent = Intent(context, SecStatusBarService::class.java).apply {
                        putExtra(SecStatusBarService.EXTRA_OPEN_SHADE, true)
                    }
                    context.startForegroundService(serviceIntent)
                }
            }
        }
    }
}
