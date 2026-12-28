package com.rpduo.secstatusbar

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import java.io.File

/**
 * Pure rootless hardware & settings helper for Retroid Pocket Duo (Android 16).
 *
 * - Public Settings.System keys (Top Screen brightness, Auto-Rotate) work directly via WRITE_SETTINGS.
 * - Bottom Screen brightness works directly via WindowManager.LayoutParams.screenBrightness on Display 2.
 * - Night Light (Settings.Secure) and Battery Saver (Settings.Global) work directly via WRITE_SECURE_SETTINGS.
 * - Retroid OEM Settings.System keys (Bottom Volume, Refresh Rate, Fan, Performance, Keep Screen On,
 *   Focus Lock) are routed through our 100% rootless uid=2000 ShellBridgeClient (Shizuku or ADB shell
 *   helper), because Android 16's SettingsProvider blocks non-public Settings.System writes from app UIDs.
 */
object SystemControls {
    const val ACTION_OPEN_SHADE = "com.rpduo.secstatusbar.ACTION_OPEN_SHADE"
    const val TARGET_DISPLAY_ID = 2

    private fun readPanelMaxBacklight(panelIndex: Int): Int {
        val fallback = if (panelIndex == 0) 8191 else 3445
        return try {
            File("/sys/class/backlight/panel${panelIndex}-backlight/max_brightness")
                .readText().trim().toIntOrNull()?.takeIf { it > 0 } ?: fallback
        } catch (_: Throwable) {
            fallback
        }
    }

    /**
     * Backlight sysfs nodes are world-readable (-rw-r--r--), so reading requires zero root.
     */
    fun readPanelBacklight(panelIndex: Int): Float? {
        return try {
            val maxVal = readPanelMaxBacklight(panelIndex).toFloat()
            val raw = File("/sys/class/backlight/panel${panelIndex}-backlight/brightness")
                .readText().trim().toFloatOrNull() ?: return null
            (raw / maxVal).coerceIn(0f, 1f)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Sets Top Screen brightness (panelIndex = 0) via standard WRITE_SETTINGS.
     * Bottom Screen brightness (panelIndex = 1) is driven directly on Display 2 via
     * WindowManager.LayoutParams.screenBrightness in SecStatusBarService.
     */
    fun setTopScreenBrightness(context: Context, normalized: Float): Boolean {
        val clamped = normalized.coerceIn(0.02f, 1.0f)
        if (!Settings.System.canWrite(context)) return false
        return try {
            val lvl = (clamped * 255f).toInt().coerceIn(4, 255)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, lvl)
        } catch (_: Throwable) {
            false
        }
    }

    fun setAutoRotate(context: Context, enabled: Boolean): Boolean {
        return try {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.ACCELEROMETER_ROTATION,
                if (enabled) 1 else 0
            )
        } catch (_: Throwable) {
            false
        }
    }

    fun setRefreshRate(context: Context, hz: Int): Boolean {
        val target = if (hz >= 120) 120f else 60f
        val targetStr = if (hz >= 120) "120.0" else "60.0"
        if (ShellBridgeClient.putSystemSetting("min_refresh_rate", targetStr) &&
            ShellBridgeClient.putSystemSetting("peak_refresh_rate", targetStr)
        ) {
            return true
        }
        return try {
            val a = Settings.System.putFloat(context.contentResolver, "min_refresh_rate", target)
            val b = Settings.System.putFloat(context.contentResolver, "peak_refresh_rate", target)
            a && b
        } catch (_: Throwable) {
            false
        }
    }

    fun setFanMode(context: Context, mode: Int): Boolean {
        val ok = putOemSystemInt(context, "fan_mode", mode)
        if (ok) {
            try {
                context.sendBroadcast(Intent("settings.notify.update.fan.ui.action"))
            } catch (_: Throwable) {
            }
        }
        return ok
    }

    fun setPerformanceMode(context: Context, mode: Int): Boolean {
        return putOemSystemInt(context, "performance_mode", mode)
    }

    /**
     * L2/R2 trigger input mode on Retroid Pocket Duo:
     * 0 = Analog, 1 = Digital, 2 = Both (Analog + Digital).
     */
    fun setTriggerMode(context: Context, mode: Int): Boolean {
        return putOemSystemInt(context, "trigger_input_mode", mode.coerceIn(0, 2))
    }

    /**
     * Controller style on Retroid Pocket Duo:
     * 0 = Xbox (temp_abxy_layout_mode=0, flip_button_layout=1, no_create_gamepad_button_layout=0)
     * 1 = Retro (temp_abxy_layout_mode=1, flip_button_layout=0, no_create_gamepad_button_layout=0)
     * 2 = Disconnected (temp_abxy_layout_mode=2, flip_button_layout=0, no_create_gamepad_button_layout=1)
     */
    fun setControllerStyle(context: Context, mode: Int): Boolean {
        val m = mode.coerceIn(0, 2)
        val flip = if (m == 0) 1 else 0
        val noCreate = if (m == 2) 1 else 0
        val ok1 = putOemSystemInt(context, "temp_abxy_layout_mode", m)
        val ok2 = putOemSystemInt(context, "flip_button_layout", flip)
        val ok3 = putOemSystemInt(context, "no_create_gamepad_button_layout", noCreate)
        return ok1 && (ok2 || ok3)
    }

    fun setKeepScreenOn(context: Context, enabled: Boolean): Boolean {
        return putOemSystemInt(context, "keep_screen_on", if (enabled) 1 else 0)
    }

    fun setFocusLock(context: Context, enabled: Boolean): Boolean {
        val v = if (enabled) 1 else 0
        val ok1 = putOemSystemInt(context, "screen_focus_lock", v)
        val ok2 = putOemSystemInt(context, "enable_system_key_focus_lock", v)
        return ok1 || ok2
    }

    fun setNightLight(context: Context, enabled: Boolean): Boolean {
        return try {
            Settings.Secure.putInt(context.contentResolver, "night_display_activated", if (enabled) 1 else 0)
        } catch (_: Throwable) {
            false
        }
    }

    fun setBatterySaver(context: Context, enabled: Boolean): Boolean {
        return try {
            Settings.Global.putInt(context.contentResolver, "low_power", if (enabled) 1 else 0)
        } catch (_: Throwable) {
            false
        }
    }

    fun readSecondaryVolume(context: Context, maxVol: Int, isHeadphones: Boolean): Int {
        if (isHeadphones) {
            val hp = try {
                Settings.System.getInt(context.contentResolver, "secondary_screen_volume_level_for_headphones", -1)
            } catch (_: Throwable) {
                -1
            }
            if (hp >= 0) return hp.coerceIn(0, maxVol)
        }
        return try {
            Settings.System.getInt(context.contentResolver, "secondary_screen_volume_level", maxVol / 2)
                .coerceIn(0, maxVol)
        } catch (_: Throwable) {
            maxVol / 2
        }
    }

    fun setSecondaryVolume(context: Context, level: Int, maxVol: Int, isHeadphones: Boolean): Boolean {
        val clamped = level.coerceIn(0, maxVol)
        val okMain = putOemSystemInt(context, "secondary_screen_volume_level", clamped)
        val okHp = if (isHeadphones) {
            putOemSystemInt(context, "secondary_screen_volume_level_for_headphones", clamped)
        } else {
            false
        }
        return okMain || okHp
    }

    fun hasWriteSecureSettings(context: Context): Boolean {
        return context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    fun isScreenshotServiceEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.contains(SecScreenshotService::class.java.name) ||
            enabled.contains("${context.packageName}/.SecScreenshotService")
    }

    private fun putOemSystemInt(context: Context, key: String, value: Int): Boolean {
        if (ShellBridgeClient.putSystemSetting(key, value.toString())) {
            return true
        }
        return try {
            Settings.System.putInt(context.contentResolver, key, value)
        } catch (_: Throwable) {
            false
        }
    }

    fun openHandheldSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent().apply {
                component = ComponentName(
                    "com.rp.settings",
                    "com.ro.settings.activity.MainSettingsActivity"
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent("com.android.settings.action.EXTRA_SETTINGS").apply {
                `package` = "com.rp.settings"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: Throwable) {
            }
        }
        return false
    }
}
