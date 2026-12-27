package com.rpduo.secstatusbar

import android.accessibilityservice.AccessibilityService
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.max

/**
 * Minimal, rootless AccessibilityService used strictly on-demand when the user taps
 * Capture -> Upper Screen / Bottom Screen / Both Screens.
 *
 * Uses Android's official AccessibilityService.takeScreenshot(displayId) API (API 30+)
 * so capturing Display 0, Display 2, or both stitched together works without root or
 * per-session MediaProjection consent popups, and never reads or alters Display 0 UI.
 */
class SecScreenshotService : AccessibilityService() {

    enum class CaptureTarget { TOP, BOTTOM, BOTH }

    companion object {
        private const val TOP_DISPLAY_ID = Display.DEFAULT_DISPLAY
        private const val BOTTOM_DISPLAY_ID = SystemControls.TARGET_DISPLAY_ID

        @Volatile
        private var instanceRef: WeakReference<SecScreenshotService>? = null

        private val connectionListeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

        val isConnected: Boolean
            get() = instanceRef?.get() != null

        fun addConnectionListener(listener: (Boolean) -> Unit) {
            connectionListeners.add(listener)
        }

        fun removeConnectionListener(listener: (Boolean) -> Unit) {
            connectionListeners.remove(listener)
        }

        /**
         * Creates a TYPE_ACCESSIBILITY_OVERLAY context bound to Display 2.
         * TYPE_ACCESSIBILITY_OVERLAY sits above TYPE_APPLICATION_OVERLAY, TYPE_PRESENTATION,
         * and fullscreen/dual-screen games, and is never hidden by HIDE_NON_SYSTEM_OVERLAY_WINDOWS.
         */
        fun createDisplay2OverlayContext(display2: Display): Context? {
            val svc = instanceRef?.get() ?: return null
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    svc.createWindowContext(
                        display2,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        null
                    )
                } else {
                    svc.createDisplayContext(display2)
                }
            } catch (_: Throwable) {
                try {
                    svc.createDisplayContext(display2)
                } catch (_: Throwable) {
                    null
                }
            }
        }

        fun capture(target: CaptureTarget, onFinished: ((Boolean, String) -> Unit)? = null): Boolean {
            val svc = instanceRef?.get() ?: return false
            svc.performCapture(target, onFinished)
            return true
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val fileTimeFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        connectionListeners.forEach { it(true) }
    }

    override fun onDestroy() {
        instanceRef = null
        connectionListeners.forEach { it(false) }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally empty: we never inspect or intercept screen events.
    }

    override fun onInterrupt() {
        // No-op
    }

    private fun performCapture(target: CaptureTarget, onFinished: ((Boolean, String) -> Unit)?) {
        when (target) {
            CaptureTarget.TOP -> {
                captureSingleDisplay(TOP_DISPLAY_ID) { bmp ->
                    if (bmp != null) {
                        val saved = saveBitmapToGallery(bmp, "Top")
                        bmp.recycle()
                        notifyResult(saved != null, saved ?: "Failed to save Upper Screen screenshot", onFinished)
                    } else {
                        notifyResult(false, "Upper Screen capture failed", onFinished)
                    }
                }
            }
            CaptureTarget.BOTTOM -> {
                captureSingleDisplay(BOTTOM_DISPLAY_ID) { bmp ->
                    if (bmp != null) {
                        val saved = saveBitmapToGallery(bmp, "Bottom")
                        bmp.recycle()
                        notifyResult(saved != null, saved ?: "Failed to save Bottom Screen screenshot", onFinished)
                    } else {
                        notifyResult(false, "Bottom Screen capture failed", onFinished)
                    }
                }
            }
            CaptureTarget.BOTH -> {
                captureSingleDisplay(TOP_DISPLAY_ID) { topBmp ->
                    if (topBmp == null) {
                        notifyResult(false, "Upper Screen capture failed", onFinished)
                        return@captureSingleDisplay
                    }
                    // Android AccessibilityService.takeScreenshot enforces a 1000ms rate limit
                    // (ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT = 3) between consecutive captures.
                    mainHandler.postDelayed({
                        captureSingleDisplay(BOTTOM_DISPLAY_ID) { bottomBmp ->
                            if (bottomBmp == null) {
                                topBmp.recycle()
                                notifyResult(false, "Bottom Screen capture failed", onFinished)
                                return@captureSingleDisplay
                            }
                            val stitched = stitchTopAndBottom(topBmp, bottomBmp)
                            topBmp.recycle()
                            bottomBmp.recycle()
                            val saved = saveBitmapToGallery(stitched, "Both")
                            stitched.recycle()
                            notifyResult(saved != null, saved ?: "Failed to save Both Screens screenshot", onFinished)
                        }
                    }, 1050L)
                }
            }
        }
    }

    private fun captureSingleDisplay(displayId: Int, retriesLeft: Int = 1, callback: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(null)
            return
        }
        try {
            takeScreenshot(displayId, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val bmp = try {
                        val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                        val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                        soft
                    } catch (_: Throwable) {
                        null
                    } finally {
                        try {
                            screenshot.hardwareBuffer.close()
                        } catch (_: Throwable) {
                        }
                    }
                    callback(bmp)
                }

                override fun onFailure(errorCode: Int) {
                    if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && retriesLeft > 0) {
                        mainHandler.postDelayed({
                            captureSingleDisplay(displayId, retriesLeft - 1, callback)
                        }, 1050L)
                    } else {
                        callback(null)
                    }
                }
            })
        } catch (_: Throwable) {
            callback(null)
        }
    }

    /**
     * Stitches Upper Screen (top) and Bottom Screen (below) vertically, centered on a dark
     * obsidian canvas just like Retroid Pocket Duo's dual-screen screenshot layout.
     */
    private fun stitchTopAndBottom(top: Bitmap, bottom: Bitmap): Bitmap {
        val gap = 16
        val outW = max(top.width, bottom.width)
        val outH = top.height + gap + bottom.height
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.parseColor("#0D1016"))
        val topLeft = (outW - top.width) / 2f
        val bottomLeft = (outW - bottom.width) / 2f
        canvas.drawBitmap(top, topLeft, 0f, null)
        canvas.drawBitmap(bottom, bottomLeft, (top.height + gap).toFloat(), null)
        return out
    }

    private fun saveBitmapToGallery(bitmap: Bitmap, label: String): String? {
        return try {
            val fileName = "RPDuo_${label}_${fileTimeFormat.format(Date())}.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/Screenshots"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
            } ?: return null
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Saved Pictures/Screenshots/$fileName"
        } catch (_: Throwable) {
            null
        }
    }

    private fun notifyResult(ok: Boolean, msg: String, onFinished: ((Boolean, String) -> Unit)?) {
        mainHandler.post {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            onFinished?.invoke(ok, msg)
        }
    }
}
