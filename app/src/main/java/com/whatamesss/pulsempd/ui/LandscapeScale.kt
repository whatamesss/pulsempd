package com.whatamesss.pulsempd.ui

import android.content.res.Configuration
import android.util.DisplayMetrics
import kotlin.math.min
import kotlin.math.roundToInt

/** Reference landscape viewport (Hisense TV overridden to 1920x1080 at 320dpi). */
private const val REFERENCE_WIDTH_DP = 960f
internal const val REFERENCE_HEIGHT_DP = 540f
private const val REFERENCE_DENSITY_DPI = 160f

/**
 * Returns a configuration override that scales the landscape UI to the
 * display while keeping the 960x540dp layout proportions. Larger displays
 * raise the density and smaller landscape displays lower it, so the same
 * full-screen layout fits phones and TVs alike. Portrait is never scaled.
 */
fun landscapeScaleOverride(config: Configuration, metrics: DisplayMetrics): Configuration? {
    val valid = config.orientation == Configuration.ORIENTATION_LANDSCAPE &&
        metrics.density > 0f &&
        metrics.widthPixels > 0 &&
        metrics.heightPixels > 0
    val scale = if (valid) {
        min(
            metrics.widthPixels / REFERENCE_WIDTH_DP,
            metrics.heightPixels / REFERENCE_HEIGHT_DP,
        )
    } else {
        0f
    }
    val targetDpi = (REFERENCE_DENSITY_DPI * scale).roundToInt()
    return if (targetDpi <= 0 || targetDpi == metrics.densityDpi) {
        null
    } else {
        Configuration(config).apply { densityDpi = targetDpi }
    }
}
