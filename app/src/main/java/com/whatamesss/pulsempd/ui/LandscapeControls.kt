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
 * Landscape gives the transport buttons two-fifths of the width and the
 * settings column the remaining three-fifths. Displays with extra vertical
 * room (for example key2's 3:2 screen) also expand the transport controls
 * vertically, while TV-sized 16:9 displays keep compact heights with
 * Start/Stop pinned to the bottom.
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

    val settingsLp = binding.layoutSettings.layoutParams as ConstraintLayout.LayoutParams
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
