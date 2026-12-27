package com.rpduo.secstatusbar

import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Communicates with the embedded root helper script (`rpduo_sec_statusbar.sh`)
 * running via Retroid Handheld Settings -> Advanced -> Run script as Root.
 *
 * The script starts an allowlisted loopback bridge on 127.0.0.1:47291 so the app
 * can perform privileged actions (per-panel backlight, Wi-Fi/BT toggles, refresh rate,
 * fan mode, system shade) without needing a `su` binary.
 */
object RootShell {
    const val BRIDGE_HOST = "127.0.0.1"
    const val BRIDGE_PORT = 47291
    const val SCRIPT_ASSET_NAME = "rpduo_sec_statusbar.sh"
    const val SCRIPT_DOWNLOAD_NAME = "rpduo_sec_statusbar.sh"

    const val ACTION_ROOT_READY = "com.rpduo.secstatusbar.ACTION_ROOT_READY"
    const val ACTION_OPEN_SHADE = "com.rpduo.secstatusbar.ACTION_OPEN_SHADE"

    private const val CONNECT_TIMEOUT_MS = 800
    private const val READ_TIMEOUT_MS = 2000

    /**
     * Send a single allowlisted command to the root bridge daemon on 127.0.0.1:47291.
     */
    fun sendBridgeCommand(command: String): Result<String> {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(BRIDGE_HOST, BRIDGE_PORT), CONNECT_TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS
                val writer = OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
                writer.write(command.trim())
                writer.write("\n")
                writer.flush()
                socket.shutdownOutput()
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val response = reader.readText().trim()
                if (response.startsWith("OK")) {
                    Result.success(response)
                } else {
                    Result.failure(RuntimeException(response.ifBlank { "Empty bridge response" }))
                }
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun sendBridgeCommandAsync(command: String, onDone: ((Result<String>) -> Unit)? = null) {
        Thread {
            val res = sendBridgeCommand(command)
            onDone?.invoke(res)
        }.start()
    }

    fun pingBridgeAsync(onResult: (Boolean) -> Unit) {
        sendBridgeCommandAsync("PING") { res ->
            onResult(res.isSuccess && res.getOrNull()?.contains("PONG") == true)
        }
    }

    fun grantSelfPermissions(onDone: ((Result<String>) -> Unit)? = null) {
        sendBridgeCommandAsync("GRANT", onDone)
    }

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
     * Backlight sysfs files are world-readable (-rw-r--r--), so we can read them directly.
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

    fun openSystemShade(quickSettings: Boolean) {
        val which = if (quickSettings) "settings" else "notifications"
        sendBridgeCommandAsync("SHADE $which")
    }

    fun toggleWifi(enable: Boolean) {
        sendBridgeCommandAsync("WIFI ${if (enable) "enable" else "disable"}")
    }

    fun toggleBluetooth(enable: Boolean) {
        sendBridgeCommandAsync("BT ${if (enable) "enable" else "disable"}")
    }

    fun setFanMode(mode: Int, context: Context? = null): Boolean {
        // Retroid Pocket Duo fan_mode: 0=Off, 1=Quiet, 4=Smart, 5=Sport
        val ok = tryPutSystemInt(context, "fan_mode", mode)
        if (ok && context != null) {
            try {
                context.sendBroadcast(Intent("settings.notify.update.fan.ui.action"))
            } catch (_: Throwable) {
            }
        }
        sendBridgeCommandAsync("FAN $mode")
        return ok
    }

    fun setPerformanceMode(mode: Int, context: Context? = null): Boolean {
        // Retroid Pocket Duo performance_mode: 0=Standard, 1=Performance, 2=High
        val ok = tryPutSystemInt(context, "performance_mode", mode)
        sendBridgeCommandAsync("PERF $mode")
        return ok
    }

    fun setAutoRotate(enabled: Boolean, context: Context? = null): Boolean {
        val v = if (enabled) 1 else 0
        val ok = tryPutSystemInt(context, Settings.System.ACCELEROMETER_ROTATION, v)
        sendBridgeCommandAsync("ROTATE $v")
        return ok
    }

    fun setDoNotDisturb(enabled: Boolean) {
        sendBridgeCommandAsync("DND ${if (enabled) 1 else 0}")
    }

    fun setKeepScreenOn(enabled: Boolean, context: Context? = null): Boolean {
        val v = if (enabled) 1 else 0
        val ok = tryPutSystemInt(context, "keep_screen_on", v)
        sendBridgeCommandAsync("AWAKE $v")
        return ok
    }

    fun setNightLight(enabled: Boolean, context: Context? = null): Boolean {
        val v = if (enabled) 1 else 0
        var ok = false
        if (context != null) {
            try {
                ok = Settings.Secure.putInt(context.contentResolver, "night_display_activated", v)
            } catch (_: Throwable) {
            }
        }
        sendBridgeCommandAsync("NIGHT $v")
        return ok
    }

    fun setBatterySaver(enabled: Boolean, context: Context? = null): Boolean {
        val v = if (enabled) 1 else 0
        var ok = false
        if (context != null) {
            try {
                ok = Settings.Global.putInt(context.contentResolver, "low_power", v)
            } catch (_: Throwable) {
            }
        }
        sendBridgeCommandAsync("SAVER $v")
        return ok
    }

    fun setAirplaneMode(enabled: Boolean) {
        sendBridgeCommandAsync("AIRPLANE ${if (enabled) 1 else 0}")
    }

    fun setFocusLock(enabled: Boolean, context: Context? = null): Boolean {
        val v = if (enabled) 1 else 0
        val ok1 = tryPutSystemInt(context, "screen_focus_lock", v)
        val ok2 = tryPutSystemInt(context, "enable_system_key_focus_lock", v)
        sendBridgeCommandAsync("FOCUSLOCK $v")
        return ok1 || ok2
    }

    /**
     * Reads Retroid Pocket Duo's native secondary display volume setting (0..maxVol).
     * Uses headphone key when wired/BT/USB audio output is active.
     */
    fun readSecondaryVolume(context: Context, maxVol: Int, isHeadphones: Boolean): Int {
        val primaryKey = if (isHeadphones) "secondary_screen_volume_level_for_headphones" else "secondary_screen_volume_level"
        val v = try {
            Settings.System.getInt(context.contentResolver, primaryKey, -1)
        } catch (_: Throwable) {
            -1
        }
        if (v >= 0) return v.coerceIn(0, maxVol)
        return try {
            Settings.System.getInt(context.contentResolver, "secondary_screen_volume_level", maxVol / 2)
                .coerceIn(0, maxVol)
        } catch (_: Throwable) {
            maxVol / 2
        }
    }

    /**
     * Sets Retroid Pocket Duo's native secondary display volume (0..maxVol) via Settings.System
     * and the root bridge so it updates immediately on speaker or headphones.
     */
    fun setSecondaryVolume(context: Context, level: Int, maxVol: Int, isHeadphones: Boolean): Boolean {
        val clamped = level.coerceIn(0, maxVol)
        val key = if (isHeadphones) "secondary_screen_volume_level_for_headphones" else "secondary_screen_volume_level"
        val ok = tryPutSystemInt(context, key, clamped)
        val cmd = if (isHeadphones) "VOL_SEC_HP $clamped" else "VOL_SEC $clamped"
        sendBridgeCommandAsync(cmd)
        return ok
    }

    fun takeScreenshot() {
        sendBridgeCommandAsync("SCREENSHOT")
    }

    fun setRefreshRate(hz: Int, context: Context? = null): Boolean {
        val target = if (hz >= 120) 120 else 60
        var ok = false
        if (context != null) {
            try {
                val a = Settings.System.putFloat(context.contentResolver, "min_refresh_rate", target.toFloat())
                val b = Settings.System.putFloat(context.contentResolver, "peak_refresh_rate", target.toFloat())
                ok = a && b
            } catch (_: Throwable) {
            }
        }
        sendBridgeCommandAsync("REFRESH $target")
        return ok
    }

    fun setPanelBacklight(panelIndex: Int, normalized: Float, context: Context? = null) {
        // panel0-backlight max = 8191 (Top Display 0)
        // panel1-backlight max = 3445 (Bottom Display 2)
        val clamped = normalized.coerceIn(0.02f, 1.0f)
        val maxVal = readPanelMaxBacklight(panelIndex)
        val raw = (clamped * maxVal).toInt().coerceIn(1, maxVal)
        if (context != null && Settings.System.canWrite(context)) {
            try {
                if (panelIndex == 1) {
                    val lvl = (clamped * 100f).toInt().coerceIn(1, 100)
                    Settings.System.putInt(context.contentResolver, "dual_screen_brightness_level", lvl)
                } else {
                    val lvl = (clamped * 255f).toInt().coerceIn(4, 255)
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, lvl)
                }
            } catch (_: Throwable) {
            }
        }
        sendBridgeCommandAsync("BRIGHTNESS $panelIndex $raw")
    }

    private fun tryPutSystemInt(context: Context?, key: String, value: Int): Boolean {
        if (context != null) {
            try {
                return Settings.System.putInt(context.contentResolver, key, value)
            } catch (_: Throwable) {
            }
        }
        return false
    }

    /**
     * Stages the full multi-line root daemon script inside `/data/data/com.rpduo.secstatusbar/files/rpduo_daemon.sh`
     * with 0755 permissions so it is accessible from the global `init`/`pservice` mount namespace.
     */
    fun stageInternalDaemonScript(context: Context): File? {
        return try {
            val rawText = context.assets.open(SCRIPT_ASSET_NAME)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val unixBytes = rawText.replace("\r\n", "\n").replace("\r", "\n").toByteArray(Charsets.UTF_8)

            context.filesDir.parentFile?.setExecutable(true, false)
            context.filesDir.mkdirs()
            context.filesDir.setReadable(true, false)
            context.filesDir.setExecutable(true, false)

            val daemonFile = File(context.filesDir, "rpduo_daemon.sh")
            daemonFile.writeBytes(unixBytes)
            daemonFile.setReadable(true, false)
            daemonFile.setExecutable(true, false)
            daemonFile
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Exports a 1-single-line launcher script to `Download/rpduo_sec_statusbar.sh`
     * (matching Retroid Handheld Settings' line-by-line `Run script as Root` runner, like `duotune.sh`)
     * that executes the staged `/data/data/com.rpduo.secstatusbar/files/rpduo_daemon.sh setup`.
     */
    fun exportScriptToDownloads(context: Context): Result<String> {
        return try {
            val daemonFile = stageInternalDaemonScript(context)
                ?: return Result.failure(RuntimeException("Failed to stage internal daemon script"))
            // Use canonical /data/data/<pkg>/files/rpduo_daemon.sh path visible in root mount namespace
            val daemonPath = "/data/data/${context.packageName}/files/${daemonFile.name}"
            val oneLineLauncher =
                "/system/bin/sh $daemonPath setup </dev/null >/data/local/tmp/rpduo_secbar_boot.log 2>&1 &\n"
            val unixBytes = oneLineLauncher.toByteArray(Charsets.UTF_8)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

                // Remove any previous copy we own so MediaStore doesn't rename to " (1).sh"
                resolver.delete(
                    collection,
                    "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
                    arrayOf("rpduo_sec_statusbar%")
                )

                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, SCRIPT_DOWNLOAD_NAME)
                    put(MediaStore.Downloads.MIME_TYPE, "application/x-sh")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }

                val uri = resolver.insert(collection, values)
                    ?: return Result.failure(RuntimeException("Failed to create file in Downloads"))

                resolver.openOutputStream(uri)?.use { out ->
                    out.write(unixBytes)
                    out.flush()
                } ?: return Result.failure(RuntimeException("Failed to open output stream for Downloads"))

                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)

                Result.success("/sdcard/Download/$SCRIPT_DOWNLOAD_NAME")
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                val outFile = File(dir, SCRIPT_DOWNLOAD_NAME)
                outFile.writeBytes(unixBytes)
                Result.success(outFile.absolutePath)
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Opens Retroid Handheld Settings (`com.rp.settings/com.ro.settings.activity.MainSettingsActivity`)
     * where the user can go to Advanced -> Run script as Root.
     */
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
