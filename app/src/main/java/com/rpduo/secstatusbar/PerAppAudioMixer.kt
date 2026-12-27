package com.rpduo.secstatusbar

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.media.audiofx.DynamicsProcessing
import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.log10

/**
 * 100% rootless Per-App Audio Volume mixer using:
 * 1. `android.permission.DUMP` (direct `ServiceManager.getService("audio").dump(...)` over Binder,
 *    with automatic fallback to `ShellBridgeClient.dumpAudioPlayers()` when connected) to discover
 *    active per-app `AudioPlaybackConfiguration` session IDs.
 * 2. Official Android `DynamicsProcessing` audio effect (`MODIFY_AUDIO_SETTINGS`, API 28+) attached
 *    to each app's `audioSessionId` (`> 0`) to smoothly attenuate gain from 0 dB (100%) to -100 dB (0%).
 */
object PerAppAudioMixer {

    data class AppAudioItem(
        val packageName: String,
        val uid: Int,
        val appName: String,
        val appIcon: Drawable?,
        val sessionIds: Set<Int>,
        val isPlaying: Boolean,
        val volumeFraction: Float
    )

    data class ScanResult(
        val hasDumpAccess: Boolean,
        val apps: List<AppAudioItem>
    )

    private val dumpExecutor = Executors.newCachedThreadPool()

    // Persisted per-package user volume choices (0f..1f); defaults to 1f (100%).
    private val packageVolumes = ConcurrentHashMap<String, Float>()

    // Active DynamicsProcessing effects keyed by audioSessionId (> 0).
    private val activeEffects = ConcurrentHashMap<Int, DynamicsProcessing>()

    // Latest discovered session IDs per package so dragging a slider updates all active tracks of that app.
    private val packageSessions = ConcurrentHashMap<String, Set<Int>>()

    private val RE_UID_PID = Regex("""u/pid:(\d+)/(\d+)""")
    private val RE_STATE = Regex("""state:(\w+)""")
    private val RE_SESSION_ID = Regex("""sessionId:(\d+)""")

    fun hasDumpPermission(context: Context): Boolean {
        return context.checkSelfPermission(android.Manifest.permission.DUMP) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun isAvailable(context: Context): Boolean {
        return hasDumpPermission(context) || ShellBridgeClient.isConnected()
    }

    /**
     * Scans active/paused audio playback sessions, prunes dead DynamicsProcessing effects,
     * and auto-applies saved per-package volumes to any newly created sessions.
     */
    fun scanActiveApps(context: Context): ScanResult {
        val rawDump = fetchAudioDumpText(context) ?: return ScanResult(
            hasDumpAccess = isAvailable(context),
            apps = emptyList()
        )

        val uidSessions = LinkedHashMap<Int, MutableSet<Int>>()
        val uidPlaying = HashMap<Int, Boolean>()

        var inPlayersSection = false
        for (line in rawDump.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("players:")) {
                inPlayersSection = true
                continue
            }
            if (inPlayersSection && (trimmed.startsWith("Events log:") || trimmed.startsWith("ducked players"))) {
                inPlayersSection = false
                continue
            }
            if (!trimmed.contains("AudioPlaybackConfiguration")) continue
            // If we dumped full audio service, only parse the active players table (skip history logs).
            if (rawDump.contains("PlaybackActivityMonitor") && !inPlayersSection) continue

            val sid = RE_SESSION_ID.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            if (sid <= 0) continue

            val uid = RE_UID_PID.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: continue
            if (uid < 10_000) continue

            val state = RE_STATE.find(trimmed)?.groupValues?.getOrNull(1)?.lowercase().orEmpty()
            // Strictly show ONLY apps actively making sound right now
            if (state != "started") continue

            uidSessions.getOrPut(uid) { LinkedHashSet() }.add(sid)
            if (state == "started") {
                uidPlaying[uid] = true
            }
        }

        val pm = context.packageManager
        val ownPkg = context.packageName
        val allLiveSessionIds = HashSet<Int>()
        val items = ArrayList<AppAudioItem>()

        for ((uid, sids) in uidSessions) {
            val pkg = try {
                pm.getPackagesForUid(uid)?.firstOrNull()
            } catch (_: Throwable) {
                null
            } ?: continue
            if (pkg == ownPkg || pkg == "com.android.systemui") continue

            val appName = try {
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai).toString()
            } catch (_: Throwable) {
                pkg.substringAfterLast('.')
            }
            val appIcon = try {
                pm.getApplicationIcon(pkg)
            } catch (_: Throwable) {
                null
            }

            allLiveSessionIds.addAll(sids)
            packageSessions[pkg] = sids.toSet()

            val vol = packageVolumes[pkg] ?: 1.0f
            if (vol < 0.99f) {
                // Re-apply saved gain to any newly opened session for this app
                sids.forEach { sid -> applyGainToSession(sid, vol) }
            }

            items.add(
                AppAudioItem(
                    packageName = pkg,
                    uid = uid,
                    appName = appName,
                    appIcon = appIcon,
                    sessionIds = sids.toSet(),
                    isPlaying = uidPlaying[uid] == true,
                    volumeFraction = vol
                )
            )
        }

        // Release stale DynamicsProcessing effects for sessions that have ended
        val staleIds = activeEffects.keys.filter { it !in allLiveSessionIds }
        for (sid in staleIds) {
            releaseSessionEffect(sid)
        }

        items.sortWith(compareByDescending<AppAudioItem> { it.isPlaying }.thenBy { it.appName.lowercase() })
        return ScanResult(hasDumpAccess = true, apps = items)
    }

    /**
     * Adjusts per-app volume (0.0f..1.0f) across all active audio sessions belonging to `packageName`
     * using `DynamicsProcessing.setInputGainAllChannelsTo(gainDb)`.
     */
    fun setAppVolume(packageName: String, fraction: Float): Boolean {
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped >= 0.99f) {
            packageVolumes.remove(packageName)
        } else {
            packageVolumes[packageName] = clamped
        }
        val sessions = packageSessions[packageName] ?: return false
        var anyOk = false
        for (sid in sessions) {
            if (applyGainToSession(sid, clamped)) {
                anyOk = true
            }
        }
        return anyOk
    }

    fun getAppVolume(packageName: String): Float = packageVolumes[packageName] ?: 1.0f

    fun releaseAll() {
        val keys = activeEffects.keys.toList()
        for (sid in keys) {
            releaseSessionEffect(sid)
        }
        packageSessions.clear()
    }

    /**
     * Perceptual logarithmic gain curve:
     * 100% -> 0 dB, 50% -> -10.5 dB, 25% -> -21.1 dB, 10% -> -35 dB, 0% -> -100 dB (silent).
     */
    private fun fractionToGainDb(fraction: Float): Float {
        if (fraction >= 0.99f) return 0f
        if (fraction <= 0.01f) return -100f
        return (35.0 * log10(fraction.toDouble())).toFloat().coerceIn(-70f, 0f)
    }

    private fun applyGainToSession(sessionId: Int, fraction: Float): Boolean {
        if (sessionId <= 0) return false
        if (fraction >= 0.99f) {
            releaseSessionEffect(sessionId)
            return true
        }
        val gainDb = fractionToGainDb(fraction)
        return try {
            val dp = activeEffects[sessionId] ?: createEffect(sessionId)?.also {
                activeEffects[sessionId] = it
            } ?: return false
            dp.setInputGainAllChannelsTo(gainDb)
            if (!dp.enabled) {
                dp.enabled = true
            }
            true
        } catch (_: Throwable) {
            // Recreate once if the previous session effect became invalid
            releaseSessionEffect(sessionId)
            try {
                val dp = createEffect(sessionId) ?: return false
                dp.setInputGainAllChannelsTo(gainDb)
                dp.enabled = true
                activeEffects[sessionId] = dp
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun createEffect(sessionId: Int): DynamicsProcessing? {
        return try {
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                1,
                false, 0,
                false, 0,
                false, 0,
                false
            ).build()
            DynamicsProcessing(100, sessionId, config)
        } catch (_: Throwable) {
            null
        }
    }

    private fun releaseSessionEffect(sessionId: Int) {
        val dp = activeEffects.remove(sessionId) ?: return
        try {
            dp.setInputGainAllChannelsTo(0f)
        } catch (_: Throwable) {
        }
        try {
            dp.enabled = false
        } catch (_: Throwable) {
        }
        try {
            dp.release()
        } catch (_: Throwable) {
        }
    }

    private fun fetchAudioDumpText(context: Context): String? {
        if (hasDumpPermission(context)) {
            dumpAudioDirectViaBinder()?.let { return it }
        }
        ShellBridgeClient.dumpAudioPlayers()?.let { return it }
        return null
    }

    /**
     * Dumps `audio` system service directly via `IBinder.dump()` using the app's `DUMP` permission.
     * Drains the pipe concurrently on a reader thread so large dumps (> 64 KB) never deadlock.
     */
    @SuppressLint("PrivateApi")
    private fun dumpAudioDirectViaBinder(): String? {
        return try {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "audio") as? IBinder
                ?: return null
            val pipe = ParcelFileDescriptor.createPipe()
            val readPfd = pipe[0]
            val writePfd = pipe[1]

            val sb = StringBuilder()
            val readerFuture = dumpExecutor.submit {
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(readPfd).use { ins ->
                        BufferedReader(InputStreamReader(ins)).use { br ->
                            var line: String?
                            var inPlayers = false
                            while (br.readLine().also { line = it } != null) {
                                val t = line!!.trim()
                                if (t.startsWith("PlaybackActivityMonitor")) {
                                    sb.append(t).append('\n')
                                } else if (t.startsWith("players:")) {
                                    inPlayers = true
                                    sb.append("players:\n")
                                } else if (inPlayers && (t.startsWith("Events log:") || t.startsWith("ducked players"))) {
                                    inPlayers = false
                                    sb.append("Events log:\n")
                                } else if (inPlayers && t.contains("AudioPlaybackConfiguration")) {
                                    sb.append(t).append('\n')
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }

            try {
                binder.dump(writePfd.fileDescriptor, emptyArray())
            } finally {
                try {
                    writePfd.close()
                } catch (_: Throwable) {
                }
            }

            readerFuture.get(2500L, TimeUnit.MILLISECONDS)
            val text = sb.toString()
            if (text.contains("PlaybackActivityMonitor") || text.contains("AudioPlaybackConfiguration")) text else null
        } catch (_: Throwable) {
            null
        }
    }
}
