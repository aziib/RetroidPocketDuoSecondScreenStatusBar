package com.rpduo.secstatusbar

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TEST_CHANNEL_ID = "rpduo_test_notifications"
        private const val EXTRA_FROM_TEST_NOTIF = "from_test_notif"
        private var testNotifSeq = 2000
    }

    private lateinit var statusText: TextView
    private var lastExportPath: String? = null
    private var bridgeConnected: Boolean? = null

    private val rootReadyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == RootShell.ACTION_ROOT_READY) {
                Toast.makeText(
                    this@MainActivity,
                    "Root script connected! Display 2 status bar is ready.",
                    Toast.LENGTH_LONG
                ).show()
                updateStatus()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RootShell.stageInternalDaemonScript(this)

        val palette = ThemePalette.resolve(this)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(if (palette.isDark) Color.parseColor("#0F1218") else Color.parseColor("#F5F7FA"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val padH = ShadeUi.dp(this@MainActivity, 24f)
            val padV = ShadeUi.dp(this@MainActivity, 20f)
            setPadding(padH, padV, padH, padV)
        }

        // Brand Header with App Icon + Title + Subtitle
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = ShadeUi.dp(this@MainActivity, 16f)
            }
        }

        val iconSz = ShadeUi.dp(this, 56f)
        headerRow.addView(ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(iconSz, iconSz).apply {
                marginEnd = ShadeUi.dp(this@MainActivity, 14f)
            }
        })

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "RP Duo Sec StatusBar"
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(palette.textPrimary)
        })
        titleCol.addView(TextView(this).apply {
            text = "Android 16 Split Shade for Display 2 • v1.0.4"
            textSize = 12f
            setTextColor(palette.textSecondary)
        })
        headerRow.addView(titleCol)
        root.addView(headerRow)

        // Live Status Card
        statusText = TextView(this).apply {
            textSize = 13f
            setLineSpacing(ShadeUi.dpF(this@MainActivity, 3f), 1f)
            gravity = Gravity.START
            setTextColor(palette.textPrimary)
            val ph = ShadeUi.dp(this@MainActivity, 16f)
            val pv = ShadeUi.dp(this@MainActivity, 14f)
            setPadding(ph, pv, ph, pv)
            background = GradientDrawable().apply {
                setColor(palette.cardSurface)
                cornerRadius = ShadeUi.dpF(this@MainActivity, 20f)
                setStroke(ShadeUi.dp(this@MainActivity, 0.75f), palette.outlineSubtle)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = ShadeUi.dp(this@MainActivity, 14f)
            }
        }
        root.addView(statusText)

        fun makeButton(label: String, bgColor: Int, textColor: Int, onClick: () -> Unit): Button {
            return Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 13.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(textColor)
                background = GradientDrawable().apply {
                    setColor(bgColor)
                    cornerRadius = ShadeUi.dpF(this@MainActivity, 16f)
                }
                val ph = ShadeUi.dp(this@MainActivity, 16f)
                val pv = ShadeUi.dp(this@MainActivity, 12f)
                setPadding(ph, pv, ph, pv)
                stateListAnimator = null
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    val m = ShadeUi.dp(this@MainActivity, 5f)
                    setMargins(0, m, 0, m)
                }
            }
        }

        val guide = TextView(this).apply {
            text = "Setup via Retroid Handheld Settings:\n" +
                "1. Tap the primary button below to export the script to Download/rpduo_sec_statusbar.sh and open Handheld Settings.\n" +
                "2. Open Advanced → Run script as Root → pick Download/rpduo_sec_statusbar.sh.\n" +
                "3. Permissions, the root bridge, top-edge swipe watcher, and Display 2 shade start automatically."
            textSize = 12f
            setTextColor(palette.textSecondary)
            setPadding(ShadeUi.dp(this@MainActivity, 4f), 0, ShadeUi.dp(this@MainActivity, 4f), ShadeUi.dp(this@MainActivity, 10f))
        }
        root.addView(guide)

        root.addView(
            makeButton(
                "1. Save Script & Open Handheld Settings (Run as Root)",
                palette.tileActiveBg,
                palette.tileActiveIcon
            ) {
                val exportRes = RootShell.exportScriptToDownloads(this)
                exportRes.onSuccess { path ->
                    lastExportPath = path
                    Toast.makeText(
                        this,
                        "Saved $path — go to Advanced → Run script as Root",
                        Toast.LENGTH_LONG
                    ).show()
                    if (!RootShell.openHandheldSettings(this)) {
                        Toast.makeText(this, "Could not open Handheld Settings", Toast.LENGTH_SHORT).show()
                    }
                }.onFailure { err ->
                    Toast.makeText(this, "Failed to save script: ${err.message}", Toast.LENGTH_LONG).show()
                }
                updateStatus()
            }
        )

        // Start / Test / Stop action row
        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                val m = ShadeUi.dp(this@MainActivity, 5f)
                setMargins(0, m, 0, m)
            }
        }

        fun makeRowButton(label: String, bg: Int, fg: Int, marginEndDp: Float, onClick: () -> Unit): Button {
            return Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 12.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(fg)
                background = GradientDrawable().apply {
                    setColor(bg)
                    cornerRadius = ShadeUi.dpF(this@MainActivity, 15f)
                }
                stateListAnimator = null
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = ShadeUi.dp(this@MainActivity, marginEndDp)
                }
            }
        }

        controlsRow.addView(makeRowButton("Start Bar", Color.parseColor("#2E7D32"), Color.WHITE, 6f) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Grant overlay permission first", Toast.LENGTH_LONG).show()
                return@makeRowButton
            }
            startForegroundService(Intent(this, SecStatusBarService::class.java))
            Toast.makeText(this, "Started Display 2 status bar", Toast.LENGTH_SHORT).show()
            window.decorView.postDelayed({ updateStatus() }, 400)
        })

        controlsRow.addView(makeRowButton("Test Shade", palette.tileInactiveBg, palette.textPrimary, 6f) {
            if (!SecStatusBarService.isRunning) {
                Toast.makeText(this, "Start Display 2 Status Bar first", Toast.LENGTH_SHORT).show()
                return@makeRowButton
            }
            sendBroadcast(Intent(RootShell.ACTION_OPEN_SHADE).setPackage(packageName))
        })

        controlsRow.addView(makeRowButton("Stop Bar", Color.parseColor("#8E2A2A"), Color.WHITE, 0f) {
            stopService(Intent(this, SecStatusBarService::class.java))
            Toast.makeText(this, "Stopped secondary status bar", Toast.LENGTH_SHORT).show()
            window.decorView.postDelayed({ updateStatus() }, 300)
        })
        root.addView(controlsRow)

        root.addView(makeButton("Send Test Notification (Tap / Hold / Swipe Left or Right)", palette.tileInactiveBg, palette.textPrimary) {
            postTestNotification()
            Toast.makeText(this, "Test notification posted! Open Display 2 shade to tap, hold, or swipe it.", Toast.LENGTH_LONG).show()
        })

        root.addView(makeButton("Save / Update Script Only (Download/rpduo_sec_statusbar.sh)", palette.tileInactiveBg, palette.textPrimary) {
            val exportRes = RootShell.exportScriptToDownloads(this)
            exportRes.onSuccess { path ->
                lastExportPath = path
                Toast.makeText(this, "Saved to $path", Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(this, "Save failed: ${err.message}", Toast.LENGTH_LONG).show()
            }
            updateStatus()
        })

        // Manual fallback row
        val manualRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                val m = ShadeUi.dp(this@MainActivity, 5f)
                setMargins(0, m, 0, m)
            }
        }
        manualRow.addView(makeRowButton("Overlay Permission", palette.cardSurface, palette.textSecondary, 6f) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        })
        manualRow.addView(makeRowButton("Notification Access", palette.cardSurface, palette.textSecondary, 0f) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        root.addView(manualRow)

        // Support / Links Footer
        val linksRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = ShadeUi.dp(this@MainActivity, 14f)
            }
        }
        fun makeLinkPill(label: String, url: String, marginEndDp: Float): TextView {
            return TextView(this).apply {
                text = label
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(palette.textSecondary)
                background = GradientDrawable().apply {
                    setColor(palette.cardSurface)
                    cornerRadius = ShadeUi.dpF(this@MainActivity, 14f)
                    setStroke(ShadeUi.dp(this@MainActivity, 0.75f), palette.outlineSubtle)
                }
                val ph = ShadeUi.dp(this@MainActivity, 14f)
                val pv = ShadeUi.dp(this@MainActivity, 7f)
                setPadding(ph, pv, ph, pv)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = ShadeUi.dp(this@MainActivity, marginEndDp)
                }
                setOnClickListener {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        linksRow.addView(makeLinkPill("GitHub Repo", "https://github.com/aziib/RetroidPocketDuoSecondScreenStatusBar", 8f))
        linksRow.addView(makeLinkPill("Support on Ko-fi", "https://ko-fi.com/megaaziib", 0f))
        root.addView(linksRow)

        scroll.addView(root)
        setContentView(scroll)

        val filter = IntentFilter(RootShell.ACTION_ROOT_READY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(rootReadyReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(rootReadyReceiver, filter)
        }

        updateStatus()
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(rootReadyReceiver)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_FROM_TEST_NOTIF, false) == true) {
            intent.removeExtra(EXTRA_FROM_TEST_NOTIF)
            Toast.makeText(this, "Notification clicked successfully!", Toast.LENGTH_LONG).show()
        }
        if (intent?.getBooleanExtra("post_test_notif", false) == true) {
            intent.removeExtra("post_test_notif")
            postTestNotification()
        }
    }

    private fun postTestNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(TEST_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    TEST_CHANNEL_ID,
                    "Test Notifications",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Interactive test notifications for Display 2 shade verification"
                }
            )
        }
        val notifId = ++testNotifSeq
        val tapIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_FROM_TEST_NOTIF, true)
        }
        val tapPi = PendingIntent.getActivity(
            this,
            notifId,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openAction = Notification.Action.Builder(
            null,
            "Open App",
            tapPi
        ).build()

        val notif = Notification.Builder(this, TEST_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notifications)
            .setContentTitle("Test Notification #${notifId - 2000}")
            .setContentText("Tap to open, hold for options, or swipe left/right to dismiss.")
            .setStyle(
                Notification.BigTextStyle().bigText(
                    "Tap to open RP Duo Sec StatusBar on Display 2, press and hold to reveal Top Screen / App Info / Dismiss options, or slide left/right to dismiss smoothly."
                )
            )
            .setContentIntent(tapPi)
            .addAction(openAction)
            .setAutoCancel(true)
            .build()
        nm.notify(notifId, notif)
    }

    private fun updateStatus() {
        renderStatusText()
        RootShell.pingBridgeAsync { ok ->
            runOnUiThread {
                bridgeConnected = ok
                renderStatusText()
            }
        }
    }

    private fun renderStatusText() {
        val overlayOk = Settings.canDrawOverlays(this)
        val notifOk = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        )?.contains(packageName) == true
        val bridgeStr = when (bridgeConnected) {
            true -> "CONNECTED (127.0.0.1:${RootShell.BRIDGE_PORT})"
            false -> "NOT RUNNING"
            null -> "checking..."
        }
        val svcStr = if (SecStatusBarService.isRunning) "RUNNING" else "STOPPED"
        val scriptLine = lastExportPath?.let { "\nScript saved      : $it" } ?: ""
        statusText.text =
            "Overlay permission : ${if (overlayOk) "GRANTED" else "MISSING"}\n" +
            "Notification access: ${if (notifOk) "GRANTED" else "MISSING"}\n" +
            "Root bridge daemon : $bridgeStr\n" +
            "Display 2 bar      : $svcStr\n" +
            "Target             : Display 2 (1280x960 @ 320dpi)$scriptLine"
    }
}
