package com.whatamesss.pulsempd.ui

import android.content.res.Configuration
import android.util.DisplayMetrics
import kotlin.math.min
import kotlin.math.roundToInt

/** Reference landscape viewport (Hisense TV overridden to 1920x1080 at 320dpi). */
private const val REFERENCE_WIDTH_DP = 960f
private const val REFERENCE_HEIGHT_DP = 540f

/**
 * Returns a configuration override for landscape screens larger than the
 * 960x540dp reference, raising the density so the same layout fills them
 * proportionally (for example 1280x720dp becomes 960x540dp at 320dpi).
 * Portrait screens and screens at or below the reference keep their density.
 */
fun landscapeScaleOverride(config: Configuration, metrics: DisplayMetrics): Configuration? {
    if (config.orientation != Configuration.ORIENTATION_LANDSCAPE || metrics.density <= 0f) {
        return null
    }
    val widthDp = metrics.widthPixels / metrics.density
    val heightDp = metrics.heightPixels / metrics.density
    val scale = min(widthDp / REFERENCE_WIDTH_DP, heightDp / REFERENCE_HEIGHT_DP)
    val targetDpi = if (scale > 1.001f) {
        (metrics.densityDpi * scale).roundToInt()
    } else {
        metrics.densityDpi
    }
    return if (targetDpi > metrics.densityDpi) {
        Configuration(config).apply { densityDpi = targetDpi }
    } else {
        null
    }
}
