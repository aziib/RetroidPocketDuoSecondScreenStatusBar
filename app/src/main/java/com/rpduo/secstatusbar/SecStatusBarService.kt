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
 * Native Android 16 Material You Status Bar & 4:3 Split Quick Settings + Notifications Shade
 * for the Retroid Pocket Duo secondary display (Display 2: 1280x960 @ 320dpi = 640dp x 480dp).
 */
class SecStatusBarService : Service(), SecNotificationListener.Listener {

    companion object {
        private const val CHANNEL_ID = "rpduo_sec_statusbar_min"
        private const val OLD_CHANNEL_ID = "rpduo_sec_statusbar"
        private const val NOTIF_ID = 1002
        private const val TARGET_DISPLAY_ID = 2
        private const val BAR_HEIGHT_DP = 24f // 48px @ 320dpi (matches NavigationBar2)
        const val EXTRA_OPEN_SHADE = "open_shade"

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("EEE, MMM d", Locale.getDefault())

    private var secContext: Context? = null
    private var secWm: WindowManager? = null
    private var secDisplayWidth = 1280
    private var secDisplayHeight = 960
    private var panelHeightPx = 880
    private lateinit var palette: ThemePalette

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
    private var shadeRootDot: View? = null

    // Quick Settings + Media Player + Brightness & Volume Sliders
    private var qsCardContainer: LinearLayout? = null
    private var qsCarousel: PagedQsCarousel? = null
    private var mediaPlayerCard: NativeMediaPlayerCard? = null
    private var topBrightnessSlider: PillBrightnessSlider? = null
    private var bottomBrightnessSlider: PillBrightnessSlider? = null
    private var topVolumeSlider: PillBrightnessSlider? = null
    private var bottomVolumeSlider: PillBrightnessSlider? = null
    private val tilesById = LinkedHashMap<String, CircledQsTileView>()

    // Notifications column
    private var notifCountBadge: TextView? = null
    private var clearAllBtn: TextView? = null
    private var notifListContainer: LinearLayout? = null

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
    private var stateAutoRotate = true
    private var stateDnd = false
    private var stateSoundOn = true
    private var stateKeepAwake = false
    private var stateNightLight = false
    private var stateBatterySaver = false
    private var stateAirplane = false
    private var stateFocusLock = false
    private var stateRootConnected = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateBarMetrics()
            mainHandler.postDelayed(this, 10_000L)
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
            when (intent?.action) {
                RootShell.ACTION_OPEN_SHADE -> {
                    mainHandler.post {
                        if (!shadeOpen) {
                            syncHardwareStatesAsync()
                            animateShadeTo(open = true, velocityY = 0f)
                        }
                    }
                }
                RootShell.ACTION_ROOT_READY -> {
                    mainHandler.post { syncHardwareStatesAsync() }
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
        RootShell.stageInternalDaemonScript(this)
        startForeground(NOTIF_ID, buildForegroundNotification())
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        registerReceiver(configReceiver, IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED))

        val triggerFilter = IntentFilter().apply {
            addAction(RootShell.ACTION_OPEN_SHADE)
            addAction(RootShell.ACTION_ROOT_READY)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(shadeTriggerReceiver, triggerFilter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(shadeTriggerReceiver, triggerFilter)
        }

        SecNotificationListener.addListener(this)
        attachToSecondaryDisplay()
        mainHandler.post(tickRunnable)
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacks(tickRunnable)
        cancelBarAutoHide()
        currentAnimator?.cancel()
        SecNotificationListener.removeListener(this)
        try { unregisterReceiver(batteryReceiver) } catch (_: Throwable) {}
        try { unregisterReceiver(configReceiver) } catch (_: Throwable) {}
        try { unregisterReceiver(shadeTriggerReceiver) } catch (_: Throwable) {}
        detachViews()
        bgExecutor.shutdownNow()
        super.onDestroy()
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

    private fun attachToSecondaryDisplay() {
        if (!Settings.canDrawOverlays(this)) return
        val display2 = findSecondaryDisplay() ?: return
        val ctx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            createWindowContext(display2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            createDisplayContext(display2)
        }
        val wm = ctx.getSystemService(WindowManager::class.java)
        val realSize = android.graphics.Point()
        @Suppress("DEPRECATION")
        display2.getRealSize(realSize)
        val mode = display2.mode
        secDisplayWidth = (realSize.x.takeIf { it > 0 } ?: mode.physicalWidth).coerceAtLeast(640)
        secDisplayHeight = (realSize.y.takeIf { it > 0 } ?: mode.physicalHeight).coerceAtLeast(480)
        panelHeightPx = (secDisplayHeight * 0.94f).roundToInt()
        secContext = ctx
        secWm = wm
        palette = ThemePalette.resolve(ctx)

        buildAndAddBar(ctx, wm)
        buildAndAddShade(ctx, wm)
        updateBarMetrics()
        syncHardwareStatesAsync()
        onNotificationsChanged(SecNotificationListener.latestItems)
        onMediaChanged(SecNotificationListener.latestMedia)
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
        shadeHeaderBatteryText?.setTextColor(palette.textSecondary)
        qsCarousel?.applyPalette(palette)
        mediaPlayerCard?.applyPalette(palette)
        bottomBrightnessSlider?.applyPalette(palette)
        topBrightnessSlider?.applyPalette(palette)
        topVolumeSlider?.applyPalette(palette)
        bottomVolumeSlider?.applyPalette(palette)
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
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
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
     * on our persistent Display 2 overlay windows, so the Bottom Screen brightness slider works
     * smoothly at 120fps even without the root bridge running.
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
        // Outer touch receiver stays transparent so closed screen is 100% clean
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

        // Subtle pill handle indicator at bottom center of status bar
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

        // Smooth 1:1 velocity-tracked pull-down gesture on Display 2 top edge
        var downY = 0f
        var dragging = false
        var vt: VelocityTracker? = null

        container.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    currentAnimator?.cancel()
                    cancelBarAutoHide()
                    downY = ev.rawY
                    dragging = true
                    isDraggingTopBar = true
                    vt?.recycle()
                    vt = VelocityTracker.obtain()
                    vt?.addMovement(ev)
                    // Reveal the horizontal status bar immediately when touching top edge to open
                    showTopBarBriefly(autoHideAfterMs = null)
                    // Non-blocking background sync so frame 0 has ZERO stutter
                    syncHardwareStatesAsync()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(ev)
                    if (dragging) {
                        val dy = (ev.rawY - downY).coerceAtLeast(0f)
                        if (dy > 8f) {
                            beginInteractiveDragIfNeeded()
                            val frac = (dy / panelHeightPx.toFloat()).coerceIn(0f, 1f)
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
                    val dy = ev.rawY - downY
                    dragging = false
                    isDraggingTopBar = false

                    val isQuickTap = dy < ShadeUi.dpF(ctx, 10f) && ev.actionMasked == MotionEvent.ACTION_UP
                    val shouldOpen = isQuickTap || vy > 700f || (vy > -400f && dy >= panelHeightPx * 0.18f)
                    if (shouldOpen) {
                        container.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        hideTopBarNow()
                        animateShadeTo(open = true, velocityY = vy)
                    } else {
                        animateShadeTo(open = false, velocityY = vy)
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

        // 1. Header Bar: Clock + Date on left; status + Settings/App circle buttons on right
        panel.addView(buildShadeHeader(ctx))

        // 2. 4:3 Split Body: Left = Swipable Circled QS + Pill Brightness Sliders, Right = Notifications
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

        // LEFT COLUMN (47.5% width): Quick Settings Paged Circles + Dual Brightness + Dual Volume Sliders
        val leftCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.475f).apply {
                marginEnd = ShadeUi.dp(ctx, 12f)
            }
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

        // Spacer gently balances sliders below Quick Settings
        leftCol.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
        })

        // Two Android 16 capsule brightness sliders (Top Screen above Bottom Screen)
        val sliderH = ShadeUi.dp(ctx, 34f)
        val topSlider = PillBrightnessSlider(
            ctx,
            label = "Top Screen",
            palette = palette,
            iconRes = R.drawable.ic_brightness,
            minValue = 0.02f
        ) { frac ->
            RootShell.setPanelBacklight(0, frac, this)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, sliderH).apply {
                topMargin = ShadeUi.dp(ctx, 6f)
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
            RootShell.setPanelBacklight(1, frac, this)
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

        splitBody.addView(leftCol)

        // RIGHT COLUMN (52.5% width): Upper Media Player Card (auto-hidden when idle) + Native Notifications
        val rightCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.525f)
        }

        // Media Player Card on UPPER RIGHT above Notifications — hides automatically when no music plays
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

        // Start NOT_TOUCHABLE and without blur so hidden shade has zero overhead or Display 0 impact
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

        // Root bridge live indicator pill (tapping opens MainActivity setup)
        val rootPill = LinearLayout(ctx).apply {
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
        val dotSz = ShadeUi.dp(ctx, 7f)
        shadeRootDot = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FFAB91"))
            }
            layoutParams = LinearLayout.LayoutParams(dotSz, dotSz).apply {
                marginEnd = ShadeUi.dp(ctx, 6f)
            }
        }
        rootPill.addView(shadeRootDot)
        shadeHeaderBatteryText = TextView(ctx).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.textPrimary)
        }
        rootPill.addView(shadeHeaderBatteryText)
        header.addView(rootPill)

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

    @SuppressLint("ClickableViewAccessibility")
    private fun buildBottomHandle(ctx: Context): FrameLayout {
        val handlePill = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(Color.argb(140, Color.red(palette.textSecondary), Color.green(palette.textSecondary), Color.blue(palette.textSecondary)))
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
            // === PAGE 1 (8 Circled Icons) ===
            CircledQsTileView(ctx, "wifi", R.drawable.ic_wifi, "Wi-Fi", "On", stateWifi, palette) { t ->
                val nextWifi = !stateWifi
                stateWifi = nextWifi
                t.updateState(
                    isActive = nextWifi,
                    newSubtitle = if (nextWifi) "On" else "Off",
                    newIconRes = if (nextWifi) R.drawable.ic_wifi else R.drawable.ic_wifi_off
                )
                RootShell.sendBridgeCommandAsync("WIFI ${if (nextWifi) "enable" else "disable"}") { res ->
                    if (res.isFailure) {
                        // Legacy non-root fallback attempt
                        var ok = false
                        try {
                            @Suppress("DEPRECATION")
                            ok = applicationContext.getSystemService(WifiManager::class.java)
                                ?.setWifiEnabled(nextWifi) == true
                        } catch (_: Throwable) {
                        }
                        if (!ok) {
                            showToast("Run rpduo_sec_statusbar.sh as Root in Handheld Settings for 1-tap Wi-Fi")
                        }
                    }
                    mainHandler.postDelayed({ syncHardwareStatesAsync() }, 650L)
                }
            },
            CircledQsTileView(ctx, "bt", R.drawable.ic_bluetooth, "Bluetooth", "Off", stateBt, palette) { t ->
                val nextBt = !stateBt
                stateBt = nextBt
                t.updateState(isActive = nextBt, newSubtitle = if (nextBt) "On" else "Off")
                RootShell.sendBridgeCommandAsync("BT ${if (nextBt) "enable" else "disable"}") { res ->
                    if (res.isFailure) {
                        var ok = false
                        try {
                            val adapter = getSystemService(BluetoothManager::class.java)?.adapter
                            @Suppress("DEPRECATION", "MissingPermission")
                            ok = if (nextBt) adapter?.enable() == true else adapter?.disable() == true
                        } catch (_: Throwable) {
                        }
                        if (!ok) {
                            showToast("Run rpduo_sec_statusbar.sh as Root in Handheld Settings for 1-tap Bluetooth")
                        }
                    }
                    mainHandler.postDelayed({ syncHardwareStatesAsync() }, 650L)
                }
            },
            CircledQsTileView(ctx, "refresh", R.drawable.ic_refresh, "Refresh", "120Hz", stateRefresh120, palette) { t ->
                val next120 = !stateRefresh120
                val hz = if (next120) 120 else 60
                val wrote = RootShell.setRefreshRate(hz, this)
                if (stateRootConnected || wrote) {
                    stateRefresh120 = next120
                    t.updateState(isActive = stateRefresh120, newSubtitle = "${hz}Hz")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    showToast("Run root script for 1-tap Refresh Rate (opening Display Settings)")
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
                val wrote = RootShell.setFanMode(nextMode, this)
                if (stateRootConnected || wrote) {
                    stateFanMode = nextMode
                    t.updateState(isActive = stateFanMode != 0, newSubtitle = fanShortLabel(stateFanMode))
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    showToast("Run root script for 1-tap Fan Mode (opening Handheld Settings)")
                    RootShell.openHandheldSettings(this)
                }
            },
            CircledQsTileView(ctx, "perf", R.drawable.ic_speed, "Perf", perfShortLabel(statePerfMode), statePerfMode != 0, palette) { t ->
                val nextMode = (statePerfMode + 1) % 3
                val wrote = RootShell.setPerformanceMode(nextMode, this)
                if (stateRootConnected || wrote) {
                    statePerfMode = nextMode
                    t.updateState(isActive = statePerfMode != 0, newSubtitle = perfShortLabel(statePerfMode))
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    showToast("Run root script for 1-tap Performance Mode (opening Handheld Settings)")
                    RootShell.openHandheldSettings(this)
                }
            },
            CircledQsTileView(ctx, "rotate", R.drawable.ic_rotation, "Rotate", "Auto", stateAutoRotate, palette) { t ->
                stateAutoRotate = !stateAutoRotate
                RootShell.setAutoRotate(stateAutoRotate, this)
                t.updateState(isActive = stateAutoRotate, newSubtitle = if (stateAutoRotate) "Auto" else "Locked")
            },
            CircledQsTileView(ctx, "dnd", R.drawable.ic_dnd, "DND", "Off", stateDnd, palette) { t ->
                val nm = getSystemService(NotificationManager::class.java)
                when {
                    stateRootConnected -> {
                        stateDnd = !stateDnd
                        RootShell.setDoNotDisturb(stateDnd)
                        t.updateState(isActive = stateDnd, newSubtitle = if (stateDnd) "On" else "Off")
                    }
                    nm.isNotificationPolicyAccessGranted -> {
                        stateDnd = !stateDnd
                        nm.setInterruptionFilter(
                            if (stateDnd) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                            else NotificationManager.INTERRUPTION_FILTER_ALL
                        )
                        t.updateState(isActive = stateDnd, newSubtitle = if (stateDnd) "On" else "Off")
                    }
                    else -> {
                        animateShadeTo(open = false, velocityY = 0f)
                        launchActivityOnDisplay(
                            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
                            TARGET_DISPLAY_ID
                        )
                    }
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

            // === PAGE 2 (Swipe right for 8 more Circled Icons!) ===
            CircledQsTileView(ctx, "awake", R.drawable.ic_keep_awake, "Awake", "Off", stateKeepAwake, palette) { t ->
                val next = !stateKeepAwake
                val wrote = RootShell.setKeepScreenOn(next, this)
                if (stateRootConnected || wrote) {
                    stateKeepAwake = next
                    t.updateState(isActive = stateKeepAwake, newSubtitle = if (stateKeepAwake) "On" else "Off")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    showToast("Run root script for 1-tap Keep Awake (opening Handheld Settings)")
                    RootShell.openHandheldSettings(this)
                }
            },
            CircledQsTileView(ctx, "night", R.drawable.ic_night_light, "Night", "Off", stateNightLight, palette) { t ->
                val next = !stateNightLight
                val wrote = RootShell.setNightLight(next, this)
                if (stateRootConnected || wrote) {
                    stateNightLight = next
                    t.updateState(isActive = stateNightLight, newSubtitle = if (stateNightLight) "On" else "Off")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    launchActivityOnDisplay(Intent(Settings.ACTION_NIGHT_DISPLAY_SETTINGS), TARGET_DISPLAY_ID)
                }
            },
            CircledQsTileView(ctx, "saver", R.drawable.ic_battery_saver, "Saver", "Off", stateBatterySaver, palette) { t ->
                val next = !stateBatterySaver
                val wrote = RootShell.setBatterySaver(next, this)
                if (stateRootConnected || wrote) {
                    stateBatterySaver = next
                    t.updateState(isActive = stateBatterySaver, newSubtitle = if (stateBatterySaver) "On" else "Off")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    launchActivityOnDisplay(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS), TARGET_DISPLAY_ID)
                }
            },
            CircledQsTileView(ctx, "airplane", R.drawable.ic_airplane, "Airplane", "Off", stateAirplane, palette) { t ->
                if (stateRootConnected) {
                    stateAirplane = !stateAirplane
                    RootShell.setAirplaneMode(stateAirplane)
                    t.updateState(isActive = stateAirplane, newSubtitle = if (stateAirplane) "On" else "Off")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    launchActivityOnDisplay(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS), TARGET_DISPLAY_ID)
                }
            },
            CircledQsTileView(ctx, "focus", R.drawable.ic_focus_lock, "Focus", "Off", stateFocusLock, palette) { t ->
                val next = !stateFocusLock
                val wrote = RootShell.setFocusLock(next, this)
                if (stateRootConnected || wrote) {
                    stateFocusLock = next
                    t.updateState(isActive = stateFocusLock, newSubtitle = if (stateFocusLock) "Locked" else "Off")
                } else {
                    animateShadeTo(open = false, velocityY = 0f)
                    showToast("Run root script for 1-tap Focus Lock (opening Handheld Settings)")
                    RootShell.openHandheldSettings(this)
                }
            },
            CircledQsTileView(ctx, "shot", R.drawable.ic_screenshot, "Capture", "Screen", false, palette) {
                animateShadeTo(open = false, velocityY = 0f)
                if (stateRootConnected) {
                    mainHandler.postDelayed({
                        RootShell.takeScreenshot()
                        showToast("Saved Display 2 screenshot")
                    }, 300L)
                } else {
                    showToast("Run root script via Handheld Settings to capture Display 2")
                }
            },
            CircledQsTileView(ctx, "topshade", R.drawable.ic_top_shade, "Top Bar", "Open", false, palette) {
                animateShadeTo(open = false, velocityY = 0f)
                if (stateRootConnected) {
                    RootShell.openSystemShade(quickSettings = false)
                } else {
                    showToast("Run root script via Handheld Settings to open Top Bar remotely")
                }
            },
            CircledQsTileView(ctx, "handheld", R.drawable.ic_settings, "Handheld", "Settings", false, palette) {
                animateShadeTo(open = false, velocityY = 0f)
                RootShell.openHandheldSettings(this)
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
        val isHp = isHeadphonesOutputActive()
        RootShell.setSecondaryVolume(this, level, maxVol, isHp)
    }

    /**
     * Reads all hardware/sysfs/settings state on a background thread so opening
     * the shade never drops a single frame on Display 2's 120Hz panel.
     */
    private fun syncHardwareStatesAsync() {
        bgExecutor.execute {
            val bottomBright = RootShell.readPanelBacklight(1)
            val topBright = RootShell.readPanelBacklight(0)
            val am = getSystemService(AudioManager::class.java)
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val topVol = try {
                am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat()
            } catch (_: Throwable) {
                0.5f
            }
            val isHp = isHeadphonesOutputActive()
            val bottomVol = RootShell.readSecondaryVolume(this, maxVol, isHp).toFloat() / maxVol.toFloat()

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
            val bridgeOk = RootShell.sendBridgeCommand("PING").getOrNull()?.contains("PONG") == true

            mainHandler.post {
                stateWifi = wifi
                stateBt = bt
                stateRefresh120 = peakHz >= 90f
                stateFanMode = fan
                statePerfMode = perf
                stateAutoRotate = rot
                stateDnd = dnd
                stateSoundOn = soundOn
                stateKeepAwake = awake
                stateNightLight = night
                stateBatterySaver = saver
                stateAirplane = airplane
                stateFocusLock = focus
                stateRootConnected = bridgeOk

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

                (shadeRootDot?.background as? GradientDrawable)?.setColor(
                    Color.parseColor(if (stateRootConnected) "#81C784" else "#FFAB91")
                )
                barBtIcon?.visibility = if (stateBt) View.VISIBLE else View.GONE
            }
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
        // Smooth Android 16 reveal; top horizontal bar stays hidden once shade is open/closed
        panel.alpha = 0.65f + 0.35f * f
        scrim.alpha = f
        barVisualContent?.let { visual ->
            if (isDraggingTopBar) {
                visual.animate().cancel()
                // Visible only while pulling down from top edge, then crossfades into the shade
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
                    if (!open) {
                        root.visibility = View.GONE
                        setShadeWindowActive(false)
                        // Auto-disappear the horizontal top status bar when shade closes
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
        shadeHeaderBatteryText?.text = if (stateRootConnected) "Root • $pct%" else "$pct%"

        barBatteryIcon?.setImageDrawable(
            ctx.getDrawable(if (charging) R.drawable.ic_battery_charging else R.drawable.ic_battery)
                ?.mutate()?.apply { setTint(Color.WHITE) }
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

            // Update top status bar mini notification icons
            barNotifIconsRow?.let { iconRow ->
                iconRow.removeAllViews()
                val miniSz = ShadeUi.dp(ctx, 13f)
                val gap = ShadeUi.dp(ctx, 4f)
                items.take(5).forEach { item ->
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
                if (items.size > 5) {
                    iconRow.addView(TextView(ctx).apply {
                        text = "+${items.size - 5}"
                        textSize = 9.5f
                        setTextColor(Color.argb(210, 255, 255, 255))
                    })
                }
            }

            // Update notification count badge & Clear All button
            if (items.isEmpty()) {
                notifCountBadge?.visibility = View.GONE
                clearAllBtn?.visibility = View.GONE
            } else {
                notifCountBadge?.visibility = View.VISIBLE
                notifCountBadge?.text = items.size.toString()
                clearAllBtn?.visibility = if (items.any { it.clearable }) View.VISIBLE else View.GONE
            }

            // Rebuild native Android 16 notification cards
            val container = notifListContainer ?: return@post
            container.removeAllViews()
            if (items.isEmpty()) {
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
                    text = "No notifications"
                    textSize = 13f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(palette.textPrimary)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = ShadeUi.dp(ctx, 10f) }
                })
                emptyBox.addView(TextView(ctx).apply {
                    text = "Swipe down anytime to check alerts"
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

            items.forEach { item ->
                val card = NativeNotificationCard(
                    context = ctx,
                    item = item,
                    palette = palette,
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
                    onOpenTopScreen = {
                        val launched = ShadeUi.sendPendingIntent(this, item.contentIntent, Display.DEFAULT_DISPLAY)
                        if (!launched) {
                            packageManager.getLaunchIntentForPackage(item.pkg)?.let {
                                launchActivityOnDisplay(it, Display.DEFAULT_DISPLAY)
                            }
                        }
                        if (item.autoCancel && item.clearable) {
                            SecNotificationListener.dismiss(item.key)
                        }
                        animateShadeTo(open = false, velocityY = 0f)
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
    }
}
