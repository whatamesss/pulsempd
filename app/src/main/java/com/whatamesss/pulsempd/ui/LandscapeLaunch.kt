package com.whatamesss.pulsempd.ui

import android.os.Bundle
import android.view.View
import android.widget.ScrollView
import androidx.core.view.doOnLayout

/** Places initial focus and resets the page to the top for a fresh launch or rotation. */
fun restoreLaunchFocus(
    root: ScrollView,
    focusTarget: View,
    landscape: Boolean,
    savedInstanceState: Bundle?,
) {
    if (savedInstanceState == null) focusTarget.requestFocus()
    if (landscape) {
        alignLandscapeLaunch(root, focusTarget, requestFocus = savedInstanceState == null)
    } else if (savedInstanceState != null) {
        alignPortraitAfterRotation(root)
    }
}

/**
 * Keep a landscape launch at the top of the page. Initial focus stays on
 * Start/Stop; reset any scroll the focus request may have caused so a short
 * page never opens scrolled with blank space below it.
 */
fun alignLandscapeLaunch(
    scrollView: ScrollView,
    focusTarget: View,
    requestFocus: Boolean = true,
) {
    scrollView.doOnLayout {
        scrollView.post {
            if (requestFocus) focusTarget.requestFocus()
            scrollView.scrollTo(0, 0)
        }
    }
}

/** After a rotation into portrait, return the page to the top once laid out. */
fun alignPortraitAfterRotation(scrollView: ScrollView) {
    scrollView.doOnLayout {
        scrollView.post { scrollView.scrollTo(0, 0) }
    }
}
