package com.rpduo.secstatusbar

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
            text = "100% Rootless Android 16 Shade for Display 2 • v2.0.0"
            textSize = 12f
            setTextColor(palette.textSecondary)
        })
        headerRow.addView(titleCol)
        root.addView(headerRow)

        // Live Status Card
        statusText = TextView(this).apply {
            textSize = 12.5f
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
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(textColor)
                background = GradientDrawable().apply {
                    setColor(bgColor)
                    cornerRadius = ShadeUi.dpF(this@MainActivity, 16f)
                }
                val ph = ShadeUi.dp(this@MainActivity, 16f)
                val pv = ShadeUi.dp(this@MainActivity, 11f)
                setPadding(ph, pv, ph, pv)
                stateListAnimator = null
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    val m = ShadeUi.dp(this@MainActivity, 4.5f)
                    setMargins(0, m, 0, m)
                }
            }
        }

        fun makeRowButton(label: String, bg: Int, fg: Int, marginEndDp: Float, onClick: () -> Unit): Button {
            return Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 12f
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

        val guide = TextView(this).apply {
            text = "Rootless Setup (no root script needed):\n" +
                "1. Grant Overlay, Notification Access, and Modify Settings below.\n" +
                "2. Optional: Enable Screenshot Capture Service for Upper / Bottom / Both screenshots & DND Access for 1-tap DND.\n" +
                "3. Tap Start Bar — swipe down from the top of Display 2 anytime!"
            textSize = 12f
            setTextColor(palette.textSecondary)
            setPadding(ShadeUi.dp(this@MainActivity, 4f), 0, ShadeUi.dp(this@MainActivity, 4f), ShadeUi.dp(this@MainActivity, 8f))
        }
        root.addView(guide)

        // Permissions Row 1: Overlay + Notification Access
        val permRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                val m = ShadeUi.dp(this@MainActivity, 4f)
                setMargins(0, m, 0, m)
            }
        }
        permRow1.addView(makeRowButton("1. Overlay Permission", palette.tileActiveBg, palette.tileActiveIcon, 6f) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        })
        permRow1.addView(makeRowButton("2. Notification Access", palette.tileActiveBg, palette.tileActiveIcon, 0f) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        root.addView(permRow1)

        // Permissions Row 2: Modify System Settings + DND Access
        val permRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                val m = ShadeUi.dp(this@MainActivity, 4f)
                setMargins(0, m, 0, m)
            }
        }
        permRow2.addView(makeRowButton("3. Modify Settings", palette.tileInactiveBg, palette.textPrimary, 6f) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            )
        })
        permRow2.addView(makeRowButton("DND Access (Optional)", palette.tileInactiveBg, palette.textPrimary, 0f) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        })
        root.addView(permRow2)

        // Screenshot Accessibility Service button
        root.addView(
            makeButton(
                "Enable Screenshot Capture Service (Upper / Bottom / Both)",
                palette.tileInactiveBg,
                palette.textPrimary
            ) {
                Toast.makeText(
                    this,
                    "Turn on 'RP Duo Sec Screenshot' in Accessibility Settings",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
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
                val m = ShadeUi.dp(this@MainActivity, 6f)
                setMargins(0, m, 0, m)
            }
        }

        controlsRow.addView(makeRowButton("Start Bar", Color.parseColor("#2E7D32"), Color.WHITE, 6f) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Grant Overlay Permission first", Toast.LENGTH_LONG).show()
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
            sendBroadcast(Intent(SystemControls.ACTION_OPEN_SHADE).setPackage(packageName))
        })

        controlsRow.addView(makeRowButton("Stop Bar", Color.parseColor("#8E2A2A"), Color.WHITE, 0f) {
            stopService(Intent(this, SecStatusBarService::class.java))
            Toast.makeText(this, "Stopped secondary status bar", Toast.LENGTH_SHORT).show()
            window.decorView.postDelayed({ updateStatus() }, 300)
        })
        root.addView(controlsRow)

        root.addView(
            makeButton(
                "Send Test Notification (Tap / Hold to Minimize or Hide / Swipe)",
                palette.tileInactiveBg,
                palette.textPrimary
            ) {
                postTestNotification()
                Toast.makeText(
                    this,
                    "Test notification posted! Open Display 2 shade to test tap, hold, or swipe.",
                    Toast.LENGTH_LONG
                ).show()
            }
        )

        // Optional ADB tip for direct OEM hardware toggles
        root.addView(TextView(this).apply {
            text = "Optional 1-time ADB command for direct Fan / Perf / Refresh Rate / Bottom Volume:\n" +
                "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
            textSize = 11f
            setTextColor(palette.textSecondary)
            val p = ShadeUi.dp(this@MainActivity, 12f)
            setPadding(p, ShadeUi.dp(this@MainActivity, 8f), p, ShadeUi.dp(this@MainActivity, 8f))
            background = GradientDrawable().apply {
                setColor(palette.cardSurface)
                cornerRadius = ShadeUi.dpF(this@MainActivity, 14f)
                setStroke(ShadeUi.dp(this@MainActivity, 0.75f), palette.outlineSubtle)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = ShadeUi.dp(this@MainActivity, 8f)
            }
        })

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
                val ph = ShadeUi.dp(this@MainActivity, 12f)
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
        linksRow.addView(makeLinkPill("GitHub", "https://github.com/aziib/RetroidPocketDuoSecondScreenStatusBar", 6f))
        linksRow.addView(makeLinkPill("Sponsor", "https://github.com/sponsors/aziib", 6f))
        linksRow.addView(makeLinkPill("Ko-fi", "https://ko-fi.com/megaaziib", 0f))
        root.addView(linksRow)

        scroll.addView(root)
        setContentView(scroll)

        updateStatus()
        handleIncomingIntent(intent)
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
            .setContentText("Tap to open, hold to Minimize/Hide, or swipe left/right to dismiss.")
            .setStyle(
                Notification.BigTextStyle().bigText(
                    "Tap to open on Display 2, press and hold to Minimize, Hide, or Hide App (Display 2 only), or slide left/right to dismiss without root."
                )
            )
            .setContentIntent(tapPi)
            .addAction(openAction)
            .setAutoCancel(true)
            .build()
        nm.notify(notifId, notif)
    }

    private fun updateStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        val notifOk = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        )?.contains(packageName) == true
        val writeSettingsOk = Settings.System.canWrite(this)
        val dndOk = getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        val shotOk = SecScreenshotService.isConnected || SystemControls.isScreenshotServiceEnabled(this)
        val secureOk = SystemControls.hasWriteSecureSettings(this)
        val svcStr = if (SecStatusBarService.isRunning) "RUNNING" else "STOPPED"

        statusText.text =
            "Overlay permission : ${if (overlayOk) "GRANTED" else "MISSING"}\n" +
            "Notification access: ${if (notifOk) "GRANTED" else "MISSING"}\n" +
            "Modify settings    : ${if (writeSettingsOk) "GRANTED" else "MISSING"}\n" +
            "DND access         : ${if (dndOk) "GRANTED" else "Optional"}\n" +
            "Screenshot service : ${if (shotOk) "ENABLED" else "Optional"}\n" +
            "OEM secure toggles : ${if (secureOk) "GRANTED (direct)" else "Settings fallback"}\n" +
            "Display 2 bar      : $svcStr\n" +
            "Mode               : 100% Rootless • Display 2 (1280x960)"
    }
}
