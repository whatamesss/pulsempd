package com.whatamesss.pulsempd.ui

import android.content.res.Configuration
import android.util.DisplayMetrics
import android.util.TypedValue
import androidx.constraintlayout.widget.ConstraintLayout
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.databinding.ActivityMainBinding

/** True when landscape scaling leaves extra vertical room beyond the 540dp reference. */
internal fun hasExtraLandscapeHeight(config: Configuration, metrics: DisplayMetrics): Boolean {
    val valid = config.orientation == Configuration.ORIENTATION_LANDSCAPE &&
        metrics.density > 0f &&
        metrics.heightPixels > 0
    if (!valid) return false
    val heightDp = metrics.heightPixels / metrics.density
    return heightDp > REFERENCE_HEIGHT_DP + 1f
}

/**
 * Expands the landscape transport controls only on displays with extra vertical
 * room (for example key2's 3:2 screen). TV-sized 16:9 displays keep the compact
 * 240dp transport column while Start/Stop stays pinned to the bottom.
 */
internal fun expandLandscapeControlsIfNeeded(
    binding: ActivityMainBinding,
    config: Configuration,
    metrics: DisplayMetrics,
) {
    if (!hasExtraLandscapeHeight(config, metrics)) return

    val controlsLp = binding.layoutControls.layoutParams as ConstraintLayout.LayoutParams
    controlsLp.height = 0
    controlsLp.bottomToTop = R.id.btnToggle
    binding.layoutControls.layoutParams = controlsLp

    val transportLp = binding.layoutTransport.layoutParams as ConstraintLayout.LayoutParams
    transportLp.width = 0
    transportLp.endToStart = R.id.layoutSettings
    transportLp.horizontalWeight = 2f
    binding.layoutTransport.layoutParams = transportLp

    val settingsLp = binding.layoutSettings.layoutParams as ConstraintLayout.LayoutParams
    settingsLp.width = 0
    settingsLp.horizontalWeight = 3f
    settingsLp.verticalBias = 0f
    binding.layoutSettings.layoutParams = settingsLp

    val toggleLp = binding.btnToggle.layoutParams as ConstraintLayout.LayoutParams
    toggleLp.height = binding.root.resources.getDimensionPixelSize(R.dimen.transport_primary_height)
    binding.btnToggle.layoutParams = toggleLp

    // Larger labels stay legible on the small screen that gets the expanded controls.
    binding.btnPlayback.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
    binding.btnPrev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
    binding.btnNext.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
    binding.btnToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
}
