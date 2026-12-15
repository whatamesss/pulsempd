package com.whatamesss.pulsempd.ui

import android.view.View
import android.widget.ScrollView
import androidx.core.view.doOnLayout

/**
 * On short landscape screens the page can be taller than the window, and the
 * initial focus on Start/Stop makes the ScrollView jump down to that button.
 * Once laid out, align the Now Playing row with the top of the viewport so it
 * is the first visible line, while keeping focus on [focusTarget].
 */
fun alignLandscapeLaunch(scrollView: ScrollView, nowPlaying: View, focusTarget: View) {
    scrollView.doOnLayout {
        scrollView.post {
            if (nowPlaying.visibility != View.VISIBLE) return@post
            val content = scrollView.getChildAt(0) ?: return@post
            if (content.height <= scrollView.height) return@post

            val target = nowPlaying.top
            val deficit = target + scrollView.height - content.height
            if (deficit > 0) {
                // The row cannot reach the top if the page bottoms out first.
                // Add just enough scroll room below the content so the
                // viewport can align Now Playing without clipping it.
                content.setPadding(
                    content.paddingLeft,
                    content.paddingTop,
                    content.paddingRight,
                    content.paddingBottom + deficit,
                )
                content.doOnLayout {
                    focusTarget.requestFocus()
                    scrollView.scrollTo(0, target)
                }
            } else {
                focusTarget.requestFocus()
                scrollView.scrollTo(0, target)
            }
        }
    }
}
