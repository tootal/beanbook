package io.github.pintofi.beanbook.app.web

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/**
 * Host-side state for an in-page chart fullscreen (the dashboards extension posts a
 * `BeanbookFullscreen 1/0` console marker while the page owns no JavaScript bridge).
 *
 * The page cannot call the app; it only announces that a chart took over the WebView.
 * The app shell reacts by hiding its own bars and locking landscape, and exposes a
 * one-way exit action so system Back closes the chart instead of leaving Reports.
 */
class ChartFullscreenHost(
    val onChange: (Boolean) -> Unit,
) {
    var onExit: (() -> Unit)? = null

    fun exit() {
        onExit?.invoke()
    }
}

/** Finds the Activity behind Compose's (possibly wrapped) context. */
internal fun Context.findActivity(): Activity? {
    var context: Context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}