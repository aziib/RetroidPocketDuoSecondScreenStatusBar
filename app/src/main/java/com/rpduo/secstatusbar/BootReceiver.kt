package com.rpduo.secstatusbar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Settings.canDrawOverlays(context)) return
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> safeStartService(context, openShade = false)
            SystemControls.ACTION_OPEN_SHADE -> {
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
            // SecNotificationListener auto-starts the FGS once system-bound.
        }
    }
}
