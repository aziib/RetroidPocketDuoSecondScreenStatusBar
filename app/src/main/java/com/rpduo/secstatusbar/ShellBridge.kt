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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared 100% rootless uid=2000 (shell) Binder protocol for Retroid Pocket Duo OEM Settings.System keys.
 *
 * Android 16's SettingsProvider blocks third-party apps (even with WRITE_SETTINGS + WRITE_SECURE_SETTINGS)
 * from mutating non-public Settings.System keys via enforceRestrictedSystemSettingsMutationForCallingPackage().
 * Calling SettingsProvider as uid=2000 (shell) — via either Shizuku (Wireless Debugging, zero root/PC)
 * or our standalone ADB shell helper (app_process as uid=2000, zero root) — is officially allowed by AOSP.
 */
object ShellBridgeProtocol {
    const val DESCRIPTOR = "com.rpduo.secstatusbar.IShellSettings"
    const val AUTHORITY = "com.rpduo.secstatusbar.shellbridge"
    const val METHOD_REGISTER_BINDER = "register_binder"
    const val EXTRA_BINDER = "binder"
    const val ACTION_BRIDGE_CHANGED = "com.rpduo.secstatusbar.ACTION_BRIDGE_CHANGED"

    const val TX_PING = IBinder.FIRST_CALL_TRANSACTION
    const val TX_PUT_SYSTEM = IBinder.FIRST_CALL_TRANSACTION + 1
    const val TX_SHUTDOWN = IBinder.FIRST_CALL_TRANSACTION + 2

    val ALLOWED_SYSTEM_KEYS = setOf(
        "secondary_screen_volume_level",
        "secondary_screen_volume_level_for_headphones",
        "fan_mode",
        "performance_mode",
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
}

/**
 * Strictly allowlisted Binder executed inside a rootless uid=2000 (shell) process
 * (either Shizuku's UserService or ShellSettingsHelper launched via adb app_process).
 */
open class ShellSettingsBinder(
    private val onShutdownRequested: (() -> Unit)? = null
) : Binder() {

    private var cachedSettingsProvider: Any? = null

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
                onShutdownRequested?.invoke()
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
}

/**
 * Shizuku rootless UserService (runs as uid=2000 via Shizuku Wireless Debugging — zero root, zero PC).
 */
class ShizukuSettingsUserService : ShellSettingsBinder()

/**
 * Standalone rootless ADB shell helper (`uid=2000`, NO root, NO Shizuku app required).
 * Launch once via:
 *   adb shell 'APK=$(pm path com.rpduo.secstatusbar | head -n1 | cut -d: -f2); nohup app_process -Djava.class.path="$APK" /system/bin com.rpduo.secstatusbar.ShellSettingsHelper >/dev/null 2>&1 &'
 */
object ShellSettingsHelper {
    private val running = AtomicBoolean(true)

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) {
            @Suppress("DEPRECATION")
            Looper.prepareMainLooper()
        }
        val binder = ShellSettingsBinder(onShutdownRequested = {
            running.set(false)
            Thread {
                try {
                    Thread.sleep(100L)
                } catch (_: Throwable) {
                }
                System.exit(0)
            }.start()
        })

        // Keep delivering the Binder to com.rpduo.secstatusbar whenever the app starts or restarts.
        val deliverThread = Thread({
            var lastAppBinder: IBinder? = null
            while (running.get()) {
                try {
                    val alive = lastAppBinder?.isBinderAlive == true
                    if (!alive) {
                        val delivered = deliverBinderToApp(binder)
                        if (delivered != null) {
                            lastAppBinder = delivered
                            try {
                                delivered.linkToDeath({ lastAppBinder = null }, 0)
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

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun deliverBinderToApp(helperBinder: IBinder): IBinder? {
        return try {
            val amClass = Class.forName("android.app.ActivityManager")
            val iAm = amClass.getMethod("getService").invoke(null) ?: return null
            val token = Binder()
            val getCp = iAm.javaClass.methods.firstOrNull { m ->
                m.name == "getContentProviderExternal" && m.parameterTypes.size == 4
            } ?: return null
            val holder = getCp.invoke(iAm, ShellBridgeProtocol.AUTHORITY, 0, token, "*rpduo*")
                ?: return null
            val provider = holder.javaClass.getField("provider").get(holder) ?: return null

            val extras = Bundle().apply {
                putBinder(ShellBridgeProtocol.EXTRA_BINDER, helperBinder)
            }
            val attr = AttributionSource.Builder(Process.myUid())
                .setPackageName(if (Process.myUid() == Process.SHELL_UID) "com.android.shell" else "android")
                .build()
            val callMethod = provider.javaClass.methods.firstOrNull { m ->
                m.name == "call" && m.parameterTypes.size == 5 &&
                    m.parameterTypes[0] == AttributionSource::class.java
            } ?: return null

            val res = callMethod.invoke(
                provider,
                attr,
                ShellBridgeProtocol.AUTHORITY,
                ShellBridgeProtocol.METHOD_REGISTER_BINDER,
                null,
                extras
            ) as? Bundle

            val asBinderMethod = provider.javaClass.methods.firstOrNull { it.name == "asBinder" }
            val providerBinder = asBinderMethod?.invoke(provider) as? IBinder
            if (res?.getBoolean("ok", false) == true) providerBinder else null
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * Receives the rootless uid=2000 Binder from ShellSettingsHelper.
 * Strictly rejects every caller except uid=2000 (shell) or uid=0 (root).
 */
class ShellBinderProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val callerUid = Binder.getCallingUid()
        if (callerUid != Process.SHELL_UID && callerUid != Process.ROOT_UID) {
            throw SecurityException("Only uid=2000 (shell) may register the settings helper binder")
        }
        val res = Bundle()
        if (method == ShellBridgeProtocol.METHOD_REGISTER_BINDER) {
            val binder = extras?.getBinder(ShellBridgeProtocol.EXTRA_BINDER)
            if (binder != null && binder.isBinderAlive) {
                ShellBridgeClient.setAdbHelperBinder(context, binder)
                res.putBoolean("ok", true)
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
            // Gracefully shut down superseded duplicate helper process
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
                .version(1)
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
        if (shiz != null && shiz.isBinderAlive) return "CONNECTED (Shizuku uid=2000)"
        val adb = adbHelperBinder
        if (adb != null && adb.isBinderAlive) return "CONNECTED (ADB Shell uid=2000)"
        if (isShizukuAvailable()) return "Shizuku running (tap Grant Shizuku)"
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
