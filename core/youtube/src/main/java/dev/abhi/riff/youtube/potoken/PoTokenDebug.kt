package dev.abhi.riff.youtube.potoken

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager

/** Glue that replaces NewPipe's App / BuildConfig / DeviceUtils references in the ported code. */
@SuppressLint("StaticFieldLeak")
object PoTokenDebug {
    const val ENABLED = false
    lateinit var appContext: Context

    /** WebView may be missing or disabled on some devices; CookieManager throws in that case. */
    fun supportsWebView(): Boolean = try {
        CookieManager.getInstance()
        true
    } catch (_: Throwable) {
        false
    }
}
