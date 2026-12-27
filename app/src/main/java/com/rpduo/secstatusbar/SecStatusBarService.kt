package com.rpduo.secstatusbar

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 100% Rootless Native Android 16 Material You Status Bar & 4:3 Split Quick Settings + Notifications Shade
 * for the Retroid Pocket Duo secondary display (Display 2: 1280x960 @ 320dpi = 640dp x 480dp).
 *
 * Strictly confined to Display 2 — never creates windows on Display 0 or tampers with Display 0 notifications.
 */
class SecStatusBarService : Service(), SecNotificationListener.Listener {

    companion object {
        private const val CHANNEL_ID = "rpduo_sec_statusbar_min"
        private const val OLD_CHANNEL_ID = "rpduo_sec_statusbar"
        private const val NOTIF_ID = 1002
        private const val TARGET_DISPLAY_ID = SystemControls.TARGET_DISPLAY_ID
        private const val BAR_HEIGHT_DP = 24f // 48px @ 320dpi — slim top-bezel swipe-down strip
        private const val PREFS_NOTIF = "rpduo_notif_prefs"
        private const val KEY_MUTED_PACKAGES = "muted_packages"
        const val EXTRA_OPEN_SHADE = "open_shade"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var activeOverlayType: Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("EEE, MMM d", Locale.getDefault())

    private var secContext: Context? = null
    private var secWm: WindowManager? = null
    private var overlayWindowType: Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    private var secDisplayWidth = 1280
    private var secDisplayHeight = 960
    private var panelHeightPx = 880
    private lateinit var palette: ThemePalette

    private val accessibilityConnListener: (Boolean) -> Unit = { _ ->
        mainHandler.post {
            if (isRunning) {
                reattachToSecondaryDisplay()
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            if (displayId == TARGET_DISPLAY_ID) {
                mainHandler.post { reattachToSecondaryDisplay() }
            }
        }

        override fun onDisplayRemoved(displayId: Int) {}

        override fun onDisplayChanged(displayId: Int) {
            if (displayId == TARGET_DISPLAY_ID) {
                mainHandler.post { syncSecondaryDisplayBounds() }
            }
        }
    }

    // Top status bar views (outer strip catches top-edge swipes; inner visual bar auto-hides when closed)
    private var barView: FrameLayout? = null
    private var barVisualContent: FrameLayout? = null
    private var barParams: WindowManager.LayoutParams? = null
    private var barClockText: TextView? = null
    private var barNotifIconsRow: LinearLayout? = null
    private var barWifiIcon: ImageView? = null
    private var barBtIcon: ImageView? = null
    private var barBatteryIcon: ImageView? = null
    private var barBatteryText: TextView? = null
    private var barAutoHideRunnable: Runnable? = null

    // Full-screen shade views
    private var shadeRoot: FrameLayout? = null
    private var scrimView: View? = null
    private var shadePanel: LinearLayout? = null
    private var shadeParams: WindowManager.LayoutParams? = null
    private var shadeClockText: TextView? = null
    private var shadeDateText: TextView? = null
    private var shadeHeaderBatteryText: TextView? = null
    private var shadeHeaderBatteryIcon: ImageView? = null

    // In-shade mini popup overlay (Wi-Fi panel, Bluetooth panel, Screenshot selector, Hidden viewer)
    private var miniPopupOverlay: FrameLayout? = null

    // Quick Settings + Media Player + Brightness & Volume Sliders
    private var qsCardContainer: LinearLayout? = null
    private var qsCarousel: PagedQsCarousel? = null
    private var mediaPlayerCard: NativeMediaPlayerCard? = null
    private var topBrightnessSlider: PillBrightnessSlider? = null
    private var bottomBrightnessSlider: PillBrightnessSlider? = null
    private var topVolumeSlider: PillBrightnessSlider? = null
    private var bottomVolumeSlider: PillBrightnessSlider? = null
    private var perAppVolumeSection: LinearLayout? = null
    private var perAppTitleView: TextView? = null
    private var perAppCountBadge: TextView? = null
    private var perAppListContainer: LinearLayout? = null
    private val perAppSliders = LinkedHashMap<String, PillBrightnessSlider>()
    private val tilesById = LinkedHashMap<String, CircledQsTileView>()

    // Notifications column
    private var notifCountBadge: TextView? = null
    private var hiddenNotifBtn: TextView? = null
    private var clearAllBtn: TextView? = null
    private var notifListContainer: LinearLayout? = null

    // Display 2 local-only notification state (NEVER alters Display 0)
    private val minimizedNotifKeys = LinkedHashSet<String>()
    private val hiddenNotifKeys = LinkedHashSet<String>()
    private val mutedPackages = LinkedHashSet<String>()

    // Animation & drag state
    private var shadeOpen = false
    private var shadeTouchable = false
    private var isDraggingTopBar = false
    private var currentAnimator: ValueAnimator? = null
    private var currentShadeFraction = 0f // 0f = closed, 1f = fully open

    // Cached device states
    private var stateWifi = true
    private var stateBt = false
    private var stateRefresh120 = true
    private var stateFanMode = 4
    private var statePerfMode = 0
    private var stateTriggerMode = 0 // 0 = Analog, 1 = Digital, 2 = Both
    private var stateAutoRotate = true
    private var stateDnd = false
    private var stateSoundOn = true
    private var stateKeepAwake = false
    private var stateNightLight = false
    private var stateBatterySaver = false
    private var stateAirplane = false
    private var stateFocusLock = false
    private var lastSentBottomVolLevel = -1
    private var lastBottomVolWarnMs = 0L

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateBarMetrics()
            mainHandler.postDelayed(this, 10_000L)
        }
    }

    // Live polling while the shade is open so per-app volume sliders appear/disappear dynamically
    // the moment an app starts or stops making sound (zero CPU when shade is closed).
    private val perAppPollRunnable = object : Runnable {
        override fun run() {
            if (!shadeOpen) return
            syncPerAppAudioAsync()
            mainHandler.postDelayed(this, 1500L)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateBarMetrics()
        }
    }

    private val configReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_CONFIGURATION_CHANGED) {
                mainHandler.post { refreshThemePalette() }
            }
        }
    }

    private val shadeTriggerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == SystemControls.ACTION_OPEN_SHADE) {
                mainHandler.post {
                    // Do not interrupt an active 1:1 finger drag on barView
                    if (!shadeOpen && !isDraggingTopBar) {
                        syncHardwareStatesAsync()
                        animateShadeTo(open = true, velocityY = 0f)
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (barView == null) {
            attachToSecondaryDisplay()
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_SHADE, false) == true) {
            mainHandler.postDelayed({
                if (!shadeOpen) {
                    syncHardwareStatesAsync()
                    animateShadeTo(open = true, velocityY = 0f)
                }
            }, 120L)
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ShellBridgeClient.init(this)
        loadMutedPackages()
        startForeground(NOTIF_ID, buildForegroundNotification())
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        registerReceiver(configReceiver, IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED))

        val triggerFilter = IntentFilter(SystemControls.ACTION_OPEN_SHADE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(shadeTriggerReceiver, triggerFilter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(shadeTriggerReceiver, triggerFilter)
        }

        SecNotificationListener.addListener(this)
        SecScreenshotService.addConnectionListener(accessibilityConnListener)
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, mainHandler)
        attachToSecondaryDisplay()
        mainHandler.post(tickRunnable)
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.removeCallbacks(perAppPollRunnable)
        cancelBarAutoHide()
        currentAnimator?.cancel()
        PerAppAudioMixer.releaseAll()
        SecNotificationListener.removeListener(this)
        SecScreenshotService.removeConnectionListener(accessibilityConnListener)
        try { getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) } catch (_: Throwable) {}
        try { unregisterReceiver(batteryReceiver) } catch (_: Throwable) {}
        try { unregisterReceiver(configReceiver) } catch (_: Throwable) {}
        try { unregisterReceiver(shadeTriggerReceiver) } catch (_: Throwable) {}
        detachViews()
        bgExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun loadMutedPackages() {
        val prefs = getSharedPreferences(PREFS_NOTIF, Context.MODE_PRIVATE)
        val saved = prefs.getStringSet(KEY_MUTED_PACKAGES, emptySet()).orEmpty()
        mutedPackages.clear()
        mutedPackages.addAll(saved)
    }

    private fun saveMutedPackages() {
        val prefs = getSharedPreferences(PREFS_NOTIF, Context.MODE_PRIVATE)
        prefs.edit().putStringSet(KEY_MUTED_PACKAGES, HashSet(mutedPackages)).apply()
    }

    private fun buildForegroundNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        try {
            nm.deleteNotificationChannel(OLD_CHANNEL_ID)
        } catch (_: Throwable) {
        }
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Secondary Display Status Bar",
                    NotificationManager.IMPORTANCE_MIN
                ).apply {
                    setShowBadge(false)
                }
            )
        }
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pi = PendingIntent.getActivity(
            this,
            1002,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("RP Duo Secondary Status Bar")
            .setContentText("Active on Display 2 • Tap to configure")
            .setSmallIcon(R.drawable.ic_notifications)
            .setContentIntent(pi)
            .setShowWhen(false)
            .setOngoing(true)
            .build()
    }

    private fun findSecondaryDisplay(): Display? {
        val dm = getSystemService(DisplayManager::class.java)
        dm.getDisplay(TARGET_DISPLAY_ID)?.let { return it }
        return dm.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }
    }

    private fun reattachToSecondaryDisplay() {
        val wasOpen = shadeOpen
        currentAnimator?.cancel()
        shadeOpen = false
        shadeTouchable = false
        currentShadeFraction = 0f
        detachViews()
        attachToSecondaryDisplay()
        if (wasOpen) {
            animateShadeTo(open = true, velocityY = 0f)
        }
    }

    private fun syncSecondaryDisplayBounds() {
        val display2 = findSecondaryDisplay() ?: return
        val realSize = android.graphics.Point()
        @Suppress("DEPRECATION")
        display2.getRealSize(realSize)
        val newW = (realSize.x.takeIf { it > 0 } ?: display2.mode.physicalWidth).coerceAtLeast(640)
        val newH = (realSize.y.takeIf { it > 0 } ?: display2.mode.physicalHeight).coerceAtLeast(480)
        if (newW == secDisplayWidth && newH == secDisplayHeight) return
        secDisplayWidth = newW
        secDisplayHeight = newH
        panelHeightPx = (secDisplayHeight * 0.94f).roundToInt()
        val wm = secWm ?: return
        barParams?.let { bp ->
            bp.width = secDisplayWidth
            barView?.let { bv -> try { wm.updateViewLayout(bv, bp) } catch (_: Throwable) {} }
        }
        shadeParams?.let { sp ->
            sp.width = secDisplayWidth
            sp.height = secDisplayHeight
            shadeRoot?.let { sr -> try { wm.updateViewLayout(sr, sp) } catch (_: Throwable) {} }
        }
    }

    private fun attachToSecondaryDisplay() {
        val display2 = findSecondaryDisplay() ?: return
        val realSize = android.graphics.Point()
        @Suppress("DEPRECATION")
        display2.getRealSize(realSize)
        val mode = display2.mode
        secDisplayWidth = (realSize.x.takeIf { it > 0 } ?: mode.physicalWidth).coerceAtLeast(640)
        secDisplayHeight = (realSize.y.takeIf { it > 0 } ?: mode.physicalHeight).coerceAtLeast(480)
        panelHeightPx = (secDisplayHeight * 0.94f).roundToInt()

        // Prefer TYPE_ACCESSIBILITY_OVERLAY when SecScreenshotService is connected:
        // sits above TYPE_APPLICATION_OVERLAY, TYPE_PRESENTATION, and fullscreen/dual-screen games,
        // and is immune to HIDE_NON_SYSTEM_OVERLAY_WINDOWS!
        val a11yCtx = SecScreenshotService.createDisplay2OverlayContext(display2)
        if (a11yCtx != null) {
            try {
                val wm = a11yCtx.getSystemService(WindowManager::class.java)
                overlayWindowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                activeOverlayType = overlayWindowType
                secContext = a11yCtx
                secWm = wm
                palette = ThemePalette.resolve(a11yCtx)
                buildAndAddBar(a11yCtx, wm)
                buildAndAddShade(a11yCtx, wm)
                finishAttach()
                return
            } catch (_: Throwable) {
                detachViews()
            }
        }

        if (!Settings.canDrawOverlays(this)) return
        val ctx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            createWindowContext(display2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            createDisplayContext(display2)
        }
        val wm = ctx.getSystemService(WindowManager::class.java)
        overlayWindowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        activeOverlayType = overlayWindowType
        secContext = ctx
        secWm = wm
        palette = ThemePalette.resolve(ctx)

        buildAndAddBar(ctx, wm)
        buildAndAddShade(ctx, wm)
        finishAttach()
    }

    private fun finishAttach() {
        updateBarMetrics()
        syncHardwareStatesAsync()
        onNotificationsChanged(SecNotificationListener.latestItems)
        onMediaChanged(SecNotificationListener.latestMedia)
        try {
            sendBroadcast(Intent(ShellBridgeProtocol.ACTION_BRIDGE_CHANGED).setPackage(packageName))
        } catch (_: Throwable) {
        }
    }

    private fun refreshThemePalette() {
        val ctx = secContext ?: return
        palette = ThemePalette.resolve(ctx)
        scrimView?.setBackgroundColor(palette.scrimColor)
        (shadePanel?.background as? GradientDrawable)?.setColor(palette.shadeSurface)
        (qsCardContainer?.background as? GradientDrawable)?.apply {
            setColor(palette.cardSurface)
            setStroke(ShadeUi.dp(ctx, 0.75f), palette.outlineSubtle)
        }
        shadeClockText?.setTextColor(palette.textPrimary)
        shadeDateText?.setTextColor(palette.textSecondary)
        shadeHeaderBatteryText?.setTextColor(palette.textPrimary)
        qsCarousel?.applyPalette(palette)
        mediaPlayerCard?.applyPalette(palette)
        bottomBrightnessSlider?.applyPalette(palette)
        topBrightnessSlider?.applyPalette(palette)
        topVolumeSlider?.applyPalette(palette)
        bottomVolumeSlider?.applyPalette(palette)
        perAppTitleView?.setTextColor(palette.textPrimary)
        perAppCountBadge?.setTextColor(palette.tileActiveIcon)
        (perAppCountBadge?.background as? GradientDrawable)?.setColor(palette.tileActiveBg)
        perAppSliders.values.forEach { it.applyPalette(palette) }
        onNotificationsChanged(SecNotificationListener.latestItems)
    }

    private fun baseOverlayParams(
        height: Int,
        focusable: Boolean,
        touchable: Boolean = true,
        blurBehind: Boolean = false
    ): WindowManager.LayoutParams {
        var flags = (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (!touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (blurBehind && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }
        // IMPORTANT Android 16 (SDK 36) Retroid Pocket Duo invariant:
        // Never set FLAG_LAYOUT_NO_LIMITS on Display 2, and set fitInsetsTypes = 0
        // so NavigationBar2 does not shrink full-height overlays from 960px to 912px.
        return WindowManager.LayoutParams(
            secDisplayWidth,
            height,
            overlayWindowType,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (blurBehind && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = 32
            }
        }
    }

    private fun setShadeWindowActive(active: Boolean) {
        if (shadeTouchable == active) return
        val root = shadeRoot ?: return
        val params = shadeParams ?: return
        val wm = secWm ?: return
        shadeTouchable = active
        if (active) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                params.blurBehindRadius = 32
            }
        } else {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                params.blurBehindRadius = 0
            }
        }
        try {
            wm.updateViewLayout(root, params)
        } catch (_: Throwable) {
        }
    }

    private fun launchActivityOnDisplay(intent: Intent, displayId: Int = TARGET_DISPLAY_ID) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            val opts = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
            startActivity(intent, opts.toBundle())
        } catch (_: Throwable) {
            try {
                startActivity(intent)
            } catch (_: Throwable) {
            }
        }
    }

    private fun showToast(msg: String) {
        mainHandler.post {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Drives Display 2's DisplayPowerController directly via WindowManager.LayoutParams.screenBrightness
     * on our persistent Display 2 overlay windows — 100% rootless and smooth at 120fps.
     */
    private fun applyDisplay2WindowBrightness(normalized: Float) {
        val wm = secWm ?: return
        val clamped = normalized.coerceIn(0.01f, 1.0f)
        barParams?.let { bp ->
            bp.screenBrightness = clamped
            barView?.let { bv ->
                try {
                    wm.updateViewLayout(bv, bp)
                } catch (_: Throwable) {
                }
            }
        }
        shadeParams?.let { sp ->
            sp.screenBrightness = clamped
            shadeRoot?.let { sr ->
                try {
                    wm.updateViewLayout(sr, sp)
                } catch (_: Throwable) {
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildAndAddBar(ctx: Context, wm: WindowManager) {
        val barHeightPx = ShadeUi.dp(ctx, BAR_HEIGHT_DP)
        val container = FrameLayout(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        // Inner visual horizontal status bar — auto-disappears (alpha = 0f) when closed
        // and only appears while touching / pulling down to open the notification bar
        val visual = FrameLayout(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(165, 0, 0, 0), Color.argb(75, 0, 0, 0))
            )
            alpha = 0f
        }
        barVisualContent = visual

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = ShadeUi.dp(ctx, 14f)
            setPadding(padH, 0, padH, 0)
        }

        barClockText = TextView(ctx).apply {
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        row.addView(barClockText)

        barNotifIconsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = ShadeUi.dp(ctx, 8f)
            }
        }
        row.addView(barNotifIconsRow)

        row.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        val iconSz = ShadeUi.dp(ctx, 13.5f)
        val iconGap = ShadeUi.dp(ctx, 6f)

        barBtIcon = ImageView(ctx).apply {
            setImageDrawable(ctx.getDrawable(R.drawable.ic_bluetooth)?.mutate()?.apply { setTint(Color.WHITE) })
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(iconSz, iconSz).apply { marginEnd = iconGap }
        }
        row.addView(barBtIcon)

        barWifiIcon = ImageView(ctx).apply {
            setImageDrawable(ctx.getDrawable(R.drawable.ic_wifi)?.mutate()?.apply { setTint(Color.WHITE) })
            layoutParams = LinearLayout.LayoutParams(iconSz, iconSz).apply { marginEnd = iconGap }
        }
        row.addView(barWifiIcon)

        barBatteryIcon = ImageView(ctx).apply {
            setImageDrawable(ctx.getDrawable(R.drawable.ic_battery)?.mutate()?.apply { setTint(Color.WHITE) })
            layoutParams = LinearLayout.LayoutParams(iconSz, iconSz).apply { marginEnd = ShadeUi.dp(ctx, 3f) }
        }
        row.addView(barBatteryIcon)

        barBatteryText = TextView(ctx).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        row.addView(barBatteryText)

        visual.addView(
            row,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val pill = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(Color.argb(120, 255, 255, 255))
                cornerRadius = ShadeUi.dpF(ctx, 2f)
            }
        }
        visual.addView(
            pill,
            FrameLayout.LayoutParams(
                ShadeUi.dp(ctx, 32f),
                ShadeUi.dp(ctx, 2.5f),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = ShadeUi.dp(ctx, 1.5f)
            }
        )

        container.addView(
            visual,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // Smooth 1:1 velocity-tracked pull-down gesture on Display 2 top edge.
        // Deliberately requires a downward swipe (never opens on accidental taps or horizontal drags).
        var downX = 0f
        var downY = 0f
        var dragging = false
        var pullEngaged = false
        var rejectedGesture = false
        var vt: VelocityTracker? = null
        val engageSlopPx = ShadeUi.dpF(ctx, 12f)
        val openDistPx = ShadeUi.dpF(ctx, 60f)
        val flingMinDistPx = ShadeUi.dpF(ctx, 28f)
        val cancelMinDistPx = ShadeUi.dpF(ctx, 22f)

        container.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    currentAnimator?.cancel()
                    cancelBarAutoHide()
                    downX = ev.rawX
                    downY = ev.rawY
                    dragging = true
                    pullEngaged = false
                    rejectedGesture = false
                    isDraggingTopBar = true
                    vt?.recycle()
                    vt = VelocityTracker.obtain()
                    vt?.addMovement(ev)
                    syncHardwareStatesAsync()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(ev)
                    if (dragging && !rejectedGesture) {
                        val dx = abs(ev.rawX - downX)
                        val dy = (ev.rawY - downY).coerceAtLeast(0f)
                        if (!pullEngaged) {
                            if (dx > engageSlopPx && dx > dy) {
                                // Horizontal gesture near top edge — ignore so it doesn't open accidentally
                                rejectedGesture = true
                                hideTopBarNow()
                            } else if (dy >= engageSlopPx && dy > dx * 1.3f) {
                                pullEngaged = true
                                showTopBarBriefly(autoHideAfterMs = null)
                                beginInteractiveDragIfNeeded()
                                val frac = ((dy - engageSlopPx) / (panelHeightPx * 0.72f)).coerceIn(0f, 1f)
                                applyShadeFraction(frac)
                            }
                        } else {
                            val frac = ((dy - engageSlopPx) / (panelHeightPx * 0.72f)).coerceIn(0f, 1f)
                            applyShadeFraction(frac)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.addMovement(ev)
                    vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle()
                    vt = null
                    val dx = abs(ev.rawX - downX)
                    val dy = ev.rawY - downY
                    val wasEngaged = pullEngaged
                    val wasRejected = rejectedGesture
                    dragging = false
                    pullEngaged = false
                    rejectedGesture = false
                    isDraggingTopBar = false

                    // Never open on an accidental tap or horizontal brush.
                    val isDeliberateSwipe = !wasRejected && dy > dx * 1.3f
                    val pilferedDownSwipe = ev.actionMasked == MotionEvent.ACTION_CANCEL &&
                        isDeliberateSwipe && dy >= cancelMinDistPx && vy > 250f
                    val completedPull = ev.actionMasked == MotionEvent.ACTION_UP &&
                        wasEngaged && isDeliberateSwipe && vy > -350f &&
                        (dy >= openDistPx || (dy >= flingMinDistPx && vy > 650f))
                    val shouldOpen = completedPull || pilferedDownSwipe

                    if (shouldOpen) {
                        container.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        hideTopBarNow()
                        animateShadeTo(open = true, velocityY = vy)
                    } else {
                        if (wasEngaged || shadeRoot?.visibility == View.VISIBLE) {
                            animateShadeTo(open = false, velocityY = vy)
                        }
                        hideTopBarNow()
                    }
                    true
                }
                else -> false
            }
        }

        val params = baseOverlayParams(barHeightPx, focusable = false, touchable = true, blurBehind = false)
        barView = container
        barParams = params
        wm.addView(container, params)
    }

    private fun cancelBarAutoHide() {
        barAutoHideRunnable?.let { mainHandler.removeCallbacks(it) }
        barAutoHideRunnable = null
    }

    private fun showTopBarBriefly(autoHideAfterMs: Long?) {
        cancelBarAutoHide()
        val visual = barVisualContent ?: return
        visual.animate().cancel()
        visual.animate()
            .alpha(1f)
            .setDuration(110L)
            .setInterpolator(ShadeUi.standardDecelerate)
            .start()
        if (autoHideAfterMs != null) {
            val r = Runnable { hideTopBarNow() }
            barAutoHideRunnable = r
            mainHandler.postDelayed(r, autoHideAfterMs)
        }
    }

    private fun hideTopBarNow() {
        cancelBarAutoHide()
        val visual = barVisualContent ?: return
        visual.animate().cancel()
        visual.animate()
            .alpha(0f)
            .setDuration(180L)
            .setInterpolator(ShadeUi.standardDecelerate)
            .start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildAndAddShade(ctx: Context, wm: WindowManager) {
        val root = FrameLayout(ctx).apply {
            visibility = View.GONE
        }

        // Translucent animated scrim behind the shade card
        val scrim = View(ctx).apply {
            setBackgroundColor(palette.scrimColor)
            alpha = 0f
            setOnClickListener { animateShadeTo(open = false, velocityY = 0f) }
        }
        scrimView = scrim
        root.addView(
            scrim,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // Main Android 16 Split-Shade Panel optimized for 4:3 (640dp x 480dp)
        val panelRadius = ShadeUi.dpF(ctx, 28f)
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.shadeSurface)
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, panelRadius, panelRadius, panelRadius, panelRadius)
            }
            val padH = ShadeUi.dp(ctx, 16f)
            setPadding(padH, ShadeUi.dp(ctx, 10f), padH, ShadeUi.dp(ctx, 6f))
            isClickable = true
        }

        // 1. Header Bar
        panel.addView(buildShadeHeader(ctx))

        // 2. 4:3 Split Body: Left = Swipable Circled QS + Dual Brightness + Dual Volume, Right = Media + Notifications
        val splitBody = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 1f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                topMargin = ShadeUi.dp(ctx, 8f)
            }
        }

        // LEFT COLUMN (47.5% width, vertically scrollable to reveal dynamic Per-App Volume sliders below Bottom Volume)
        val leftScroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.475f).apply {
                marginEnd = ShadeUi.dp(ctx, 12f)
            }
        }
        val leftCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            setPadding(0, 0, 0, ShadeUi.dp(ctx, 8f))
        }

        val qsCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.cardSurface)
                cornerRadius = ShadeUi.dpF(ctx, 22f)
                setStroke(ShadeUi.dp(ctx, 0.75f), palette.outlineSubtle)
            }
            val p = ShadeUi.dp(ctx, 8f)
            setPadding(p, ShadeUi.dp(ctx, 8f), p, ShadeUi.dp(ctx, 3f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        qsCardContainer = qsCard

        val carousel = PagedQsCarousel(ctx, palette, columnsPerPage = 4, rowsPerPage = 2)
        carousel.setTiles(buildQuickSettingsTiles(ctx))
        qsCarousel = carousel
        qsCard.addView(carousel)
        leftCol.addView(qsCard)

        // Two Android 16 capsule brightness sliders (Top Screen above Bottom Screen)
        val sliderH = ShadeUi.dp(ctx, 34f)
        val topSlider = PillBrightnessSlider(
            ctx,
            label = "Top Screen",
            palette = palette,
            iconRes = R.drawable.ic_brightness,
            minValue = 0.02f
        ) { frac ->
            SystemControls.setTopScreenBrightness(this, frac)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, sliderH).apply {
                topMargin = ShadeUi.dp(ctx, 10f)
            }
        }
        topBrightnessSlider = topSlider
        leftCol.addView(topSlider)

        val bottomSlider = PillBrightnessSlider(
            ctx,
            label = "Bottom Screen",
            palette = palette,
            iconRes = R.drawable.ic_brightness,
            minValue = 0.02f
        ) { frac ->
            applyDisplay2WindowBrightness(frac)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, sliderH).apply {
                topMargin = ShadeUi.dp(ctx, 6f)
            }
        }
        bottomBrightnessSlider = bottomSlider
        leftCol.addView(bottomSlider)

        // Two Android 16 capsule volume sliders below brightness (Top Volume above Bottom Volume)
        val topVolSlider = PillBrightnessSlider(
            ctx,
            label = "Top Volume",
            palette = palette,
            iconRes = R.drawable.ic_volume_on,
            zeroIconRes = R.drawable.ic_volume_off,
            minValue = 0f
        ) { frac ->
            setTopScreenVolume(frac)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, sliderH).apply {
                topMargin = ShadeUi.dp(ctx, 9f)
            }
        }
        topVolumeSlider = topVolSlider
        leftCol.addView(topVolSlider)

        val bottomVolSlider = PillBrightnessSlider(
            ctx,
            label = "Bottom Volume",
            palette = palette,
            iconRes = R.drawable.ic_volume_on,
            zeroIconRes = R.drawable.ic_volume_off,
            minValue = 0f
        ) { frac ->
            setBottomScreenVolume(frac)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, sliderH).apply {
                topMargin = ShadeUi.dp(ctx, 6f)
            }
        }
        bottomVolumeSlider = bottomVolSlider
        leftCol.addView(bottomVolSlider)

        // Dynamic Per-App Audio Volume section below Bottom Volume (scroll down on left side).
        // Appears ONLY when one or more apps are actively making sound right now.
        val appVolSection = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = ShadeUi.dp(ctx, 12f)
            }
        }
        val appVolHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = ShadeUi.dp(ctx, 6f)
            }
        }
        perAppTitleView = TextView(ctx).apply {
            text = "App Volume"
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(palette.textPrimary)
        }
        appVolHeader.addView(perAppTitleView)
        perAppCountBadge = TextView(ctx).apply {
            textSize = 10f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(palette.tileActiveIcon)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(palette.tileActiveBg)
                cornerRadius = ShadeUi.dpF(ctx, 9f)
            }
            val ph = ShadeUi.dp(ctx, 6f)
            setPadding(ph, ShadeUi.dp(ctx, 1f), ph, ShadeUi.dp(ctx, 1f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = ShadeUi.dp(ctx, 6f)
            }
        }
        appVolHeader.addView(perAppCountBadge)
        appVolSection.addView(appVolHeader)

        perAppListContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        appVolSection.addView(perAppListContainer)
        perAppVolumeSection = appVolSection
        leftCol.addView(appVolSection)

        leftScroll.addView(leftCol)
        splitBody.addView(leftScroll)

        // RIGHT COLUMN (52.5% width): Upper Media Player Card (auto-hidden when idle) + Native Notifications
        val rightCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.525f)
        }

        val mediaCard = NativeMediaPlayerCard(
            context = ctx,
            palette = palette,
            onPrev = { SecNotificationListener.mediaSkipPrevious() },
            onPlayPause = { SecNotificationListener.mediaPlayPause() },
            onNext = { SecNotificationListener.mediaSkipNext() },
            onOpenApp = {
                val media = SecNotificationListener.latestMedia
                val sent = ShadeUi.sendPendingIntent(this, media?.contentIntent, TARGET_DISPLAY_ID)
                if (!sent && media != null) {
                    packageManager.getLaunchIntentForPackage(media.pkg)?.let {
                        launchActivityOnDisplay(it, TARGET_DISPLAY_ID)
                    }
                }
                animateShadeTo(open = false, velocityY = 0f)
            }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ShadeUi.dp(ctx, 88f)
            ).apply {
                bottomMargin = ShadeUi.dp(ctx, 8f)
            }
        }
        mediaPlayerCard = mediaCard
        rightCol.addView(mediaCard)

        val notifHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = ShadeUi.dp(ctx, 8f)
            }
        }

        notifHeader.addView(TextView(ctx).apply {
            text = "Notifications"
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(palette.textPrimary)
        })

        notifCountBadge = TextView(ctx).apply {
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(palette.tileActiveIcon)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(palette.tileActiveBg)
                cornerRadius = ShadeUi.dpF(ctx, 10f)
            }
            val ph = ShadeUi.dp(ctx, 7f)
            setPadding(ph, ShadeUi.dp(ctx, 1f), ph, ShadeUi.dp(ctx, 1f))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = ShadeUi.dp(ctx, 8f)
            }
        }
        notifHeader.addView(notifCountBadge)

        notifHeader.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        // Display 2 local Hidden / Muted viewer pill
        hiddenNotifBtn = TextView(ctx).apply {
            text = "Hidden"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(palette.textSecondary)
            background = GradientDrawable().apply {
                setColor(palette.tileInactiveBg)
                cornerRadius = ShadeUi.dpF(ctx, 14f)
            }
            val ph = ShadeUi.dp(ctx, 10f)
            val pv = ShadeUi.dp(ctx, 4.5f)
            setPadding(ph, pv, ph, pv)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = ShadeUi.dp(ctx, 6f)
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                showHiddenNotificationsPopup()
            }
        }
        notifHeader.addView(hiddenNotifBtn)

        clearAllBtn = TextView(ctx).apply {
            text = "Clear all"
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.textPrimary)
            background = GradientDrawable().apply {
                setColor(palette.tileInactiveBg)
                cornerRadius = ShadeUi.dpF(ctx, 14f)
            }
            val ph = ShadeUi.dp(ctx, 12f)
            val pv = ShadeUi.dp(ctx, 5f)
            setPadding(ph, pv, ph, pv)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                SecNotificationListener.clearAll()
            }
        }
        notifHeader.addView(clearAllBtn)
        rightCol.addView(notifHeader)

        val notifScroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        notifListContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        notifScroll.addView(notifListContainer)
        rightCol.addView(notifScroll)

        splitBody.addView(rightCol)
        panel.addView(splitBody)

        // 3. Bottom interactive swipe-up handle bar
        panel.addView(buildBottomHandle(ctx))

        root.addView(
            panel,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeightPx, Gravity.TOP)
        )
        panel.translationY = -panelHeightPx.toFloat()

        // 4. In-shade Mini Popup Overlay container (Wi-Fi / Bluetooth / Screenshot Selector / Hidden Viewer)
        val popupLayer = FrameLayout(ctx).apply {
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            visibility = View.GONE
            isClickable = true
            setOnClickListener { dismissMiniPopup() }
        }
        miniPopupOverlay = popupLayer
        root.addView(
            popupLayer,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val params = baseOverlayParams(secDisplayHeight, focusable = false, touchable = false, blurBehind = false)
        shadeTouchable = false
        shadeRoot = root
        shadePanel = panel
        shadeParams = params
        wm.addView(root, params)
    }

    private fun buildShadeHeader(ctx: Context): LinearLayout {
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ShadeUi.dp(ctx, 36f)
            )
        }

        shadeClockText = TextView(ctx).apply {
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(palette.textPrimary)
        }
        header.addView(shadeClockText)

        shadeDateText = TextView(ctx).apply {
            textSize = 12f
            setTextColor(palette.textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = ShadeUi.dp(ctx, 8f)
            }
        }
        header.addView(shadeDateText)

        header.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        // Clean battery pill (tapping opens MainActivity setup on Display 2)
        val batteryPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.tileInactiveBg)
                cornerRadius = ShadeUi.dpF(ctx, 14f)
            }
            val ph = ShadeUi.dp(ctx, 10f)
            val pv = ShadeUi.dp(ctx, 4f)
            setPadding(ph, pv, ph, pv)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = ShadeUi.dp(ctx, 8f)
            }
            setOnClickListener {
                animateShadeTo(open = false, velocityY = 0f)
                launchActivityOnDisplay(Intent(this@SecStatusBarService, MainActivity::class.java), TARGET_DISPLAY_ID)
            }
        }
        val batIconSz = ShadeUi.dp(ctx, 14f)
        shadeHeaderBatteryIcon = ImageView(ctx).apply {
            setImageDrawable(ctx.getDrawable(R.drawable.ic_battery)?.mutate()?.apply { setTint(palette.textPrimary) })
            layoutParams = LinearLayout.LayoutParams(batIconSz, batIconSz).apply {
                marginEnd = ShadeUi.dp(ctx, 4f)
            }
        }
        batteryPill.addView(shadeHeaderBatteryIcon)
        shadeHeaderBatteryText = TextView(ctx).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(palette.textPrimary)
        }
        batteryPill.addView(shadeHeaderBatteryText)
        header.addView(batteryPill)

        // Settings circular icon button
        header.addView(makeHeaderCircleButton(ctx, R.drawable.ic_settings) {
            animateShadeTo(open = false, velocityY = 0f)
            launchActivityOnDisplay(Intent(Settings.ACTION_SETTINGS), TARGET_DISPLAY_ID)
        })

        return header
    }

    private fun makeHeaderCircleButton(ctx: Context, iconRes: Int, onClick: () -> Unit): FrameLayout {
        val sz = ShadeUi.dp(ctx, 32f)
        val iconSz = ShadeUi.dp(ctx, 17f)
        return FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.tileInactiveBg)
            }
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            addView(ImageView(ctx).apply {
                setImageDrawable(ctx.getDrawable(iconRes)?.mutate()?.apply { setTint(palette.textPrimary) })
                layoutParams = FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER)
            })
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }
    }

    // ==================== IN-SHADE MINI POPUP OVERLAYS (100% ROOTLESS, DISPLAY 2 ONLY) ====================

    private fun dismissMiniPopup() {
        val overlay = miniPopupOverlay ?: return
        if (overlay.visibility == View.VISIBLE) {
            overlay.removeAllViews()
            overlay.visibility = View.GONE
        }
    }

    private fun showMiniPopupCard(
        iconRes: Int,
        title: String,
        subtitle: String,
        buildBody: (Context, LinearLayout) -> Unit
    ) {
        val ctx = secContext ?: return
        val overlay = miniPopupOverlay ?: return
        overlay.removeAllViews()

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.shadeSurface)
                cornerRadius = ShadeUi.dpF(ctx, 24f)
                setStroke(ShadeUi.dp(ctx, 1f), palette.outlineSubtle)
            }
            val pad = ShadeUi.dp(ctx, 16f)
            setPadding(pad, pad, pad, pad)
            isClickable = true // consume taps inside card so scrim doesn't dismiss
            elevation = ShadeUi.dpF(ctx, 10f)
        }

        // Header row
        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = ShadeUi.dp(ctx, 12f)
            }
        }
        val iconWrap = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.tileActiveBg)
            }
            val sz = ShadeUi.dp(ctx, 36f)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                marginEnd = ShadeUi.dp(ctx, 10f)
            }
        }
        iconWrap.addView(ImageView(ctx).apply {
            setImageDrawable(ctx.getDrawable(iconRes)?.mutate()?.apply { setTint(palette.tileActiveIcon) })
            val isz = ShadeUi.dp(ctx, 19f)
            layoutParams = FrameLayout.LayoutParams(isz, isz, Gravity.CENTER)
        })
        hdr.addView(iconWrap)

        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(ctx).apply {
            text = title
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(palette.textPrimary)
        })
        titleCol.addView(TextView(ctx).apply {
            text = subtitle
            textSize = 11.5f
            setTextColor(palette.textSecondary)
        })
        hdr.addView(titleCol)

        hdr.addView(TextView(ctx).apply {
            text = "Close"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(palette.textPrimary)
            background = GradientDrawable().apply {
                setColor(palette.tileInactiveBg)
                cornerRadius = ShadeUi.dpF(ctx, 14f)
            }
            val ph = ShadeUi.dp(ctx, 12f)
            val pv = ShadeUi.dp(ctx, 6f)
            setPadding(ph, pv, ph, pv)
            setOnClickListener { dismissMiniPopup() }
        })
        card.addView(hdr)

        buildBody(ctx, card)

        val cardW = (secDisplayWidth * 0.62f).roundToInt().coerceAtMost(ShadeUi.dp(ctx, 410f))
        overlay.addView(
            card,
            FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
        overlay.alpha = 0f
        overlay.visibility = View.VISIBLE
        overlay.animate().alpha(1f).setDuration(150L).start()
    }

    private fun makePopupActionButton(
        ctx: Context,
        label: String,
        sublabel: String? = null,
        primary: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(if (primary) palette.tileActiveBg else palette.cardSurface)
                cornerRadius = ShadeUi.dpF(ctx, 16f)
                if (!primary) setStroke(ShadeUi.dp(ctx, 0.75f), palette.outlineSubtle)
            }
            val ph = ShadeUi.dp(ctx, 14f)
            val pv = ShadeUi.dp(ctx, 10f)
            setPadding(ph, pv, ph, pv)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = ShadeUi.dp(ctx, 8f)
            }
            addView(TextView(ctx).apply {
                text = label
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(if (primary) palette.tileActiveIcon else palette.textPrimary)
            })
            if (!sublabel.isNullOrBlank()) {
                addView(TextView(ctx).apply {
                    text = sublabel
                    textSize = 11f
                    setTextColor(if (primary) palette.tileActiveIcon else palette.textSecondary)
                    alpha = if (primary) 0.85f else 1f
                })
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }
    }

    private fun showWifiMiniPanel() {
        val connected = isWifiConnected()
        val ssid = try {
            @Suppress("DEPRECATION")
            val raw = applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid
            if (!raw.isNullOrBlank() && raw != "<unknown ssid>") raw.trim('"') else null
        } catch (_: Throwable) {
            null
        }
        val statusLine = when {
            connected && ssid != null -> "Connected to $ssid"
            connected -> "Connected to Wi-Fi"
            stateWifi -> "Wi-Fi is on • Not connected"
            else -> "Wi-Fi is turned off"
        }
        showMiniPopupCard(
            iconRes = if (stateWifi) R.drawable.ic_wifi else R.drawable.ic_wifi_off,
            title = "Wi-Fi",
            subtitle = statusLine
        ) { ctx, body ->
            body.addView(
                makePopupActionButton(
                    ctx,
                    label = "Open Internet Panel",
                    sublabel = "Toggle Wi-Fi & switch networks on Bottom Screen",
                    primary = true
                ) {
                    dismissMiniPopup()
                    animateShadeTo(open = false, velocityY = 0f)
                    val panelIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                    } else {
                        Intent(Settings.ACTION_WIFI_SETTINGS)
                    }
                    launchActivityOnDisplay(panelIntent, TARGET_DISPLAY_ID)
                }
            )
            body.addView(
                makePopupActionButton(
                    ctx,
                    label = "Wi-Fi Settings",
                    sublabel = "Full Android Wi-Fi settings on Bottom Screen",
                    primary = false
                ) {
                    dismissMiniPopup()
                    animateShadeTo(open = false, velocityY = 0f)
                    launchActivityOnDisplay(Intent(Settings.ACTION_WIFI_SETTINGS), TARGET_DISPLAY_ID)
                }
            )
        }
    }

    private fun showBluetoothMiniPanel() {
        val pairedNames = try {
            val adapter = getSystemService(BluetoothManager::class.java)?.adapter
            @Suppress("MissingPermission")
            adapter?.bondedDevices?.mapNotNull { it.name?.takeIf { n -> n.isNotBlank() } }?.take(5).orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
        val subtitle = when {
            !stateBt -> "Bluetooth is turned off"
            pairedNames.isNotEmpty() -> "On • ${pairedNames.size} paired device(s)"
            else -> "Bluetooth is on"
        }
        showMiniPopupCard(
            iconRes = R.drawable.ic_bluetooth,
            title = "Bluetooth",
            subtitle = subtitle
        ) { ctx, body ->
            if (pairedNames.isNotEmpty()) {
                val listBox = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = GradientDrawable().apply {
                        setColor(palette.cardSurface)
                        cornerRadius = ShadeUi.dpF(ctx, 14f)
                        setStroke(ShadeUi.dp(ctx, 0.75f), palette.outlineSubtle)
                    }
                    val p = ShadeUi.dp(ctx, 10f)
                    setPadding(p, ShadeUi.dp(ctx, 8f), p, ShadeUi.dp(ctx, 8f))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = ShadeUi.dp(ctx, 10f)
                    }
                }
                listBox.addView(TextView(ctx).apply {
                    text = "Paired devices"
                    textSize = 10.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(palette.textSecondary)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = ShadeUi.dp(ctx, 4f) }
                })
                pairedNames.forEach { devName ->
                    listBox.addView(TextView(ctx).apply {
                        text = "• $devName"
                        textSize = 12f
                        setTextColor(palette.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, ShadeUi.dp(ctx, 2f), 0, ShadeUi.dp(ctx, 2f))
                    })
                }
                body.addView(listBox)
            }

            body.addView(
                makePopupActionButton(
                    ctx,
                    label = "Open Bluetooth Panel",
                    sublabel = "Toggle Bluetooth & connect devices on Bottom Screen",
                    primary = true
                ) {
                    dismissMiniPopup()
                    animateShadeTo(open = false, velocityY = 0f)
                    launchActivityOnDisplay(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), TARGET_DISPLAY_ID)
                }
            )
        }
    }

    private fun showScreenshotSelectorPopup() {
        val serviceReady = SecScreenshotService.isConnected
        showMiniPopupCard(
            iconRes = R.drawable.ic_screenshot,
            title = "Capture Screenshot",
            subtitle = if (serviceReady) "Choose which screen to capture (rootless)" else "Enable RP Duo Sec Screenshot once to capture"
        ) { ctx, body ->
            if (!serviceReady) {
                body.addView(
                    makePopupActionButton(
                        ctx,
                        label = "Enable Screenshot Capture Service",
                        sublabel = "Opens Accessibility Settings → turn on RP Duo Sec Screenshot",
                        primary = true
                    ) {
                        dismissMiniPopup()
                        animateShadeTo(open = false, velocityY = 0f)
                        launchActivityOnDisplay(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), TARGET_DISPLAY_ID)
                    }
                )
            }

            fun triggerCapture(target: SecScreenshotService.CaptureTarget) {
                if (!SecScreenshotService.isConnected) {
                    showToast("Enable RP Duo Sec Screenshot in Accessibility Settings first")
                    return
                }
                dismissMiniPopup()
                animateShadeTo(open = false, velocityY = 0f)
                mainHandler.postDelayed({
                    SecScreenshotService.capture(target)
                }, 320L)
            }

            body.addView(
                makePopupActionButton(
                    ctx,
                    label = "Upper Screen",
                    sublabel = "Capture top display (Display 0)",
                    primary = serviceReady
                ) { triggerCapture(SecScreenshotService.CaptureTarget.TOP) }
            )
            body.addView(
                makePopupActionButton(
                    ctx,
                    label = "Bottom Screen",
                    sublabel = "Capture bottom display (Display 2)",
                    primary = false
                ) { triggerCapture(SecScreenshotService.CaptureTarget.BOTTOM) }
            )
            body.addView(
                makePopupActionButton(
                    ctx,
                    label = "Both Screens",
                    sublabel = "Capture Upper + Bottom stitched together",
                    primary = false
                ) { triggerCapture(SecScreenshotService.CaptureTarget.BOTH) }
            )
        }
    }

    private fun showHiddenNotificationsPopup() {
        val allItems = SecNotificationListener.latestItems
        val hiddenItems = allItems.filter { it.key in hiddenNotifKeys }
        val mutedList = mutedPackages.toList()
        showMiniPopupCard(
            iconRes = R.drawable.ic_notifications,
            title = "Hidden on Bottom Screen",
            subtitle = "Display 0 notifications remain untouched"
        ) { ctx, body ->
            val scroll = ScrollView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    ShadeUi.dp(ctx, 180f)
                ).apply {
                    bottomMargin = ShadeUi.dp(ctx, 10f)
                }
            }
            val list = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }

            if (hiddenItems.isEmpty() && mutedList.isEmpty()) {
                list.addView(TextView(ctx).apply {
                    text = "No hidden notifications or muted apps."
                    textSize = 12f
                    setTextColor(palette.textSecondary)
                    setPadding(0, ShadeUi.dp(ctx, 12f), 0, ShadeUi.dp(ctx, 12f))
                })
            } else {
                hiddenItems.forEach { item ->
                    list.addView(makeHiddenRow(ctx, "${item.appName}: ${item.title}", "Unhide") {
                        hiddenNotifKeys.remove(item.key)
                        onNotificationsChanged(SecNotificationListener.latestItems)
                        if (hiddenNotifKeys.isEmpty() && mutedPackages.isEmpty()) {
                            dismissMiniPopup()
                        } else {
                            showHiddenNotificationsPopup()
                        }
                    })
                }
                mutedList.forEach { pkg ->
                    val label = try {
                        val ai = packageManager.getApplicationInfo(pkg, 0)
                        packageManager.getApplicationLabel(ai).toString()
                    } catch (_: Throwable) {
                        pkg
                    }
                    list.addView(makeHiddenRow(ctx, "Muted App: $label", "Unmute") {
                        mutedPackages.remove(pkg)
                        saveMutedPackages()
                        onNotificationsChanged(SecNotificationListener.latestItems)
                        if (hiddenNotifKeys.isEmpty() && mutedPackages.isEmpty()) {
                            dismissMiniPopup()
                        } else {
                            showHiddenNotificationsPopup()
                        }
                    })
                }
            }

            scroll.addView(list)
            body.addView(scroll)

            if (hiddenItems.isNotEmpty() || mutedList.isNotEmpty()) {
                body.addView(
                    makePopupActionButton(
                        ctx,
                        label = "Unhide & Unmute All",
                        primary = true
                    ) {
                        hiddenNotifKeys.clear()
                        mutedPackages.clear()
                        saveMutedPackages()
                        onNotificationsChanged(SecNotificationListener.latestItems)
                        dismissMiniPopup()
                    }
                )
            }
        }
    }

    private fun makeHiddenRow(ctx: Context, title: String, actionLabel: String, onAction: () -> Unit): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.cardSurface)
                cornerRadius = ShadeUi.dpF(ctx, 12f)
            }
            val p = ShadeUi.dp(ctx, 10f)
            setPadding(p, ShadeUi.dp(ctx, 7f), p, ShadeUi.dp(ctx, 7f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = ShadeUi.dp(ctx, 6f) }

            addView(TextView(ctx).apply {
                text = title
                textSize = 11.5f
                setTextColor(palette.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = ShadeUi.dp(ctx, 8f)
                }
            })
            addView(TextView(ctx).apply {
                text = actionLabel
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(palette.tileActiveIcon)
                background = GradientDrawable().apply {
                    setColor(palette.tileActiveBg)
                    cornerRadius = ShadeUi.dpF(ctx, 10f)
                }
                setPadding(ShadeUi.dp(ctx, 10f), ShadeUi.dp(ctx, 4f), ShadeUi.dp(ctx, 10f), ShadeUi.dp(ctx, 4f))
                setOnClickListener { onAction() }
            })
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildBottomHandle(ctx: Context): FrameLayout {
        val handlePill = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(
                    Color.argb(
                        140,
                        Color.red(palette.textSecondary),
                        Color.green(palette.textSecondary),
                        Color.blue(palette.textSecondary)
                    )
                )
                cornerRadius = ShadeUi.dpF(ctx, 3f)
            }
        }
        var downY = 0f
        var vt: VelocityTracker? = null

        return FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ShadeUi.dp(ctx, 26f)
            )
            addView(
                handlePill,
                FrameLayout.LayoutParams(ShadeUi.dp(ctx, 56f), ShadeUi.dp(ctx, 4f), Gravity.CENTER)
            )
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        currentAnimator?.cancel()
                        downY = ev.rawY
                        vt?.recycle()
                        vt = VelocityTracker.obtain()
                        vt?.addMovement(ev)
                        shadePanel?.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        vt?.addMovement(ev)
                        val dy = (ev.rawY - downY).coerceAtMost(0f)
                        val frac = (1f + dy / panelHeightPx.toFloat()).coerceIn(0f, 1f)
                        applyShadeFraction(frac)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        vt?.addMovement(ev)
                        vt?.computeCurrentVelocity(1000)
                        val vy = vt?.yVelocity ?: 0f
                        vt?.recycle()
                        vt = null
                        val dy = ev.rawY - downY
                        val isTap = abs(dy) < ShadeUi.dpF(ctx, 10f) && ev.actionMasked == MotionEvent.ACTION_UP
                        val shouldClose = isTap || vy < -650f || dy < -panelHeightPx * 0.20f
                        animateShadeTo(open = !shouldClose, velocityY = vy)
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun buildQuickSettingsTiles(ctx: Context): List<CircledQsTileView> {
        tilesById.clear()
        val list = listOf(
            // === PAGE 1 (8 Circled Icons — 100% Rootless) ===
            CircledQsTileView(ctx, "wifi", R.drawable.ic_wifi, "Wi-Fi", "Panel", stateWifi, palette) {
                showWifiMiniPanel()
            },
            CircledQsTileView(ctx, "bt", R.drawable.ic_bluetooth, "Bluetooth", "Panel", stateBt, palette) {
                showBluetoothMiniPanel()
            },
            CircledQsTileView(ctx, "refresh", R.drawable.ic_refresh, "Refresh", "120Hz", stateRefresh120, palette) { t ->
                val next120 = !stateRefresh120
                val hz = if (next120) 120 else 60
                if (SystemControls.setRefreshRate(this, hz)) {
                    stateRefresh120 = next120
                    t.updateState(isActive = stateRefresh120, newSubtitle = "${hz}Hz")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    launchActivityOnDisplay(Intent(Settings.ACTION_DISPLAY_SETTINGS), TARGET_DISPLAY_ID)
                }
            },
            CircledQsTileView(ctx, "fan", R.drawable.ic_fan, "Fan", fanShortLabel(stateFanMode), stateFanMode != 0, palette) { t ->
                val nextMode = when (stateFanMode) {
                    0 -> 1
                    1 -> 4
                    4 -> 5
                    else -> 0
                }
                if (SystemControls.setFanMode(this, nextMode)) {
                    stateFanMode = nextMode
                    t.updateState(isActive = stateFanMode != 0, newSubtitle = fanShortLabel(stateFanMode))
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    SystemControls.openHandheldSettings(this)
                }
            },
            CircledQsTileView(ctx, "perf", R.drawable.ic_speed, "Perf", perfShortLabel(statePerfMode), statePerfMode != 0, palette) { t ->
                val nextMode = (statePerfMode + 1) % 3
                if (SystemControls.setPerformanceMode(this, nextMode)) {
                    statePerfMode = nextMode
                    t.updateState(isActive = statePerfMode != 0, newSubtitle = perfShortLabel(statePerfMode))
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    SystemControls.openHandheldSettings(this)
                }
            },
            CircledQsTileView(ctx, "triggers", R.drawable.ic_triggers, "Triggers", triggerShortLabel(stateTriggerMode), stateTriggerMode != 0, palette) { t ->
                val nextMode = (stateTriggerMode + 1) % 3
                if (SystemControls.setTriggerMode(this, nextMode)) {
                    stateTriggerMode = nextMode
                    t.updateState(isActive = stateTriggerMode != 0, newSubtitle = triggerShortLabel(stateTriggerMode))
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    SystemControls.openHandheldSettings(this)
                }
            },
            CircledQsTileView(ctx, "dnd", R.drawable.ic_dnd, "DND", "Off", stateDnd, palette) { t ->
                val nm = getSystemService(NotificationManager::class.java)
                if (nm.isNotificationPolicyAccessGranted) {
                    stateDnd = !stateDnd
                    nm.setInterruptionFilter(
                        if (stateDnd) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        else NotificationManager.INTERRUPTION_FILTER_ALL
                    )
                    t.updateState(isActive = stateDnd, newSubtitle = if (stateDnd) "On" else "Off")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    launchActivityOnDisplay(
                        Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
                        TARGET_DISPLAY_ID
                    )
                }
            },
            CircledQsTileView(ctx, "sound", R.drawable.ic_volume_on, "Sound", "On", stateSoundOn, palette) { t ->
                val am = getSystemService(AudioManager::class.java)
                stateSoundOn = !stateSoundOn
                try {
                    am.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        if (stateSoundOn) AudioManager.ADJUST_UNMUTE else AudioManager.ADJUST_MUTE,
                        0
                    )
                } catch (_: Throwable) {
                }
                t.updateState(
                    isActive = stateSoundOn,
                    newSubtitle = if (stateSoundOn) "On" else "Muted",
                    newIconRes = if (stateSoundOn) R.drawable.ic_volume_on else R.drawable.ic_volume_off
                )
            },

            // === PAGE 2 (7 Circled Icons — Top Bar removed as requested) ===
            CircledQsTileView(ctx, "awake", R.drawable.ic_keep_awake, "Awake", "Off", stateKeepAwake, palette) { t ->
                val next = !stateKeepAwake
                if (SystemControls.setKeepScreenOn(this, next)) {
                    stateKeepAwake = next
                    t.updateState(isActive = stateKeepAwake, newSubtitle = if (stateKeepAwake) "On" else "Off")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    SystemControls.openHandheldSettings(this)
                }
            },
            CircledQsTileView(ctx, "night", R.drawable.ic_night_light, "Night", "Off", stateNightLight, palette) { t ->
                val next = !stateNightLight
                if (SystemControls.setNightLight(this, next)) {
                    stateNightLight = next
                    t.updateState(isActive = stateNightLight, newSubtitle = if (stateNightLight) "On" else "Off")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    launchActivityOnDisplay(Intent(Settings.ACTION_NIGHT_DISPLAY_SETTINGS), TARGET_DISPLAY_ID)
                }
            },
            CircledQsTileView(ctx, "saver", R.drawable.ic_battery_saver, "Saver", "Off", stateBatterySaver, palette) { t ->
                val next = !stateBatterySaver
                if (SystemControls.setBatterySaver(this, next)) {
                    stateBatterySaver = next
                    t.updateState(isActive = stateBatterySaver, newSubtitle = if (stateBatterySaver) "On" else "Off")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    launchActivityOnDisplay(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS), TARGET_DISPLAY_ID)
                }
            },
            CircledQsTileView(ctx, "airplane", R.drawable.ic_airplane, "Airplane", "Off", stateAirplane, palette) {
                animateShadeTo(open = false, velocityY = 0f)
                launchActivityOnDisplay(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS), TARGET_DISPLAY_ID)
            },
            CircledQsTileView(ctx, "focus", R.drawable.ic_focus_lock, "Focus", "Off", stateFocusLock, palette) { t ->
                val next = !stateFocusLock
                if (SystemControls.setFocusLock(this, next)) {
                    stateFocusLock = next
                    t.updateState(isActive = stateFocusLock, newSubtitle = if (stateFocusLock) "Locked" else "Off")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    SystemControls.openHandheldSettings(this)
                }
            },
            CircledQsTileView(ctx, "shot", R.drawable.ic_screenshot, "Capture", "Select", false, palette) {
                showScreenshotSelectorPopup()
            },
            CircledQsTileView(ctx, "rotate", R.drawable.ic_rotation, "Rotate", "Auto", stateAutoRotate, palette) { t ->
                val next = !stateAutoRotate
                if (SystemControls.setAutoRotate(this, next)) {
                    stateAutoRotate = next
                    t.updateState(isActive = stateAutoRotate, newSubtitle = if (stateAutoRotate) "Auto" else "Locked")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    launchActivityOnDisplay(Intent(Settings.ACTION_DISPLAY_SETTINGS), TARGET_DISPLAY_ID)
                }
            },
            CircledQsTileView(ctx, "handheld", R.drawable.ic_settings, "Handheld", "Settings", false, palette) {
                animateShadeTo(open = false, velocityY = 0f)
                SystemControls.openHandheldSettings(this)
            }
        )
        list.forEach { tilesById[it.id] = it }
        return list
    }

    private fun fanShortLabel(mode: Int): String = when (mode) {
        0 -> "Off"
        1 -> "Quiet"
        4 -> "Smart"
        else -> "Sport"
    }

    private fun perfShortLabel(mode: Int): String = when (mode) {
        0 -> "Std"
        1 -> "Perf"
        else -> "High"
    }

    private fun triggerShortLabel(mode: Int): String = when (mode) {
        0 -> "Analog"
        1 -> "Digital"
        else -> "Both"
    }

    private fun isHeadphonesOutputActive(): Boolean {
        return try {
            val am = getSystemService(AudioManager::class.java)
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
                when (dev.type) {
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_HEADSET -> true
                    else -> false
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun setTopScreenVolume(normalized: Float) {
        try {
            val am = getSystemService(AudioManager::class.java)
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val idx = (normalized * maxVol).roundToInt().coerceIn(0, maxVol)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0)
            stateSoundOn = idx > 0
            tilesById["sound"]?.updateState(
                isActive = stateSoundOn,
                newSubtitle = if (stateSoundOn) "On" else "Muted",
                newIconRes = if (stateSoundOn) R.drawable.ic_volume_on else R.drawable.ic_volume_off
            )
        } catch (_: Throwable) {
        }
    }

    private fun setBottomScreenVolume(normalized: Float) {
        val am = getSystemService(AudioManager::class.java)
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val level = (normalized * maxVol).roundToInt().coerceIn(0, maxVol)
        if (level == lastSentBottomVolLevel) return
        lastSentBottomVolLevel = level
        val isHp = isHeadphonesOutputActive()
        bgExecutor.execute {
            val ok = SystemControls.setSecondaryVolume(this, level, maxVol, isHp)
            if (!ok) {
                val now = System.currentTimeMillis()
                if (now - lastBottomVolWarnMs > 4500L) {
                    lastBottomVolWarnMs = now
                    showToast("Connect Shizuku or ADB Shell Helper in app for Bottom Volume")
                }
            }
        }
    }

    /**
     * Reads all hardware/sysfs/settings state on a background thread so opening
     * the shade never drops a single frame on Display 2's 120Hz panel.
     */
    private fun syncHardwareStatesAsync() {
        bgExecutor.execute {
            val bottomBright = SystemControls.readPanelBacklight(1)
            val topBright = SystemControls.readPanelBacklight(0)
            val am = getSystemService(AudioManager::class.java)
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val topVol = try {
                am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat()
            } catch (_: Throwable) {
                0.5f
            }
            val isHp = isHeadphonesOutputActive()
            val bottomVolLevel = SystemControls.readSecondaryVolume(this, maxVol, isHp)
            lastSentBottomVolLevel = bottomVolLevel
            val bottomVol = bottomVolLevel.toFloat() / maxVol.toFloat()

            val wifi = try {
                Settings.Global.getInt(contentResolver, Settings.Global.WIFI_ON, 1) != 0
            } catch (_: Throwable) {
                isWifiConnected()
            }
            val bt = try {
                getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
            } catch (_: Throwable) {
                false
            }
            val peakHz = try {
                Settings.System.getFloat(contentResolver, "peak_refresh_rate", 120f)
            } catch (_: Throwable) {
                120f
            }
            val fan = try {
                Settings.System.getInt(contentResolver, "fan_mode", 4)
            } catch (_: Throwable) {
                4
            }
            val perf = try {
                Settings.System.getInt(contentResolver, "performance_mode", 0)
            } catch (_: Throwable) {
                0
            }
            val trigger = try {
                Settings.System.getInt(contentResolver, "trigger_input_mode", 0)
            } catch (_: Throwable) {
                0
            }
            val rot = try {
                Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 1
            } catch (_: Throwable) {
                true
            }
            val dnd = try {
                Settings.Global.getInt(contentResolver, "zen_mode", 0) != 0
            } catch (_: Throwable) {
                false
            }
            val soundOn = try {
                !getSystemService(AudioManager::class.java).isStreamMute(AudioManager.STREAM_MUSIC)
            } catch (_: Throwable) {
                true
            }
            val awake = try {
                Settings.System.getInt(contentResolver, "keep_screen_on", 0) == 1
            } catch (_: Throwable) {
                false
            }
            val night = try {
                Settings.Secure.getInt(contentResolver, "night_display_activated", 0) == 1
            } catch (_: Throwable) {
                false
            }
            val saver = try {
                Settings.Global.getInt(contentResolver, "low_power", 0) == 1
            } catch (_: Throwable) {
                false
            }
            val airplane = try {
                Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            } catch (_: Throwable) {
                false
            }
            val focus = try {
                Settings.System.getInt(contentResolver, "screen_focus_lock", 0) == 1
            } catch (_: Throwable) {
                false
            }

            mainHandler.post {
                stateWifi = wifi
                stateBt = bt
                stateRefresh120 = peakHz >= 90f
                stateFanMode = fan
                statePerfMode = perf
                stateTriggerMode = trigger
                stateAutoRotate = rot
                stateDnd = dnd
                stateSoundOn = soundOn
                stateKeepAwake = awake
                stateNightLight = night
                stateBatterySaver = saver
                stateAirplane = airplane
                stateFocusLock = focus

                bottomBright?.let { bottomBrightnessSlider?.setProgress(it) }
                topBright?.let { topBrightnessSlider?.setProgress(it) }
                topVolumeSlider?.setProgress(topVol)
                bottomVolumeSlider?.setProgress(bottomVol)

                tilesById["wifi"]?.updateState(
                    isActive = stateWifi,
                    newSubtitle = if (stateWifi) "On" else "Off",
                    newIconRes = if (stateWifi) R.drawable.ic_wifi else R.drawable.ic_wifi_off
                )
                tilesById["bt"]?.updateState(isActive = stateBt, newSubtitle = if (stateBt) "On" else "Off")
                tilesById["refresh"]?.updateState(
                    isActive = stateRefresh120,
                    newSubtitle = if (stateRefresh120) "120Hz" else "60Hz"
                )
                tilesById["fan"]?.updateState(isActive = stateFanMode != 0, newSubtitle = fanShortLabel(stateFanMode))
                tilesById["perf"]?.updateState(isActive = statePerfMode != 0, newSubtitle = perfShortLabel(statePerfMode))
                tilesById["triggers"]?.updateState(
                    isActive = stateTriggerMode != 0,
                    newSubtitle = triggerShortLabel(stateTriggerMode)
                )
                tilesById["rotate"]?.updateState(
                    isActive = stateAutoRotate,
                    newSubtitle = if (stateAutoRotate) "Auto" else "Locked"
                )
                tilesById["dnd"]?.updateState(isActive = stateDnd, newSubtitle = if (stateDnd) "On" else "Off")
                tilesById["sound"]?.updateState(
                    isActive = stateSoundOn,
                    newSubtitle = if (stateSoundOn) "On" else "Muted",
                    newIconRes = if (stateSoundOn) R.drawable.ic_volume_on else R.drawable.ic_volume_off
                )
                tilesById["awake"]?.updateState(isActive = stateKeepAwake, newSubtitle = if (stateKeepAwake) "On" else "Off")
                tilesById["night"]?.updateState(isActive = stateNightLight, newSubtitle = if (stateNightLight) "On" else "Off")
                tilesById["saver"]?.updateState(isActive = stateBatterySaver, newSubtitle = if (stateBatterySaver) "On" else "Off")
                tilesById["airplane"]?.updateState(isActive = stateAirplane, newSubtitle = if (stateAirplane) "On" else "Off")
                tilesById["focus"]?.updateState(
                    isActive = stateFocusLock,
                    newSubtitle = if (stateFocusLock) "Locked" else "Off"
                )

                barBtIcon?.visibility = if (stateBt) View.VISIBLE else View.GONE
            }
            val appScan = PerAppAudioMixer.scanActiveApps(this)
            mainHandler.post { updatePerAppVolumeUi(appScan.apps) }
        }
    }

    private fun syncPerAppAudioAsync() {
        bgExecutor.execute {
            val scan = PerAppAudioMixer.scanActiveApps(this)
            mainHandler.post { updatePerAppVolumeUi(scan.apps) }
        }
    }

    /**
     * Dynamically adds sliders for apps actively making sound right now and removes sliders
     * the instant an app stops/pauses playback. Preserves any slider currently being dragged.
     */
    private fun updatePerAppVolumeUi(activeApps: List<PerAppAudioMixer.AppAudioItem>) {
        val ctx = secContext ?: return
        val section = perAppVolumeSection ?: return
        val list = perAppListContainer ?: return

        val activeByPkg = activeApps.associateBy { it.packageName }

        // Remove sliders for apps no longer making sound (unless the user is mid-drag on that slider)
        val toRemove = perAppSliders.keys.filter { pkg ->
            pkg !in activeByPkg && perAppSliders[pkg]?.isUserDragging != true
        }
        for (pkg in toRemove) {
            val view = perAppSliders.remove(pkg)
            if (view != null) {
                list.removeView(view)
            }
        }

        val sliderH = ShadeUi.dp(ctx, 34f)
        for (app in activeApps) {
            val existing = perAppSliders[app.packageName]
            if (existing != null) {
                if (!existing.isUserDragging) {
                    existing.setProgress(app.volumeFraction)
                }
            } else {
                val slider = PillBrightnessSlider(
                    ctx,
                    label = app.appName,
                    palette = palette,
                    iconRes = R.drawable.ic_volume_on,
                    zeroIconRes = R.drawable.ic_volume_off,
                    minValue = 0f
                ) { frac ->
                    bgExecutor.execute {
                        PerAppAudioMixer.setAppVolume(app.packageName, frac)
                    }
                }.apply {
                    setCustomIcon(app.appIcon)
                    setProgress(app.volumeFraction)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        sliderH
                    ).apply {
                        bottomMargin = ShadeUi.dp(ctx, 6f)
                    }
                    alpha = 0f
                    animate().alpha(1f).setDuration(160L).start()
                }
                perAppSliders[app.packageName] = slider
                list.addView(slider)
            }
        }

        if (perAppSliders.isEmpty()) {
            section.visibility = View.GONE
        } else {
            perAppCountBadge?.text = perAppSliders.size.toString()
            section.visibility = View.VISIBLE
        }
    }

    private fun beginInteractiveDragIfNeeded() {
        val root = shadeRoot ?: return
        val panel = shadePanel ?: return
        if (root.visibility != View.VISIBLE) {
            setShadeWindowActive(true)
            root.visibility = View.VISIBLE
            panel.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun applyShadeFraction(fraction: Float) {
        val f = fraction.coerceIn(0f, 1f)
        currentShadeFraction = f
        val panel = shadePanel ?: return
        val scrim = scrimView ?: return
        panel.translationY = -panelHeightPx * (1f - f)
        panel.alpha = 0.65f + 0.35f * f
        scrim.alpha = f
        barVisualContent?.let { visual ->
            if (isDraggingTopBar) {
                visual.animate().cancel()
                visual.alpha = (1f - f * 1.8f).coerceIn(0f, 1f)
            } else if (!shadeOpen) {
                visual.alpha = 0f
            }
        }
    }

    private fun animateShadeTo(open: Boolean, velocityY: Float) {
        val root = shadeRoot ?: return
        val panel = shadePanel ?: return
        currentAnimator?.cancel()
        cancelBarAutoHide()
        if (!open) {
            dismissMiniPopup()
        }

        if (open) {
            setShadeWindowActive(true)
            if (root.visibility != View.VISIBLE) {
                root.visibility = View.VISIBLE
                applyShadeFraction(0f)
            }
            updateBarMetrics()
        }

        panel.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val startFrac = currentShadeFraction
        val endFrac = if (open) 1f else 0f
        val remaining = abs(endFrac - startFrac).coerceAtLeast(0.05f)
        val baseDur = if (open) 310f else 235f
        val velBoost = (abs(velocityY) / 3500f).coerceIn(0f, 0.45f)
        val durationMs = (baseDur * (0.45f + 0.55f * remaining) * (1f - velBoost)).toLong().coerceIn(135L, 320L)

        currentAnimator = ValueAnimator.ofFloat(startFrac, endFrac).apply {
            duration = durationMs
            interpolator = if (open) ShadeUi.emphasizedDecelerate else ShadeUi.standardDecelerate
            addUpdateListener { anim ->
                applyShadeFraction(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    panel.setLayerType(View.LAYER_TYPE_NONE, null)
                    shadeOpen = open
                    if (open) {
                        mainHandler.removeCallbacks(perAppPollRunnable)
                        mainHandler.postDelayed(perAppPollRunnable, 1200L)
                    } else {
                        mainHandler.removeCallbacks(perAppPollRunnable)
                        root.visibility = View.GONE
                        setShadeWindowActive(false)
                        barVisualContent?.alpha = 0f
                    }
                }

                override fun onAnimationCancel(animation: Animator) {
                    panel.setLayerType(View.LAYER_TYPE_NONE, null)
                }
            })
            start()
        }
    }

    private fun updateBarMetrics() {
        val now = Date()
        val timeStr = clockFormat.format(now)
        val dateStr = dateFormat.format(now)
        barClockText?.text = timeStr
        shadeClockText?.text = timeStr
        shadeDateText?.text = "• $dateStr"

        val bm = getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        val charging = bm.isCharging
        val ctx = secContext ?: this

        barBatteryText?.text = "$pct%"
        shadeHeaderBatteryText?.text = "$pct%"

        val batRes = if (charging) R.drawable.ic_battery_charging else R.drawable.ic_battery
        barBatteryIcon?.setImageDrawable(
            ctx.getDrawable(batRes)?.mutate()?.apply { setTint(Color.WHITE) }
        )
        shadeHeaderBatteryIcon?.setImageDrawable(
            ctx.getDrawable(batRes)?.mutate()?.apply { setTint(palette.textPrimary) }
        )

        val wifiOn = isWifiConnected()
        barWifiIcon?.setImageDrawable(
            ctx.getDrawable(if (wifiOn) R.drawable.ic_wifi else R.drawable.ic_wifi_off)
                ?.mutate()?.apply { setTint(if (wifiOn) Color.WHITE else Color.argb(140, 255, 255, 255)) }
        )
    }

    private fun isWifiConnected(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    override fun onMediaChanged(media: MediaInfo?) {
        mainHandler.post {
            mediaPlayerCard?.updateMedia(media)
        }
    }

    override fun onNotificationsChanged(items: List<NotifItem>) {
        mainHandler.post {
            val ctx = secContext ?: return@post

            // Prune stale local keys that were dismissed by the system or user
            val activeKeys = items.mapTo(HashSet()) { it.key }
            hiddenNotifKeys.retainAll(activeKeys)
            minimizedNotifKeys.retainAll(activeKeys)

            // Apply Display 2 local-only hiding / muting (Display 0 is never touched)
            val visibleItems = items.filter { it.key !in hiddenNotifKeys && it.pkg !in mutedPackages }
            val hiddenCount = (items.size - visibleItems.size) + mutedPackages.size

            // Update top status bar mini notification icons
            barNotifIconsRow?.let { iconRow ->
                iconRow.removeAllViews()
                val miniSz = ShadeUi.dp(ctx, 13f)
                val gap = ShadeUi.dp(ctx, 4f)
                visibleItems.take(5).forEach { item ->
                    val d = try {
                        item.smallIcon?.loadDrawable(ctx)?.mutate()
                    } catch (_: Throwable) {
                        null
                    }
                    if (d != null) {
                        d.setTint(Color.WHITE)
                        iconRow.addView(ImageView(ctx).apply {
                            setImageDrawable(d)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            layoutParams = LinearLayout.LayoutParams(miniSz, miniSz).apply {
                                marginEnd = gap
                            }
                        })
                    }
                }
                if (visibleItems.size > 5) {
                    iconRow.addView(TextView(ctx).apply {
                        text = "+${visibleItems.size - 5}"
                        textSize = 9.5f
                        setTextColor(Color.argb(210, 255, 255, 255))
                    })
                }
            }

            // Update notification count badge, Hidden pill & Clear All button
            if (visibleItems.isEmpty()) {
                notifCountBadge?.visibility = View.GONE
                clearAllBtn?.visibility = View.GONE
            } else {
                notifCountBadge?.visibility = View.VISIBLE
                notifCountBadge?.text = visibleItems.size.toString()
                clearAllBtn?.visibility = if (visibleItems.any { it.clearable }) View.VISIBLE else View.GONE
            }

            if (hiddenNotifKeys.isNotEmpty() || mutedPackages.isNotEmpty()) {
                val badgeCount = hiddenNotifKeys.size + mutedPackages.size
                hiddenNotifBtn?.text = "Hidden ($badgeCount)"
                hiddenNotifBtn?.visibility = View.VISIBLE
            } else {
                hiddenNotifBtn?.visibility = View.GONE
            }

            // Rebuild native Android 16 notification cards
            val container = notifListContainer ?: return@post
            container.removeAllViews()
            if (visibleItems.isEmpty()) {
                val emptyBox = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(palette.cardSurface)
                        cornerRadius = ShadeUi.dpF(ctx, 22f)
                        setStroke(ShadeUi.dp(ctx, 0.75f), palette.outlineSubtle)
                    }
                    setPadding(ShadeUi.dp(ctx, 20f), ShadeUi.dp(ctx, 36f), ShadeUi.dp(ctx, 20f), ShadeUi.dp(ctx, 36f))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                val bellSz = ShadeUi.dp(ctx, 40f)
                val bellWrap = FrameLayout(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(palette.tileInactiveBg)
                    }
                    layoutParams = LinearLayout.LayoutParams(bellSz, bellSz)
                }
                bellWrap.addView(ImageView(ctx).apply {
                    setImageDrawable(ctx.getDrawable(R.drawable.ic_notifications)?.mutate()?.apply {
                        setTint(palette.textSecondary)
                    })
                    val iz = ShadeUi.dp(ctx, 20f)
                    layoutParams = FrameLayout.LayoutParams(iz, iz, Gravity.CENTER)
                })
                emptyBox.addView(bellWrap)
                emptyBox.addView(TextView(ctx).apply {
                    text = if (hiddenCount > 0) "All notifications hidden" else "No notifications"
                    textSize = 13f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(palette.textPrimary)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = ShadeUi.dp(ctx, 10f) }
                })
                emptyBox.addView(TextView(ctx).apply {
                    text = if (hiddenCount > 0) "Tap Hidden above to restore" else "Swipe down anytime to check alerts"
                    textSize = 11f
                    setTextColor(palette.textSecondary)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = ShadeUi.dp(ctx, 3f) }
                })
                container.addView(emptyBox)
                return@post
            }

            visibleItems.forEach { item ->
                val card = NativeNotificationCard(
                    context = ctx,
                    item = item,
                    palette = palette,
                    minimized = item.key in minimizedNotifKeys,
                    onTapOpen = {
                        val launched = ShadeUi.sendPendingIntent(this, item.contentIntent, TARGET_DISPLAY_ID)
                        if (!launched) {
                            packageManager.getLaunchIntentForPackage(item.pkg)?.let {
                                launchActivityOnDisplay(it, TARGET_DISPLAY_ID)
                            }
                        }
                        if (item.autoCancel && item.clearable) {
                            SecNotificationListener.dismiss(item.key)
                        }
                        animateShadeTo(open = false, velocityY = 0f)
                    },
                    onToggleMinimize = { nowMinimized ->
                        if (nowMinimized) {
                            minimizedNotifKeys.add(item.key)
                        } else {
                            minimizedNotifKeys.remove(item.key)
                        }
                    },
                    onHideNotification = {
                        hiddenNotifKeys.add(item.key)
                        onNotificationsChanged(SecNotificationListener.latestItems)
                    },
                    onHideApp = {
                        mutedPackages.add(item.pkg)
                        saveMutedPackages()
                        onNotificationsChanged(SecNotificationListener.latestItems)
                        showToast("Hidden ${item.appName} on Bottom Screen")
                    },
                    onOpenAppSettings = {
                        val settingsIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, item.pkg)
                        }
                        launchActivityOnDisplay(settingsIntent, TARGET_DISPLAY_ID)
                        animateShadeTo(open = false, velocityY = 0f)
                    },
                    onActionClick = { action ->
                        ShadeUi.sendPendingIntent(this, action.intent, TARGET_DISPLAY_ID)
                    },
                    onDismiss = {
                        SecNotificationListener.dismiss(item.key)
                    }
                )
                container.addView(card)
            }
        }
    }

    private fun detachViews() {
        val wm = secWm ?: return
        barView?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        shadeRoot?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        barView = null
        shadeRoot = null
        miniPopupOverlay = null
        perAppSliders.clear()
        perAppListContainer = null
        perAppVolumeSection = null
    }
}
