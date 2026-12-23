package com.whatamesss.pulsempd.ui

import android.os.Bundle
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
    savedInstanceState: Bundle?,
) {
    if (savedInstanceState == null) focusTarget.requestFocus()
    alignLaunchScroll(root, focusTarget, landscape, requestFocus = savedInstanceState == null)
}

/** Scrolls landscape to the bottom and portrait to the top once laid out. */
fun alignLaunchScroll(
    scrollView: ScrollView,
    focusTarget: View,
    landscape: Boolean,
    requestFocus: Boolean = true,
) {
    scrollView.doOnLayout {
        scrollView.post {
            if (requestFocus) focusTarget.requestFocus()
            val contentHeight = scrollView.getChildAt(0)?.height ?: 0
            val viewportHeight =
                scrollView.height - scrollView.paddingTop - scrollView.paddingBottom
            val bottomScroll = (contentHeight - viewportHeight).coerceAtLeast(0)
            scrollView.scrollTo(0, if (landscape) bottomScroll else 0)
        }
    }
}
