package com.niki914.zafiro.app.ui.sitecheck

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.niki914.zafiro.app.R
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebRequestError

@Composable
internal fun SiteEngineView(
    request: SiteRequest,
    modifier: Modifier,
    report: (SiteResult) -> Unit,
) {
    when (request.engine) {
        SiteEngine.Chromium -> ChromiumSiteView(request, modifier, report)
        SiteEngine.Gecko -> GeckoSiteView(request, modifier, report)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ChromiumSiteView(
    request: SiteRequest,
    modifier: Modifier,
    report: (SiteResult) -> Unit,
) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val navigation = SiteNavigation(request.url, report)
            val host = FrameLayout(context)
            try {
                val webView = WebView(context)
                host.addView(webView, FrameLayout.LayoutParams(-1, -1))
                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                }
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
                webView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val allowed = siteCheckUrl(request.url.toString()) != null
                        if (!allowed && request.isForMainFrame) navigation.block()
                        return !allowed
                    }

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        navigation.start(url)
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        navigation.finish(url, true)
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) {
                            navigation.fail(request.url.toString(), R.string.site_check_engine_error, error.errorCode)
                        }
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        host.removeView(view)
                        view.destroy()
                        navigation.fail(null, R.string.site_check_engine_unavailable)
                        return true
                    }

                    override fun onReceivedHttpError(
                        view: WebView,
                        request: WebResourceRequest,
                        errorResponse: WebResourceResponse,
                    ) {
                        if (request.isForMainFrame) {
                            navigation.fail(
                                request.url.toString(),
                                R.string.site_check_http_error,
                                errorResponse.statusCode,
                            )
                        }
                    }
                }
                webView.webChromeClient = object : WebChromeClient() {
                    override fun onReceivedTitle(view: WebView, title: String?) {
                        navigation.title(title)
                    }
                }
                webView.loadUrl(request.url)
            } catch (_: RuntimeException) {
                navigation.fail(request.url, R.string.site_check_engine_unavailable)
            }
            host
        },
        onRelease = { host ->
            val webView = host.getChildAt(0) as? WebView
            if (webView != null) {
                webView.stopLoading()
                webView.webChromeClient = null
                webView.webViewClient = WebViewClient()
                host.removeView(webView)
                webView.destroy()
            }
        },
    )
}

@Composable
private fun GeckoSiteView(
    request: SiteRequest,
    modifier: Modifier,
    report: (SiteResult) -> Unit,
) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val host = FrameLayout(context)
            val navigation = SiteNavigation(request.url, report)
            val session = GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(true).build())
            try {
                session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                    override fun onLoadRequest(
                        session: GeckoSession,
                        request: GeckoSession.NavigationDelegate.LoadRequest,
                    ): GeckoResult<AllowOrDeny>? {
                        if (siteCheckUrl(request.uri) != null) return null
                        navigation.block()
                        return GeckoResult.fromValue(AllowOrDeny.DENY)
                    }

                    override fun onLocationChange(
                        session: GeckoSession,
                        url: String?,
                        perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                        hasUserGesture: Boolean,
                    ) {
                        if (url != null && siteCheckUrl(url) != null) navigation.location(url)
                    }

                    override fun onLoadError(
                        session: GeckoSession,
                        uri: String?,
                        error: WebRequestError,
                    ): GeckoResult<String>? {
                        navigation.fail(uri, R.string.site_check_engine_error, error.code)
                        return null
                    }
                }
                session.progressDelegate = object : GeckoSession.ProgressDelegate {
                    override fun onPageStart(session: GeckoSession, url: String) = navigation.start(url)
                    override fun onPageStop(session: GeckoSession, success: Boolean) = navigation.finish(null, success)
                }
                session.contentDelegate = object : GeckoSession.ContentDelegate {
                    override fun onTitleChange(session: GeckoSession, title: String?) = navigation.title(title)

                    override fun onCrash(session: GeckoSession) {
                        navigation.fail(null, R.string.site_check_engine_unavailable)
                    }
                }
                session.open(GeckoRuntime.getDefault(context.applicationContext))
                val view = GeckoView(context)
                view.setSession(session)
                host.addView(view, FrameLayout.LayoutParams(-1, -1))
                session.loadUri(request.url)
            } catch (_: RuntimeException) {
                session.close()
                navigation.fail(request.url, R.string.site_check_engine_unavailable)
            }
            host
        },
        onRelease = { host ->
            val geckoView = host.getChildAt(0) as? GeckoView
            geckoView?.releaseSession()?.close()
            host.removeAllViews()
        },
    )
}

private class SiteNavigation(
    initialUrl: String,
    private val report: (SiteResult) -> Unit,
) {
    private var result = SiteResult(initialUrl)
    private var failed = false

    fun start(url: String) {
        if (siteCheckUrl(url) == null) return
        failed = false
        update(SiteResult(url))
    }

    fun location(url: String) {
        update(result.copy(url = url))
    }

    fun title(title: String?) {
        update(result.copy(title = title))
    }

    fun finish(url: String?, success: Boolean) {
        if (failed || (url != null && siteCheckUrl(url) == null)) return
        update(
            result.copy(
                url = url ?: result.url,
                status = if (success) R.string.site_check_finished else R.string.site_check_failed,
            ),
        )
    }

    fun block() = fail(null, R.string.site_check_blocked_scheme)

    fun fail(url: String?, status: Int, code: Int? = null) {
        failed = true
        update(result.copy(url = url ?: result.url, status = status, code = code))
    }

    private fun update(newResult: SiteResult) {
        result = newResult
        report(result)
    }
}
