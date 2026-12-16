package com.niki914.zafiro.app.screen

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.PixelCopy
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.niki914.zafiro.api.screen.ImageFrame
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.net.URI

// A Presentation is attached to the app-owned display, never to the user's main screen.
internal class WindowBrowser(context: Context, display: Display) {
    private val dialog = Presentation(context, display)
    private val web = WebView(dialog.context)
    private var closed = false

    @SuppressLint("SetJavaScriptEnabled")
    fun navigate(url: String) {
        check(!closed && allowedWindowUrl(url))
        if (!dialog.isShowing) {
            web.settings.apply {
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                javaScriptEnabled = true
                domStorageEnabled = true
            }
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    !allowedWindowUrl(request.url.toString())
            }
            dialog.setContentView(web)
            dialog.show()
        }
        web.loadUrl(url)
    }

    // A static page has no reason to submit a new frame after the preview was paused.
    fun requestPreviewFrame() {
        Handler(Looper.getMainLooper()).post {
            if (!closed && dialog.isShowing) web.invalidate()
        }
    }

    // Accessibility screenshots are not available for every private display. PixelCopy is restricted
    // to this WebView's own window and cannot read another app's content.
    suspend fun frame(id: ScreenId): ImageFrame {
        val bitmap = withContext(Dispatchers.Main.immediate) {
            val window = dialog.window
            if (closed || !dialog.isShowing || window == null || web.width < 1 || web.height < 1) {
                throw ScreenImageUnavailable("BROWSER_NOT_READY")
            }
            val result = CompletableDeferred<Int>()
            val target = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(window, target, { result.complete(it) }, Handler(Looper.getMainLooper()))
            if (withTimeoutOrNull(1600L) { result.await() } != PixelCopy.SUCCESS) {
                throw ScreenImageUnavailable("BROWSER_FRAME_UNAVAILABLE")
            }
            target
        }
        try {
            return withContext(Dispatchers.Default) {
                val encoded = ByteArrayOutputStream()
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, encoded)) throw ScreenImageUnavailable("CODEC_UNAVAILABLE")
                ImageFrame(id, bitmap.width, bitmap.height, encoded.toByteArray())
            }
        } finally {
            bitmap.recycle()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        dialog.dismiss()
        (web.parent as? ViewGroup)?.removeView(web)
        web.stopLoading()
        web.destroy()
    }
}

internal fun allowedWindowUrl(raw: String): Boolean {
    if (raw.length > 8192) return false
    val uri = runCatching { URI(raw) }.getOrNull() ?: return false
    return uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
        (uri.port == -1 || uri.port in 1..65535)
}
