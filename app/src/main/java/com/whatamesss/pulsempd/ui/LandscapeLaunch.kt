package com.whatamesss.pulsempd.ui

import android.view.View
import android.widget.ScrollView
import androidx.core.view.doOnLayout

/**
 * Places initial focus and aligns the page to the edge for the current layout:
 * landscape opens scrolled to the bottom, portrait to the top. On larger
 * screens the page fits the viewport; on smaller ones it aligns as requested.
 */
fun restoreLaunchFocus(
    root: ScrollView,
    focusTarget: View,
    landscape: Boolean,
    restoredFocusTarget: View? = null,
) {
    val target = restoredFocusTarget ?: focusTarget
    alignLaunchScroll(root, target, landscape, requestFocus = true)
}

/**
 * Scrolls landscape to the bottom and portrait to the top once laid out, then
 * reapplies the edge after focus or late content changes (such as the Now
 * Playing row appearing) so neither can leave the launch anchored elsewhere.
 */
fun alignLaunchScroll(
    scrollView: ScrollView,
    focusTarget: View,
    landscape: Boolean,
    requestFocus: Boolean = true,
) {
    fun applyScroll() {
        val contentHeight = scrollView.getChildAt(0)?.height ?: 0
        val viewportHeight =
            scrollView.height - scrollView.paddingTop - scrollView.paddingBottom
        val bottomScroll = (contentHeight - viewportHeight).coerceAtLeast(0)
        scrollView.scrollTo(0, if (landscape) bottomScroll else 0)
    }

    scrollView.doOnLayout {
        scrollView.post {
            // Touch-mode devices otherwise auto-focus the first EditText
            // (the PulseAudio output field) and open the keyboard instead of selecting Start.
            if (requestFocus) focusTarget.requestFocusFromTouch()
            applyScroll()
            // Reassert after the focus pass has finished settling.
            scrollView.post { applyScroll() }
        }
    }

    scrollView.getChildAt(0)?.addOnLayoutChangeListener {
        _, _, top, _, bottom, _, oldTop, _, oldBottom ->
        if (bottom - top != oldBottom - oldTop) {
            scrollView.post { applyScroll() }
        }
    }
}
