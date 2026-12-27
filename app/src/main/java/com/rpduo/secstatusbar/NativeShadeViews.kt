package com.rpduo.secstatusbar

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Shared density & animation helpers for Display 2 (320dpi = 2.0x).
 */
internal object ShadeUi {
    // Material 3 Emphasized Decelerate curve for butter-smooth Android 16 motion
    val emphasizedDecelerate = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
    val standardDecelerate = PathInterpolator(0f, 0f, 0f, 1f)

    fun dp(ctx: Context, value: Float): Int =
        (value * ctx.resources.displayMetrics.density).roundToInt()

    fun dpF(ctx: Context, value: Float): Float =
        value * ctx.resources.displayMetrics.density

    fun relativeTime(postTimeMs: Long): String {
        val diffSec = ((System.currentTimeMillis() - postTimeMs) / 1000L).coerceAtLeast(0L)
        return when {
            diffSec < 60 -> "now"
            diffSec < 3600 -> "${diffSec / 60}m"
            diffSec < 86400 -> "${diffSec / 3600}h"
            else -> "${diffSec / 86400}d"
        }
    }
}

/**
 * Native Android 15/16 thick capsule brightness slider with sun icon, label,
 * percentage readout, smooth 1:1 touch dragging, and dynamic theme colors.
 */
class PillBrightnessSlider(
    context: Context,
    private val label: String,
    private var palette: ThemePalette,
    private val onProgressChanged: (Float) -> Unit
) : View(context) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val pctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.RIGHT
    }

    private val clipPath = Path()
    private val boundsRect = RectF()
    private val fillRect = RectF()
    private val sunDrawable: Drawable? = context.getDrawable(R.drawable.ic_brightness)?.mutate()

    private var progress: Float = 0.5f // 0.02f..1.0f
    private var lastDispatchMs = 0L
    private var isDragging = false

    init {
        applyPalette(palette)
        isClickable = true
    }

    fun applyPalette(newPalette: ThemePalette) {
        palette = newPalette
        trackPaint.color = palette.sliderTrackBg
        fillPaint.color = palette.sliderFillBg
        labelPaint.textSize = ShadeUi.dpF(context, 11.5f)
        pctPaint.textSize = ShadeUi.dpF(context, 11f)
        invalidate()
    }

    fun setProgress(value: Float, animate: Boolean = false) {
        if (isDragging) return
        val target = value.coerceIn(0.02f, 1.0f)
        if (!animate) {
            progress = target
            invalidate()
        } else {
            ValueAnimator.ofFloat(progress, target).apply {
                duration = 180L
                interpolator = ShadeUi.standardDecelerate
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredH = ShadeUi.dp(context, 32f)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = resolveSize(desiredH, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = h / 2f
        boundsRect.set(0f, 0f, w, h)

        clipPath.reset()
        clipPath.addRoundRect(boundsRect, radius, radius, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(clipPath)

        // Track background
        canvas.drawRoundRect(boundsRect, radius, radius, trackPaint)

        // Active accent fill pill (ensure minimum circle width so icon stays inside nicely)
        val minFillW = h
        val fillW = minFillW + (w - minFillW) * ((progress - 0.02f) / 0.98f).coerceIn(0f, 1f)
        fillRect.set(0f, 0f, fillW, h)
        canvas.drawRoundRect(fillRect, radius, radius, fillPaint)

        // Sun icon inside left end of filled capsule
        val iconSize = ShadeUi.dp(context, 18f)
        val iconLeft = ((h - iconSize) / 2f).roundToInt()
        val iconTop = ((h - iconSize) / 2f).roundToInt()
        sunDrawable?.let { d ->
            d.setTint(palette.sliderIconOnFill)
            d.setBounds(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize)
            d.draw(canvas)
        }

        // Label text (switches contrast depending on fill coverage)
        val textX = h + ShadeUi.dpF(context, 2f)
        val textBaseline = h / 2f - (labelPaint.descent() + labelPaint.ascent()) / 2f
        val labelMidX = textX + labelPaint.measureText(label) * 0.45f
        labelPaint.color = if (fillW > labelMidX) palette.sliderIconOnFill else palette.sliderIconOnTrack
        canvas.drawText(label, textX, textBaseline, labelPaint)

        // Percentage readout on right
        val pctStr = "${(progress * 100f).roundToInt()}%"
        val pctX = w - ShadeUi.dpF(context, 12f)
        pctPaint.color = if (fillW > w - ShadeUi.dpF(context, 34f)) {
            palette.sliderIconOnFill
        } else {
            palette.textSecondary
        }
        canvas.drawText(pctStr, pctX, textBaseline, pctPaint)

        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                updateFromTouchX(event.x, w, h, force = true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                updateFromTouchX(event.x, w, h, force = false)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                updateFromTouchX(event.x, w, h, force = true)
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromTouchX(x: Float, w: Float, h: Float, force: Boolean) {
        val usableW = (w - h).coerceAtLeast(1f)
        val frac = ((x - h * 0.5f) / usableW).coerceIn(0f, 1f)
        val next = (0.02f + frac * 0.98f).coerceIn(0.02f, 1.0f)
        if (abs(next - progress) > 0.002f || force) {
            progress = next
            invalidate()
            val now = System.currentTimeMillis()
            if (force || now - lastDispatchMs >= 35L) {
                lastDispatchMs = now
                onProgressChanged(progress)
            }
        }
    }
}

/**
 * Native Android 16 circled Quick Settings tile:
 * Circular icon container (morphs smoothly to accent-filled circle/squircle when active),
 * crisp Material vector icon, and compact label + state underneath.
 */
class CircledQsTileView(
    context: Context,
    val id: String,
    private var iconRes: Int,
    private var title: String,
    private var subtitle: String = "",
    private var active: Boolean = false,
    private var palette: ThemePalette,
    private val onClick: (CircledQsTileView) -> Unit
) : LinearLayout(context) {

    private val circleFrame: FrameLayout
    private val circleBg: GradientDrawable
    private val iconView: ImageView
    private val titleView: TextView
    private val subView: TextView

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val padH = ShadeUi.dp(context, 3f)
        val padV = ShadeUi.dp(context, 3f)
        setPadding(padH, padV, padH, padV)

        val circleSize = ShadeUi.dp(context, 44f)
        circleBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = circleSize / 2f
        }

        circleFrame = FrameLayout(context).apply {
            background = circleBg
            layoutParams = LayoutParams(circleSize, circleSize)
        }

        val iconSize = ShadeUi.dp(context, 20f)
        iconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER)
        }
        circleFrame.addView(iconView)
        addView(circleFrame)

        titleView = TextView(context).apply {
            textSize = 10f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = ShadeUi.dp(context, 3.5f)
            }
        }
        addView(titleView)

        subView = TextView(context).apply {
            textSize = 9f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        addView(subView)

        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            // Subtle Android 16 tactile bounce
            circleFrame.animate()
                .scaleX(0.90f)
                .scaleY(0.90f)
                .setDuration(70L)
                .withEndAction {
                    circleFrame.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150L)
                        .setInterpolator(ShadeUi.emphasizedDecelerate)
                        .start()
                }
                .start()
            onClick(this)
        }

        render()
    }

    fun updateState(
        isActive: Boolean = active,
        newTitle: String = title,
        newSubtitle: String = subtitle,
        newIconRes: Int = iconRes
    ) {
        active = isActive
        title = newTitle
        subtitle = newSubtitle
        iconRes = newIconRes
        render()
    }

    fun applyPalette(newPalette: ThemePalette) {
        palette = newPalette
        render()
    }

    private fun render() {
        val circleSize = ShadeUi.dp(context, 44f).toFloat()
        // Android 16 expressive morph: pure circle when off, soft squircle/circle when active
        circleBg.cornerRadius = if (active) circleSize * 0.34f else circleSize * 0.5f
        circleBg.setColor(if (active) palette.tileActiveBg else palette.tileInactiveBg)

        val d = context.getDrawable(iconRes)?.mutate()
        d?.setTint(if (active) palette.tileActiveIcon else palette.tileInactiveIcon)
        iconView.setImageDrawable(d)

        titleView.text = title
        titleView.setTextColor(palette.textPrimary)

        if (subtitle.isNotBlank()) {
            subView.visibility = View.VISIBLE
            subView.text = subtitle
            subView.setTextColor(palette.textSecondary)
        } else {
            subView.visibility = View.GONE
        }
    }
}

/**
 * Horizontal swipeable multi-page Quick Settings carousel with smooth velocity snap
 * and animated Android 16 pill page indicators underneath ("sliding right for more circled icons").
 */
class PagedQsCarousel(
    context: Context,
    private var palette: ThemePalette,
    private val columnsPerPage: Int = 4,
    private val rowsPerPage: Int = 2
) : LinearLayout(context) {

    private val pagerScroll: HorizontalScrollView
    private val pagesContainer: LinearLayout
    private val dotsRow: LinearLayout
    private val pages = mutableListOf<LinearLayout>()
    private val dotViews = mutableListOf<View>()
    private val allTiles = mutableListOf<CircledQsTileView>()

    private var currentPage = 0
    private var pageWidthPx = 0
    private var snapAnimator: ValueAnimator? = null
    private var velocityTracker: VelocityTracker? = null

    init {
        orientation = VERTICAL

        pagerScroll = object : HorizontalScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = MeasureSpec.getSize(widthMeasureSpec)
                if (w > 0 && w != pageWidthPx) {
                    pageWidthPx = w
                    pages.forEach { page ->
                        page.layoutParams = LinearLayout.LayoutParams(w, LayoutParams.WRAP_CONTENT)
                    }
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        snapAnimator?.cancel()
                        velocityTracker?.recycle()
                        velocityTracker = VelocityTracker.obtain()
                        velocityTracker?.addMovement(ev)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        velocityTracker?.addMovement(ev)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        velocityTracker?.addMovement(ev)
                        velocityTracker?.computeCurrentVelocity(1000)
                        val vx = velocityTracker?.xVelocity ?: 0f
                        velocityTracker?.recycle()
                        velocityTracker = null
                        snapToNearestPage(vx)
                        return true
                    }
                }
                return super.onTouchEvent(ev)
            }

            override fun fling(velocityX: Int) {
                // Handled smoothly by snapToNearestPage instead of raw ScrollView fling
            }
        }.apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        pagesContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
        }
        pagerScroll.addView(pagesContainer)
        addView(pagerScroll)

        dotsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = ShadeUi.dp(context, 3f)
                bottomMargin = ShadeUi.dp(context, 4f)
            }
        }
        addView(dotsRow)
    }

    fun setTiles(tiles: List<CircledQsTileView>) {
        allTiles.clear()
        allTiles.addAll(tiles)
        pages.clear()
        pagesContainer.removeAllViews()
        dotViews.clear()
        dotsRow.removeAllViews()

        val perPage = columnsPerPage * rowsPerPage
        val chunks = tiles.chunked(perPage)
        val initialW = if (pageWidthPx > 0) pageWidthPx else ShadeUi.dp(context, 280f)

        chunks.forEachIndexed { pageIdx, chunk ->
            val pageCol = LinearLayout(context).apply {
                orientation = VERTICAL
                layoutParams = LayoutParams(initialW, LayoutParams.WRAP_CONTENT)
            }
            for (r in 0 until rowsPerPage) {
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    weightSum = columnsPerPage.toFloat()
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        if (r > 0) topMargin = ShadeUi.dp(context, 6f)
                    }
                }
                for (c in 0 until columnsPerPage) {
                    val idx = r * columnsPerPage + c
                    if (idx < chunk.size) {
                        val tile = chunk[idx]
                        tile.layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                        row.addView(tile)
                    } else {
                        row.addView(View(context).apply {
                            layoutParams = LayoutParams(0, 1, 1f)
                        })
                    }
                }
                pageCol.addView(row)
            }
            pages.add(pageCol)
            pagesContainer.addView(pageCol)

            // Page indicator dot/pill
            val dot = View(context).apply {
                setOnClickListener { animateToPage(pageIdx) }
            }
            dotViews.add(dot)
            dotsRow.addView(dot)
        }

        currentPage = 0
        renderDots()
    }

    fun applyPalette(newPalette: ThemePalette) {
        palette = newPalette
        allTiles.forEach { it.applyPalette(newPalette) }
        renderDots()
    }

    fun resetToFirstPage() {
        currentPage = 0
        pagerScroll.scrollTo(0, 0)
        renderDots()
    }

    private fun snapToNearestPage(velocityX: Float) {
        if (pages.isEmpty() || pageWidthPx <= 0) return
        val sx = pagerScroll.scrollX.toFloat()
        val rawPage = sx / pageWidthPx.toFloat()
        val target = when {
            velocityX < -450f -> (currentPage + 1).coerceAtMost(pages.lastIndex)
            velocityX > 450f -> (currentPage - 1).coerceAtLeast(0)
            else -> rawPage.roundToInt().coerceIn(0, pages.lastIndex)
        }
        animateToPage(target)
    }

    fun animateToPage(targetPage: Int) {
        if (pages.isEmpty() || pageWidthPx <= 0) return
        val clamped = targetPage.coerceIn(0, pages.lastIndex)
        currentPage = clamped
        renderDots()
        snapAnimator?.cancel()
        val startX = pagerScroll.scrollX
        val endX = clamped * pageWidthPx
        snapAnimator = ValueAnimator.ofInt(startX, endX).apply {
            duration = 250L
            interpolator = ShadeUi.emphasizedDecelerate
            addUpdateListener { pagerScroll.scrollTo(it.animatedValue as Int, 0) }
            start()
        }
    }

    private fun renderDots() {
        val h = ShadeUi.dp(context, 5f)
        val activeW = ShadeUi.dp(context, 18f)
        val inactiveW = ShadeUi.dp(context, 5f)
        val margin = ShadeUi.dp(context, 3f)
        dotViews.forEachIndexed { idx, v ->
            val isSel = idx == currentPage
            v.background = GradientDrawable().apply {
                setColor(if (isSel) palette.dotActive else palette.dotInactive)
                cornerRadius = h / 2f
            }
            v.layoutParams = LayoutParams(if (isSel) activeW else inactiveW, h).apply {
                setMargins(margin, 0, margin, 0)
            }
        }
    }
}

/**
 * Native Android 16 Material You Notification Card with:
 * - Badged circular app icon + app name + relative timestamp
 * - Bold title + multi-line body + expandable bigText toggle
 * - Rounded large-icon thumbnail (avatars / media art)
 * - Notification action chips (Mark as read, Pause, Next, etc.)
 * - Smooth 1:1 horizontal Swipe-to-Dismiss with spring-back
 */
@SuppressLint("ViewConstructor")
class NativeNotificationCard(
    context: Context,
    private val item: NotifItem,
    private val palette: ThemePalette,
    private val onTapOpen: () -> Unit,
    private val onDismiss: () -> Unit
) : FrameLayout(context) {

    private var expanded = false
    private val bodyView: TextView
    private val expandBtn: TextView?
    private val cardRoot: LinearLayout
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = ShadeUi.dp(context, 8f)
        }

        val cardBg = GradientDrawable().apply {
            setColor(palette.cardSurfaceHigh)
            cornerRadius = ShadeUi.dpF(context, 20f)
            setStroke(ShadeUi.dp(context, 0.75f), palette.outlineSubtle)
        }

        cardRoot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            val padH = ShadeUi.dp(context, 13f)
            val padV = ShadeUi.dp(context, 11f)
            setPadding(padH, padV, padH, padV)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        // Top meta row: [Circular Icon] AppName • 2m   [Expand]
        val metaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val badgeSize = ShadeUi.dp(context, 22f)
        val badgeColor = if (item.accentColor != 0) item.accentColor else palette.tileActiveBg
        val badgeLum = (0.299 * Color.red(badgeColor) + 0.587 * Color.green(badgeColor) + 0.114 * Color.blue(badgeColor)) / 255.0
        val badgeIconTint = if (badgeLum > 0.62) Color.parseColor("#14171D") else Color.WHITE
        val iconCircle = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(badgeColor)
            }
            layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize)
        }

        val smallDrawable = try {
            item.smallIcon?.loadDrawable(context)?.mutate()
        } catch (_: Throwable) {
            null
        }
        val iv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (smallDrawable != null) {
                smallDrawable.setColorFilter(badgeIconTint, android.graphics.PorterDuff.Mode.SRC_IN)
                setImageDrawable(smallDrawable)
                val p = ShadeUi.dp(context, 4f)
                setPadding(p, p, p, p)
            } else {
                val appIcon = try {
                    context.packageManager.getApplicationIcon(item.pkg)
                } catch (_: Throwable) {
                    context.getDrawable(R.drawable.ic_notifications)
                }
                setImageDrawable(appIcon)
            }
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        iconCircle.addView(iv)
        metaRow.addView(iconCircle)

        val metaText = buildString {
            append(item.appName)
            if (item.subText.isNotBlank()) {
                append(" • ")
                append(item.subText)
            }
            append(" • ")
            append(ShadeUi.relativeTime(item.postTime))
        }
        metaRow.addView(TextView(context).apply {
            text = metaText
            textSize = 10.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = ShadeUi.dp(context, 8f)
            }
        })

        val hasExpandableText = item.bigText.length > item.text.length + 10 || item.text.length > 85
        expandBtn = if (hasExpandableText) {
            TextView(context).apply {
                text = "▾"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(palette.textSecondary)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(palette.tileInactiveBg)
                }
                val sz = ShadeUi.dp(context, 22f)
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginStart = ShadeUi.dp(context, 6f)
                }
                setOnClickListener { toggleExpand() }
            }.also { metaRow.addView(it) }
        } else {
            null
        }
        cardRoot.addView(metaRow)

        // Content row: Title + Body on left, optional rounded LargeIcon thumbnail on right
        val contentRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = ShadeUi.dp(context, 6f)
            }
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        textCol.addView(TextView(context).apply {
            text = item.title
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.textPrimary)
        })

        val initialBody = item.text.ifBlank { item.bigText }
        bodyView = TextView(context).apply {
            text = initialBody
            textSize = 12f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.textSecondary)
            visibility = if (initialBody.isBlank()) View.GONE else View.VISIBLE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = ShadeUi.dp(context, 2f)
            }
        }
        textCol.addView(bodyView)
        contentRow.addView(textCol)

        val largeDrawable = try {
            item.largeIcon?.loadDrawable(context)
        } catch (_: Throwable) {
            null
        }
        if (largeDrawable != null) {
            val thumbSz = ShadeUi.dp(context, 40f)
            val thumbWrap = FrameLayout(context).apply {
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, ShadeUi.dpF(context, 10f))
                    }
                }
                layoutParams = LinearLayout.LayoutParams(thumbSz, thumbSz).apply {
                    marginStart = ShadeUi.dp(context, 10f)
                }
            }
            thumbWrap.addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageDrawable(largeDrawable)
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            })
            contentRow.addView(thumbWrap)
        }
        cardRoot.addView(contentRow)

        // Action buttons row (if any)
        if (item.actions.isNotEmpty()) {
            val actScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = OVER_SCROLL_NEVER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = ShadeUi.dp(context, 7f)
                }
            }
            val actRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            item.actions.forEach { action ->
                val chip = TextView(context).apply {
                    text = action.title
                    textSize = 10.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.textPrimary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    background = GradientDrawable().apply {
                        setColor(palette.tileInactiveBg)
                        cornerRadius = ShadeUi.dpF(context, 14f)
                    }
                    val ph = ShadeUi.dp(context, 10f)
                    val pv = ShadeUi.dp(context, 4.5f)
                    setPadding(ph, pv, ph, pv)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginEnd = ShadeUi.dp(context, 6f)
                    }
                    setOnClickListener {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        try {
                            action.intent.send()
                        } catch (_: Throwable) {
                        }
                    }
                }
                actRow.addView(chip)
            }
            actScroll.addView(actRow)
            cardRoot.addView(actScroll)
        }

        addView(cardRoot)
        attachSwipeAndTap()
    }

    private fun toggleExpand() {
        expanded = !expanded
        if (expanded) {
            bodyView.text = item.bigText.ifBlank { item.text }
            bodyView.maxLines = 10
            expandBtn?.text = "▴"
        } else {
            bodyView.text = item.text.ifBlank { item.bigText }
            bodyView.maxLines = 2
            expandBtn?.text = "▾"
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachSwipeAndTap() {
        var downRawX = 0f
        var downRawY = 0f
        var swiping = false
        var vt: VelocityTracker? = null

        cardRoot.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    swiping = false
                    vt?.recycle()
                    vt = VelocityTracker.obtain()
                    vt?.addMovement(ev)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(ev)
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!swiping && abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.25f) {
                        swiping = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        v.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    }
                    if (swiping) {
                        val effectiveDx = if (item.clearable) dx else dx * 0.25f
                        v.translationX = effectiveDx
                        val w = v.width.toFloat().coerceAtLeast(1f)
                        v.alpha = (1f - (abs(effectiveDx) / (w * 0.85f))).coerceIn(0.18f, 1f)
                    }
                    swiping
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.addMovement(ev)
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    vt?.recycle()
                    vt = null
                    parent?.requestDisallowInterceptTouchEvent(false)

                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    val w = v.width.toFloat().coerceAtLeast(1f)

                    if (swiping) {
                        val shouldDismiss = item.clearable &&
                            (abs(dx) > w * 0.34f || (abs(vx) > 900f && abs(dx) > w * 0.12f))
                        if (shouldDismiss) {
                            val targetX = if (dx >= 0f) w * 1.15f else -w * 1.15f
                            v.animate()
                                .translationX(targetX)
                                .alpha(0f)
                                .setDuration(190L)
                                .setInterpolator(ShadeUi.standardDecelerate)
                                .setListener(object : AnimatorListenerAdapter() {
                                    override fun onAnimationEnd(animation: Animator) {
                                        v.setLayerType(View.LAYER_TYPE_NONE, null)
                                        onDismiss()
                                    }
                                })
                                .start()
                        } else {
                            v.animate()
                                .translationX(0f)
                                .alpha(1f)
                                .setDuration(220L)
                                .setInterpolator(ShadeUi.emphasizedDecelerate)
                                .setListener(object : AnimatorListenerAdapter() {
                                    override fun onAnimationEnd(animation: Animator) {
                                        v.setLayerType(View.LAYER_TYPE_NONE, null)
                                    }
                                })
                                .start()
                        }
                        true
                    } else if (ev.actionMasked == MotionEvent.ACTION_UP &&
                        abs(dx) < touchSlop && abs(dy) < touchSlop
                    ) {
                        onTapOpen()
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
    }
}

/**
 * Native Android 16 Expressive Media Player Card placed in the Left Quick Settings column
 * below the circled icons. Displays album cover art (with subtle dark-scrimmed cover backdrop),
 * song title, artist name, and crisp Previous / Play-Pause / Next icon controls.
 */
class NativeMediaPlayerCard(
    context: Context,
    private var palette: ThemePalette,
    private val onPrev: () -> Unit,
    private val onPlayPause: () -> Unit,
    private val onNext: () -> Unit,
    private val onOpenApp: () -> Unit
) : FrameLayout(context) {

    private val cardBg: GradientDrawable
    private val bgArtView: ImageView
    private val bgScrimView: View
    private val coverImageView: ImageView
    private val coverFallbackView: ImageView
    private val titleView: TextView
    private val artistView: TextView
    private val prevBtn: FrameLayout
    private val prevIcon: ImageView
    private val playPauseBtn: FrameLayout
    private val playPauseBg: GradientDrawable
    private val playPauseIcon: ImageView
    private val nextBtn: FrameLayout
    private val nextIcon: ImageView

    private var currentMedia: MediaInfo? = null

    init {
        val radius = ShadeUi.dpF(context, 22f)
        cardBg = GradientDrawable().apply {
            setColor(palette.cardSurface)
            cornerRadius = radius
            setStroke(ShadeUi.dp(context, 0.75f), palette.outlineSubtle)
        }
        background = cardBg
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }

        // Subtle cover-art backdrop + dark scrim for authentic Android 16 media card look
        bgArtView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.24f
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(bgArtView)

        bgScrimView = View(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(bgScrimView)

        val contentRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = ShadeUi.dp(context, 10f)
            val padV = ShadeUi.dp(context, 9f)
            setPadding(padH, padV, padH, padV)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        // Left: Rounded Album Cover Art (66dp x 66dp)
        val coverSz = ShadeUi.dp(context, 66f)
        val coverRadius = ShadeUi.dpF(context, 14f)
        val coverWrap = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(palette.tileInactiveBg)
                cornerRadius = coverRadius
            }
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, coverRadius)
                }
            }
            layoutParams = LinearLayout.LayoutParams(coverSz, coverSz)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onOpenApp()
            }
        }

        coverFallbackView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            val p = ShadeUi.dp(context, 18f)
            setPadding(p, p, p, p)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        coverWrap.addView(coverFallbackView)

        coverImageView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        coverWrap.addView(coverImageView)
        contentRow.addView(coverWrap)

        // Right: Song title + Artist on top, Previous / Play-Pause / Next icons below
        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = ShadeUi.dp(context, 11f)
            }
        }

        val metaClickArea = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onOpenApp()
            }
        }

        titleView = TextView(context).apply {
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        metaClickArea.addView(titleView)

        artistView = TextView(context).apply {
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = ShadeUi.dp(context, 1f)
            }
        }
        metaClickArea.addView(artistView)
        rightCol.addView(metaClickArea)

        // Media transport controls row: [Prev]  [Play/Pause]  [Next]
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = ShadeUi.dp(context, 7f)
            }
        }

        val sideBtnSz = ShadeUi.dp(context, 32f)
        val sideIconSz = ShadeUi.dp(context, 20f)

        prevIcon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LayoutParams(sideIconSz, sideIconSz, Gravity.CENTER)
        }
        prevBtn = makeTransportButton(sideBtnSz, prevIcon) { onPrev() }

        val playBtnSz = ShadeUi.dp(context, 36f)
        val playIconSz = ShadeUi.dp(context, 21f)
        playPauseBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = playBtnSz * 0.36f
        }
        playPauseIcon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LayoutParams(playIconSz, playIconSz, Gravity.CENTER)
        }
        playPauseBtn = FrameLayout(context).apply {
            background = playPauseBg
            layoutParams = LinearLayout.LayoutParams(playBtnSz, playBtnSz).apply {
                marginStart = ShadeUi.dp(context, 10f)
                marginEnd = ShadeUi.dp(context, 10f)
            }
            addView(playPauseIcon)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                animateBounce(this)
                onPlayPause()
            }
        }

        nextIcon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LayoutParams(sideIconSz, sideIconSz, Gravity.CENTER)
        }
        nextBtn = makeTransportButton(sideBtnSz, nextIcon) { onNext() }

        controlsRow.addView(prevBtn)
        controlsRow.addView(playPauseBtn)
        controlsRow.addView(nextBtn)
        rightCol.addView(controlsRow)

        contentRow.addView(rightCol)
        addView(contentRow)

        applyPalette(palette)
        visibility = View.GONE
    }

    private fun makeTransportButton(sizePx: Int, icon: ImageView, onClick: () -> Unit): FrameLayout {
        return FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            addView(icon)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                animateBounce(this)
                onClick()
            }
        }
    }

    private fun animateBounce(v: View) {
        v.animate().scaleX(0.86f).scaleY(0.86f).setDuration(65L).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(140L)
                .setInterpolator(ShadeUi.emphasizedDecelerate).start()
        }.start()
    }

    fun applyPalette(newPalette: ThemePalette) {
        palette = newPalette
        cardBg.setColor(palette.cardSurface)
        cardBg.setStroke(ShadeUi.dp(context, 0.75f), palette.outlineSubtle)
        bgScrimView.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(
                Color.argb(if (palette.isDark) 135 else 155, Color.red(palette.cardSurface), Color.green(palette.cardSurface), Color.blue(palette.cardSurface)),
                Color.argb(if (palette.isDark) 215 else 225, Color.red(palette.cardSurface), Color.green(palette.cardSurface), Color.blue(palette.cardSurface))
            )
        )
        titleView.setTextColor(palette.textPrimary)
        artistView.setTextColor(palette.textSecondary)

        val fallback = context.getDrawable(R.drawable.ic_music_note)?.mutate()
        fallback?.setTint(palette.textSecondary)
        coverFallbackView.setImageDrawable(fallback)

        val prevBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.tileInactiveBg)
        }
        prevBtn.background = prevBg
        prevIcon.setImageDrawable(context.getDrawable(R.drawable.ic_skip_previous)?.mutate()?.apply {
            setTint(palette.textPrimary)
        })

        val nextBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette.tileInactiveBg)
        }
        nextBtn.background = nextBg
        nextIcon.setImageDrawable(context.getDrawable(R.drawable.ic_skip_next)?.mutate()?.apply {
            setTint(palette.textPrimary)
        })

        playPauseBg.setColor(palette.tileActiveBg)
        renderPlayPauseIcon()
    }

    fun updateMedia(media: MediaInfo?) {
        currentMedia = media
        if (media == null) {
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE
        titleView.text = media.title
        artistView.text = media.artist

        val artBitmap = media.coverArt
        val artDrawable = if (artBitmap != null) {
            null
        } else {
            try {
                media.coverIcon?.loadDrawable(context)
            } catch (_: Throwable) {
                null
            }
        }

        when {
            artBitmap != null -> {
                coverImageView.setImageBitmap(artBitmap)
                coverImageView.visibility = View.VISIBLE
                bgArtView.setImageBitmap(artBitmap)
                bgArtView.visibility = View.VISIBLE
            }
            artDrawable != null -> {
                coverImageView.setImageDrawable(artDrawable)
                coverImageView.visibility = View.VISIBLE
                bgArtView.setImageDrawable(artDrawable)
                bgArtView.visibility = View.VISIBLE
            }
            else -> {
                coverImageView.setImageDrawable(null)
                coverImageView.visibility = View.GONE
                bgArtView.setImageDrawable(null)
                bgArtView.visibility = View.GONE
            }
        }
        renderPlayPauseIcon()
    }

    private fun renderPlayPauseIcon() {
        val playing = currentMedia?.isPlaying == true
        val resId = if (playing) R.drawable.ic_pause else R.drawable.ic_play
        val playBtnSz = ShadeUi.dp(context, 36f).toFloat()
        // Android 16 expressive shape: rounded square while playing, circle when paused
        playPauseBg.cornerRadius = if (playing) playBtnSz * 0.34f else playBtnSz * 0.5f
        playPauseIcon.setImageDrawable(context.getDrawable(resId)?.mutate()?.apply {
            setTint(palette.tileActiveIcon)
        })
    }
}
