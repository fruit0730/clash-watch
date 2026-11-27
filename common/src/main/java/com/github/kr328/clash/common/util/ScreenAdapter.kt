package com.github.kr328.clash.common.util

import android.content.Context
import android.content.res.Resources
import android.util.DisplayMetrics
import kotlin.math.min

/**
 * Watch / small-screen DPI adaptation.
 *
 * The OPPO Watch 2 (OWW221) has a 378x496 panel at 320dpi, which leaves only
 * ~189x248dp of layout space - far too small for phone layouts. This adapter
 * scales the display density so every layout is measured against a virtual
 * [DESIGN_WIDTH_DP]-wide screen (like a normal phone), while physical pixel
 * sizes shrink accordingly. On devices already wider than [DESIGN_WIDTH_DP]
 * this is a no-op, so the same APK keeps working on phones.
 */
object ScreenAdapter {
    private const val DESIGN_WIDTH_DP = 360

    fun adapt(context: Context) {
        adaptResources(context.resources)
    }

    fun adaptResources(res: Resources) {
        val metrics = res.displayMetrics
        val config = res.configuration

        if (metrics.widthPixels <= 0 || metrics.density <= 0f) return

        val widthDp = metrics.widthPixels / metrics.density
        if (widthDp >= DESIGN_WIDTH_DP) return

        // Preserve the user's font scale setting.
        val fontScale = metrics.scaledDensity / metrics.density

        val targetDensity = metrics.widthPixels.toFloat() / DESIGN_WIDTH_DP
        val targetDensityDpi = (targetDensity * DisplayMetrics.DENSITY_DEFAULT).toInt()

        metrics.density = targetDensity
        metrics.densityDpi = targetDensityDpi
        metrics.scaledDensity = targetDensity * fontScale

        config.densityDpi = targetDensityDpi
        config.screenWidthDp = DESIGN_WIDTH_DP
        config.screenHeightDp = (metrics.heightPixels / targetDensity).toInt()
        config.smallestScreenWidthDp = min(config.screenWidthDp, config.screenHeightDp)
    }
}
