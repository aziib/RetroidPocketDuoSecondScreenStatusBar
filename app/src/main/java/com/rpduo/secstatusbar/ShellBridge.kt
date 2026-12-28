package com.rpduo.secstatusbar

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import rikka.shizuku.Shizuku
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Shared 100% rootless uid=2000 (shell) Binder protocol for Retroid Pocket Duo:
 * 1. Writes allowlisted OEM Settings.System keys (Bottom Volume, Refresh Rate, Fan, Perf, Awake, Focus Lock).
 * 2. Watches Display 2's hardware touchscreen (`fts_ts_sec`) as uid=2000 (group `input`, zero root!)
 *    so top-edge swipe-down opens the shade even over fullscreen immersive games & dual-screen apps.
 */
object ShellBridgeProtocol {
    const val DESCRIPTOR = "com.rpduo.secstatusbar.IShellSettings"
    const val AUTHORITY = "com.rpduo.secstatusbar.shellbridge"
    const val METHOD_REGISTER_BINDER = "register_binder"
    const val METHOD_OPEN_SHADE = "open_shade"
    const val EXTRA_BINDER = "binder"
    const val ACTION_BRIDGE_CHANGED = "com.rpduo.secstatusbar.ACTION_BRIDGE_CHANGED"

    const val TX_PING = IBinder.FIRST_CALL_TRANSACTION
    const val TX_PUT_SYSTEM = IBinder.FIRST_CALL_TRANSACTION + 1
    const val TX_SHUTDOWN = IBinder.FIRST_CALL_TRANSACTION + 2
    const val TX_DUMP_AUDIO = IBinder.FIRST_CALL_TRANSACTION + 3

    val ALLOWED_SYSTEM_KEYS = setOf(
        "secondary_screen_volume_level",
        "secondary_screen_volume_level_for_headphones",
        "fan_mode",
        "performance_mode",
        "trigger_input_mode",
        "temp_abxy_layout_mode",
        "flip_button_layout",
        "no_create_gamepad_button_layout",
        "min_refresh_rate",
        "peak_refresh_rate",
        "keep_screen_on",
        "screen_focus_lock",
        "enable_system_key_focus_lock"
    )

    private val NUMERIC_RE = Regex("^-?[0-9]{1,5}(\\.[0-9]{1,3})?$")

    fun isAllowed(key: String, value: String): Boolean {
        return key in ALLOWED_SYSTEM_KEYS && NUMERIC_RE.matches(value)
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    fun callAppProvider(method: String, extras: Bundle? = null): Pair<Bundle?, IBinder?> {
        return try {
            val amClass = Class.forName("android.app.ActivityManager")
            val iAm = amClass.getMethod("getService").invoke(null) ?: return null to null
            val token = Binder()
            val getCp = iAm.javaClass.methods.firstOrNull { m ->
                m.name == "getContentProviderExternal" && m.parameterTypes.size == 4
            } ?: return null to null
            val holder = getCp.invoke(iAm, AUTHORITY, 0, token, "*rpduo*") ?: return null to null
            val provider = holder.javaClass.getField("provider").get(holder) ?: return null to null

            val attr = AttributionSource.Builder(Process.myUid())
                .setPackageName(if (Process.myUid() == Process.SHELL_UID) "com.android.shell" else "android")
                .build()
            val callMethod = provider.javaClass.methods.firstOrNull { m ->
                m.name == "call" && m.parameterTypes.size == 5 &&
                    m.parameterTypes[0] == AttributionSource::class.java
            } ?: return null to null

            val res = callMethod.invoke(provider, attr, AUTHORITY, method, null, extras) as? Bundle
            val asBinderMethod = provider.javaClass.methods.firstOrNull { it.name == "asBinder" }
            val providerBinder = asBinderMethod?.invoke(provider) as? IBinder
            res to providerBinder
        } catch (_: Throwable) {
            null to null
        }
    }
}

/**
 * Rootless `uid=2000` (group `input`) hardware top-edge swipe watcher for Display 2 (`fts_ts_sec`).
 * Blocks cleanly on kernel `read()` (0% idle CPU) and triggers METHOD_OPEN_SHADE whenever
 * the user swipes down from the top bezel (`startY <= 84px`, `dy >= 84px`, `dy > |dx| * 1.2`),
 * working reliably over every fullscreen game, emulator, and dual-screen `Presentation` app.
 */
class SecTouchSwipeWatcher(private val activeFlag: AtomicBoolean) {

    companion object {
        private const val EV_ABS = 3
        private const val EV_KEY = 1
        private const val CODE_MT_SLOT = 0x2f
        private const val CODE_MT_POS_X = 0x35
        private const val CODE_MT_POS_Y = 0x36
        private const val CODE_MT_TRACKING_ID = 0x39
        private const val CODE_BTN_TOUCH = 0x14a

        private const val TOP_EDGE_MAX_Y = 64
        private const val MIN_SWIPE_DY = 110
        private const val DEBOUNCE_MS = 650L
    }

    private var workerThread: Thread? = null

    fun start() {
        if (workerThread != null) return
        val t = Thread({ runLoop() }, "RPDuoSecTouchWatcher")
        t.isDaemon = true
        workerThread = t
        t.start()
    }

    private fun findSecondaryTouchDevice(): File? {
        val sysInput = File("/sys/class/input")
        val entries = sysInput.listFiles() ?: return null
        for (entry in entries) {
            val name = entry.name
            if (!name.startsWith("event")) continue
            val devName = try {
                File(entry, "device/name").readText().trim()
            } catch (_: Throwable) {
                ""
            }
            if (devName == "fts_ts_sec") {
                val dev = File("/dev/input/$name")
                if (dev.exists() && dev.canRead()) return dev
            }
        }
        return null
    }

    private fun runLoop() {
        val buf = ByteArray(24) // 64-bit Linux struct input_event (24 bytes)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        while (activeFlag.get()) {
            val dev = findSecondaryTouchDevice()
            if (dev == null) {
                try {
                    Thread.sleep(5000L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            var currentSlot = 0
            var tracking = false
            var startX = -1
            var startY = -1
            var curX = -1
            var curY = -1
            var triggered = false
            var lastTriggerMs = 0L

            try {
                FileInputStream(dev).use { fis ->
                    while (activeFlag.get()) {
                        var off = 0
                        while (off < 24) {
                            val n = fis.read(buf, off, 24 - off)
                            if (n < 0) break
                            off += n
                        }
                        if (off < 24) break

                        val type = bb.getShort(16).toInt() and 0xFFFF
                        val code = bb.getShort(18).toInt() and 0xFFFF
                        val value = bb.getInt(20)

                        if (type == EV_ABS) {
                            when (code) {
                                CODE_MT_SLOT -> currentSlot = value
                                CODE_MT_TRACKING_ID -> if (currentSlot == 0) {
                                    if (value >= 0) {
                                        tracking = true
                                        startX = -1
                                        startY = -1
                                        curX = -1
                                        curY = -1
                                        triggered = false
                                    } else {
                                        tracking = false
                                        triggered = false
                                        startY = -1
                                    }
                                }
                                CODE_MT_POS_X -> if (currentSlot == 0 && tracking) {
                                    curX = value
                                    if (startX < 0) startX = value
                                }
                                CODE_MT_POS_Y -> if (currentSlot == 0 && tracking) {
                                    curY = value
                                    if (startY < 0) startY = value
                                    if (!triggered && startY in 0..TOP_EDGE_MAX_Y) {
                                        val dy = curY - startY
                                        val dx = if (startX >= 0 && curX >= 0) abs(curX - startX) else 0
                                        if (dy >= MIN_SWIPE_DY && dy > (dx * 1.4f)) {
                                            val now = System.currentTimeMillis()
                                            if (now - lastTriggerMs >= DEBOUNCE_MS) {
                                                lastTriggerMs = now
                                                triggered = true
                                                ShellBridgeProtocol.callAppProvider(
                                                    ShellBridgeProtocol.METHOD_OPEN_SHADE
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (type == EV_KEY && code == CODE_BTN_TOUCH && value == 0) {
                            tracking = false
                            triggered = false
                            startY = -1
                        }
                    }
                }
            } catch (_: Throwable) {
                try {
                    Thread.sleep(3000L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }
}

/**
 * Strictly allowlisted Binder executed inside a rootless uid=2000 (shell) process
 * (either Shizuku's UserService or ShellSettingsHelper launched via adb app_process).
 */
open class ShellSettingsBinder(
    private val activeFlag: AtomicBoolean = AtomicBoolean(true),
    private val onShutdownRequested: (() -> Unit)? = null
) : Binder() {

    private var cachedSettingsProvider: Any? = null
    private val touchWatcher = SecTouchSwipeWatcher(activeFlag)

    init {
        val uid = Process.myUid()
        if (uid == Process.SHELL_UID || uid == Process.ROOT_UID) {
            touchWatcher.start()
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        return when (code) {
            ShellBridgeProtocol.TX_PING -> {
                data.enforceInterface(ShellBridgeProtocol.DESCRIPTOR)
                reply?.writeNoException()
                reply?.writeInt(Process.myUid())
                true
            }
            ShellBridgeProtocol.TX_PUT_SYSTEM -> {
                data.enforceInterface(ShellBridgeProtocol.DESCRIPTOR)
                val key = data.readString().orEmpty()
                val value = data.readString().orEmpty()
                val ok = if (ShellBridgeProtocol.isAllowed(key, value)) {
                    putSystemSettingAsShell(key, value)
                } else {
                    false
                }
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
                true
            }
            ShellBridgeProtocol.TX_SHUTDOWN -> {
                data.enforceInterface(ShellBridgeProtocol.DESCRIPTOR)
                reply?.writeNoException()
                activeFlag.set(false)
                onShutdownRequested?.invoke()
                true
            }
            ShellBridgeProtocol.TX_DUMP_AUDIO -> {
                data.enforceInterface(ShellBridgeProtocol.DESCRIPTOR)
                val dumpText = dumpAudioPlayersAsShell()
                reply?.writeNoException()
                reply?.writeString(dumpText)
                true
            }
            else -> super.onTransact(code, data, reply, flags)
        }
    }

    private fun putSystemSettingAsShell(key: String, value: String): Boolean {
        if (putSystemViaSettingsProvider(key, value)) {
            return true
        }
        return putSystemViaCli(key, value)
    }

    /**
     * Sub-millisecond direct Binder call to SettingsProvider ("settings" / "PUT_system")
     * as uid=2000 (shell), so dragging the Bottom Volume slider runs smoothly at 120fps.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun putSystemViaSettingsProvider(key: String, value: String): Boolean {
        return try {
            val provider = cachedSettingsProvider ?: fetchSettingsProvider()?.also {
                cachedSettingsProvider = it
            } ?: return false

            val extras = Bundle().apply {
                putString("value", value)
            }
            val attr = AttributionSource.Builder(Process.myUid())
                .setPackageName(if (Process.myUid() == Process.SHELL_UID) "com.android.shell" else "android")
                .build()

            val callMethod = provider.javaClass.methods.firstOrNull { m ->
                m.name == "call" && m.parameterTypes.size == 5 &&
                    m.parameterTypes[0] == AttributionSource::class.java
            } ?: return false

            callMethod.invoke(provider, attr, "settings", "PUT_system", key, extras)
            true
        } catch (_: Throwable) {
            cachedSettingsProvider = null
            false
        }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun fetchSettingsProvider(): Any? {
        return try {
            val amClass = Class.forName("android.app.ActivityManager")
            val iAm = amClass.getMethod("getService").invoke(null) ?: return null
            val token = Binder()
            val getCp = iAm.javaClass.methods.firstOrNull { m ->
                m.name == "getContentProviderExternal" && m.parameterTypes.size == 4
            } ?: return null
            val holder = getCp.invoke(iAm, "settings", 0, token, "*cmd*") ?: return null
            holder.javaClass.getField("provider").get(holder)
        } catch (_: Throwable) {
            null
        }
    }

    private fun putSystemViaCli(key: String, value: String): Boolean {
        return try {
            val proc = ProcessBuilder("/system/bin/settings", "put", "system", key, value)
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(3, TimeUnit.SECONDS)
            finished && proc.exitValue() == 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun dumpAudioPlayersAsShell(): String {
        return try {
            val proc = ProcessBuilder("/system/bin/dumpsys", "audio")
                .redirectErrorStream(true)
                .start()
            val sb = StringBuilder()
            var inPlayers = false
            proc.inputStream.bufferedReader().use { br ->
                var line: String?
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
                        break
                    } else if (inPlayers && t.contains("AudioPlaybackConfiguration")) {
                        sb.append(t).append('\n')
                    }
                }
            }
            proc.destroy()
            sb.toString()
        } catch (_: Throwable) {
            ""
        }
    }
}

/**
 * Shizuku rootless UserService (runs as uid=2000 via Shizuku Wireless Debugging — zero root, zero PC).
 */
class ShizukuSettingsUserService : ShellSettingsBinder()

/**
 * Standalone rootless ADB shell helper (`uid=2000`, NO root, NO Shizuku app required).
 */
object ShellSettingsHelper {
    private val running = AtomicBoolean(true)

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) {
            @Suppress("DEPRECATION")
            Looper.prepareMainLooper()
        }
        val binder = ShellSettingsBinder(
            activeFlag = running,
            onShutdownRequested = {
                running.set(false)
                Thread {
                    try {
                        Thread.sleep(100L)
                    } catch (_: Throwable) {
                    }
                    System.exit(0)
                }.start()
            }
        )

        val deliverThread = Thread({
            var lastAppBinder: IBinder? = null
            while (running.get()) {
                try {
                    val alive = lastAppBinder?.isBinderAlive == true
                    if (!alive) {
                        val extras = Bundle().apply {
                            putBinder(ShellBridgeProtocol.EXTRA_BINDER, binder)
                        }
                        val (res, providerBinder) = ShellBridgeProtocol.callAppProvider(
                            ShellBridgeProtocol.METHOD_REGISTER_BINDER,
                            extras
                        )
                        if (res?.getBoolean("ok", false) == true && providerBinder != null) {
                            lastAppBinder = providerBinder
                            try {
                                providerBinder.linkToDeath({ lastAppBinder = null }, 0)
                            } catch (_: Throwable) {
                                lastAppBinder = null
                            }
                        }
                    }
                } catch (_: Throwable) {
                    lastAppBinder = null
                }
                try {
                    Thread.sleep(2500L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "RPDuoShellHelperWatchdog")
        deliverThread.isDaemon = false
        deliverThread.start()

        Looper.loop()
    }
}

/**
 * Receives the rootless uid=2000 Binder and hardware top-edge swipe triggers from ShellSettingsHelper.
 * Strictly rejects every caller except uid=2000 (shell) or uid=0 (root).
 */
class ShellBinderProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val callerUid = Binder.getCallingUid()
        if (callerUid != Process.SHELL_UID && callerUid != Process.ROOT_UID) {
            throw SecurityException("Only uid=2000 (shell) may call this provider")
        }
        val res = Bundle()
        when (method) {
            ShellBridgeProtocol.METHOD_REGISTER_BINDER -> {
                val binder = extras?.getBinder(ShellBridgeProtocol.EXTRA_BINDER)
                if (binder != null && binder.isBinderAlive) {
                    ShellBridgeClient.setAdbHelperBinder(context, binder)
                    res.putBoolean("ok", true)
                }
            }
            ShellBridgeProtocol.METHOD_OPEN_SHADE -> {
                val ctx = context
                if (ctx != null) {
                    ctx.sendBroadcast(
                        Intent(SystemControls.ACTION_OPEN_SHADE).setPackage(ctx.packageName)
                    )
                    res.putBoolean("ok", true)
                }
            }
        }
        return res
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, sa: Array<out String>?, so: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, sa: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, sa: Array<out String>?): Int = 0
}

/**
 * Client facade inside com.rpduo.secstatusbar that transparently routes writes to whichever
 * rootless uid=2000 bridge is connected (Shizuku UserService OR standalone ADB ShellSettingsHelper).
 */
object ShellBridgeClient {
    const val SHIZUKU_PERMISSION_REQ_CODE = 4201

    @Volatile
    private var adbHelperBinder: IBinder? = null

    @Volatile
    private var shizukuServiceBinder: IBinder? = null

    @Volatile
    private var appContext: Context? = null

    private val shizukuInitialized = AtomicBoolean(false)
    private var shizukuBinding = false

    private val shizukuConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            shizukuBinding = false
            if (service != null && service.isBinderAlive) {
                shizukuServiceBinder = service
                try {
                    service.linkToDeath({
                        if (shizukuServiceBinder === service) {
                            shizukuServiceBinder = null
                            notifyBridgeChanged()
                        }
                    }, 0)
                } catch (_: Throwable) {
                }
                notifyBridgeChanged()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shizukuBinding = false
            shizukuServiceBinder = null
            notifyBridgeChanged()
        }
    }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        maybeBindShizukuUserService()
        notifyBridgeChanged()
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        shizukuBinding = false
        shizukuServiceBinder = null
        notifyBridgeChanged()
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { reqCode, grantResult ->
        if (reqCode == SHIZUKU_PERMISSION_REQ_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
            maybeBindShizukuUserService()
            notifyBridgeChanged()
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        if (shizukuInitialized.compareAndSet(false, true)) {
            try {
                Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
                Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
                Shizuku.addRequestPermissionResultListener(shizukuPermListener)
            } catch (_: Throwable) {
            }
        }
        maybeBindShizukuUserService()
    }

    fun setAdbHelperBinder(context: Context?, newBinder: IBinder) {
        if (context != null) appContext = context.applicationContext
        val old = adbHelperBinder
        if (old != null && old !== newBinder && old.isBinderAlive) {
            try {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(ShellBridgeProtocol.DESCRIPTOR)
                    old.transact(ShellBridgeProtocol.TX_SHUTDOWN, data, reply, IBinder.FLAG_ONEWAY)
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            } catch (_: Throwable) {
            }
        }
        adbHelperBinder = newBinder
        try {
            newBinder.linkToDeath({
                if (adbHelperBinder === newBinder) {
                    adbHelperBinder = null
                    notifyBridgeChanged()
                }
            }, 0)
        } catch (_: Throwable) {
        }
        notifyBridgeChanged()
    }

    fun isShizukuAvailable(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun hasShizukuPermission(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun requestShizukuPermission(): Boolean {
        return try {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()) return false
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                maybeBindShizukuUserService()
                true
            } else {
                Shizuku.requestPermission(SHIZUKU_PERMISSION_REQ_CODE)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun maybeBindShizukuUserService() {
        val ctx = appContext ?: return
        if (shizukuServiceBinder?.isBinderAlive == true || shizukuBinding) return
        if (!hasShizukuPermission()) return
        try {
            shizukuBinding = true
            val args = Shizuku.UserServiceArgs(
                ComponentName(ctx.packageName, ShizukuSettingsUserService::class.java.name)
            )
                .daemon(false)
                .processNameSuffix("shizuku_settings")
                .debuggable(false)
                .version(2)
            Shizuku.bindUserService(args, shizukuConn)
        } catch (_: Throwable) {
            shizukuBinding = false
        }
    }

    private fun activeBinder(): IBinder? {
        val shiz = shizukuServiceBinder
        if (shiz != null && shiz.isBinderAlive) return shiz
        val adb = adbHelperBinder
        if (adb != null && adb.isBinderAlive) return adb
        return null
    }

    fun isConnected(): Boolean = activeBinder() != null

    fun statusLabel(): String {
        val shiz = shizukuServiceBinder
        if (shiz != null && shiz.isBinderAlive) return "CONNECTED (Shizuku + Touch)"
        val adb = adbHelperBinder
        if (adb != null && adb.isBinderAlive) return "CONNECTED (ADB Shell + Touch)"
        if (isShizukuAvailable()) return "Shizuku running (tap Connect)"
        return "Not connected (Settings fallback)"
    }

    fun putSystemSetting(key: String, value: String): Boolean {
        if (!ShellBridgeProtocol.isAllowed(key, value)) return false
        val binder = activeBinder() ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ShellBridgeProtocol.DESCRIPTOR)
            data.writeString(key)
            data.writeString(value)
            binder.transact(ShellBridgeProtocol.TX_PUT_SYSTEM, data, reply, 0)
            reply.readException()
            reply.readInt() == 1
        } catch (_: Throwable) {
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun dumpAudioPlayers(): String? {
        val binder = activeBinder() ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ShellBridgeProtocol.DESCRIPTOR)
            binder.transact(ShellBridgeProtocol.TX_DUMP_AUDIO, data, reply, 0)
            reply.readException()
            reply.readString()?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun notifyBridgeChanged() {
        val ctx = appContext ?: return
        try {
            ctx.sendBroadcast(
                Intent(ShellBridgeProtocol.ACTION_BRIDGE_CHANGED).setPackage(ctx.packageName)
            )
        } catch (_: Throwable) {
        }
    }
}
