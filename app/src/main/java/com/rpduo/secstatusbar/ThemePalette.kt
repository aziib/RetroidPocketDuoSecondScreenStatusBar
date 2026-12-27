package com.rpduo.secstatusbar

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build

/**
 * Dynamic Android 16 Material You palette that follows the device's active system theme
 * (Monochromatic, Dynamic Wallpaper Color, Dark mode, or Light mode) using native
 * `android.R.color.system_*` tokens.
 */
data class ThemePalette(
    val isDark: Boolean,
    val scrimColor: Int,
    val shadeSurface: Int,
    val cardSurface: Int,
    val cardSurfaceHigh: Int,
    val tileInactiveBg: Int,
    val tileInactiveIcon: Int,
    val tileActiveBg: Int,
    val tileActiveIcon: Int,
    val sliderTrackBg: Int,
    val sliderFillBg: Int,
    val sliderIconOnFill: Int,
    val sliderIconOnTrack: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val outlineSubtle: Int,
    val dotActive: Int,
    val dotInactive: Int,
    val statusBarBg: Int,
    val statusBarContent: Int
) {
    companion object {
        private fun Context.sysColor(resId: Int, fallback: Int): Int {
            return try {
                getColor(resId)
            } catch (_: Throwable) {
                fallback
            }
        }

        private fun withAlpha(color: Int, alpha: Int): Int {
            return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
        }

        fun resolve(context: Context): ThemePalette {
            val nightFlags = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val isDark = nightFlags != Configuration.UI_MODE_NIGHT_NO

            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                if (isDark) {
                    val surface = context.sysColor(android.R.color.system_surface_dark, Color.parseColor("#111318"))
                    val surfaceContainer = context.sysColor(android.R.color.system_surface_container_dark, Color.parseColor("#1C1F26"))
                    val surfaceContainerHigh = context.sysColor(android.R.color.system_surface_container_high_dark, Color.parseColor("#262A33"))
                    val primary = context.sysColor(android.R.color.system_primary_dark, Color.parseColor("#D0E4FF"))
                    val onPrimary = context.sysColor(android.R.color.system_on_primary_dark, Color.parseColor("#0A192F"))
                    val onSurface = context.sysColor(android.R.color.system_on_surface_dark, Color.parseColor("#F1F3F6"))
                    val onSurfaceVar = context.sysColor(android.R.color.system_on_surface_variant_dark, Color.parseColor("#B0B7C3"))
                    val outline = context.sysColor(android.R.color.system_outline_variant_dark, Color.parseColor("#383E4A"))

                    ThemePalette(
                        isDark = true,
                        scrimColor = Color.argb(175, 4, 6, 10),
                        shadeSurface = withAlpha(surface, 238),
                        cardSurface = withAlpha(surfaceContainer, 244),
                        cardSurfaceHigh = withAlpha(surfaceContainerHigh, 248),
                        tileInactiveBg = withAlpha(surfaceContainerHigh, 235),
                        tileInactiveIcon = onSurface,
                        tileActiveBg = primary,
                        tileActiveIcon = onPrimary,
                        sliderTrackBg = withAlpha(surfaceContainerHigh, 240),
                        sliderFillBg = primary,
                        sliderIconOnFill = onPrimary,
                        sliderIconOnTrack = onSurface,
                        textPrimary = onSurface,
                        textSecondary = onSurfaceVar,
                        outlineSubtle = withAlpha(outline, 120),
                        dotActive = primary,
                        dotInactive = withAlpha(onSurfaceVar, 95),
                        statusBarBg = Color.argb(128, 6, 8, 12),
                        statusBarContent = Color.WHITE
                    )
                } else {
                    val surface = context.sysColor(android.R.color.system_surface_light, Color.parseColor("#F7F9FC"))
                    val surfaceContainer = context.sysColor(android.R.color.system_surface_container_light, Color.parseColor("#ECEFF4"))
                    val surfaceContainerHigh = context.sysColor(android.R.color.system_surface_container_high_light, Color.parseColor("#E2E6EE"))
                    val primary = context.sysColor(android.R.color.system_primary_light, Color.parseColor("#1D5BBF"))
                    val onPrimary = context.sysColor(android.R.color.system_on_primary_light, Color.WHITE)
                    val onSurface = context.sysColor(android.R.color.system_on_surface_light, Color.parseColor("#161920"))
                    val onSurfaceVar = context.sysColor(android.R.color.system_on_surface_variant_light, Color.parseColor("#545C68"))
                    val outline = context.sysColor(android.R.color.system_outline_variant_light, Color.parseColor("#C7CED9"))

                    ThemePalette(
                        isDark = false,
                        scrimColor = Color.argb(115, 0, 0, 0),
                        shadeSurface = withAlpha(surface, 242),
                        cardSurface = withAlpha(Color.WHITE, 245),
                        cardSurfaceHigh = withAlpha(surfaceContainer, 248),
                        tileInactiveBg = withAlpha(surfaceContainerHigh, 240),
                        tileInactiveIcon = onSurface,
                        tileActiveBg = primary,
                        tileActiveIcon = onPrimary,
                        sliderTrackBg = withAlpha(surfaceContainerHigh, 245),
                        sliderFillBg = primary,
                        sliderIconOnFill = onPrimary,
                        sliderIconOnTrack = onSurface,
                        textPrimary = onSurface,
                        textSecondary = onSurfaceVar,
                        outlineSubtle = withAlpha(outline, 130),
                        dotActive = primary,
                        dotInactive = withAlpha(onSurfaceVar, 90),
                        statusBarBg = Color.argb(128, 6, 8, 12),
                        statusBarContent = Color.WHITE
                    )
                }
            } else {
                // SDK 31-33 fallback using system_accent1 / system_neutral1
                val accent = context.sysColor(android.R.color.system_accent1_200, Color.parseColor("#A8C7FA"))
                val onAccent = context.sysColor(android.R.color.system_accent1_900, Color.parseColor("#062E6F"))
                val bg = context.sysColor(android.R.color.system_neutral1_900, Color.parseColor("#14171D"))
                val card = context.sysColor(android.R.color.system_neutral1_800, Color.parseColor("#232832"))
                val text = context.sysColor(android.R.color.system_neutral1_50, Color.WHITE)
                val sub = context.sysColor(android.R.color.system_neutral2_300, Color.parseColor("#B0B7C3"))

                ThemePalette(
                    isDark = true,
                    scrimColor = Color.argb(175, 4, 6, 10),
                    shadeSurface = withAlpha(bg, 238),
                    cardSurface = withAlpha(card, 244),
                    cardSurfaceHigh = withAlpha(card, 248),
                    tileInactiveBg = withAlpha(card, 235),
                    tileInactiveIcon = text,
                    tileActiveBg = accent,
                    tileActiveIcon = onAccent,
                    sliderTrackBg = withAlpha(card, 240),
                    sliderFillBg = accent,
                    sliderIconOnFill = onAccent,
                    sliderIconOnTrack = text,
                    textPrimary = text,
                    textSecondary = sub,
                    outlineSubtle = withAlpha(sub, 60),
                    dotActive = accent,
                    dotInactive = withAlpha(sub, 95),
                    statusBarBg = Color.argb(128, 6, 8, 12),
                    statusBarContent = Color.WHITE
                )
            }
        }
    }
}
