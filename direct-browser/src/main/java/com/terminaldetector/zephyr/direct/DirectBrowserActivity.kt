package com.terminaldetector.zephyr.direct

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Locale

class DirectBrowserActivity : Activity() {
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private lateinit var status: TextView
    private var browser: WebView? = null
    private var confirmation: AlertDialog? = null
    @Volatile
    private var sessionNetwork: Network? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) = checkRoute()

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
            checkRoute()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        connectivity.registerDefaultNetworkCallback(networkCallback)
        confirmAddress(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        confirmAddress(intent)
    }

    private fun confirmAddress(intent: Intent) {
        confirmation?.dismiss()
        closeBrowser()
        status = TextView(this).apply { setPadding(24, 24, 24, 24) }
        setContentView(status)
        val address = intent.data
        val origin = address?.let(Origin::parse)
        if (intent.action != Intent.ACTION_VIEW || address == null || origin == null) {
            status.setText(R.string.direct_invalid_address)
            return
        }

        confirmation = AlertDialog.Builder(this)
            .setTitle(R.string.direct_browser_name)
            .setMessage(getString(R.string.direct_confirm, origin.host))
            .setPositiveButton(R.string.direct_open) { _, _ -> open(address, origin) }
            .setNegativeButton(R.string.direct_close) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun open(address: Uri, origin: Origin) {
        val network = directNetwork()
        if (network == null || !connectivity.bindProcessToNetwork(network)) {
            status.setText(R.string.direct_unavailable)
            return
        }
        sessionNetwork = network
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(layout)
        layout.addView(status)
        status.text = origin.host
        val view = WebView(this)
        browser = view
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
        }
        view.webViewClient = object : WebViewClient() {
            private var loadFailed = false

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                loadFailed = false
                if (Origin.parse(Uri.parse(url)) != origin) {
                    loadFailed = true
                    view.stopLoading()
                    status.setText(R.string.direct_redirect_blocked)
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.isForMainFrame && Origin.parse(request.url) != origin) {
                    status.setText(R.string.direct_redirect_blocked)
                    return true
                }
                return !routeAvailable()
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                if (routeAvailable() && (!request.isForMainFrame || Origin.parse(request.url) == origin)) {
                    return null
                }
                return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!loadFailed && Origin.parse(Uri.parse(url)) == origin) {
                    status.text = view.title?.takeIf(String::isNotBlank) ?: origin.host
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) reportLoadError()
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                if (request.isForMainFrame) reportLoadError()
            }

            private fun reportLoadError() {
                loadFailed = true
                status.text = getString(R.string.direct_page_error, origin.host)
            }
        }
        layout.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        view.loadUrl(address.toString())
    }

    private fun directNetwork(): Network? {
        val network = connectivity.activeNetwork ?: return null
        val caps = connectivity.getNetworkCapabilities(network) ?: return null
        return network.takeIf {
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }

    private fun routeAvailable(): Boolean = sessionNetwork?.let { it == directNetwork() } ?: false

    private fun checkRoute() = runOnUiThread {
        if (sessionNetwork != null && !routeAvailable()) {
            closeBrowser()
            status.setText(R.string.direct_unavailable)
        }
    }

    private fun closeBrowser() {
        val wasBound = sessionNetwork != null
        sessionNetwork = null
        browser?.let { view ->
            view.stopLoading()
            (view.parent as? LinearLayout)?.removeView(view)
            view.destroy()
        }
        browser = null
        if (wasBound) connectivity.bindProcessToNetwork(null)
    }

    override fun onDestroy() {
        connectivity.unregisterNetworkCallback(networkCallback)
        confirmation?.dismiss()
        closeBrowser()
        super.onDestroy()
    }

    private data class Origin(val host: String, val port: Int) {
        companion object {
            fun parse(uri: Uri): Origin? {
                val url = runCatching { URI(uri.toString()) }.getOrNull() ?: return null
                if (!url.scheme.equals("https", ignoreCase = true) || url.rawUserInfo != null) return null
                val host = url.host?.lowercase(Locale.ROOT) ?: return null
                val port = url.port.takeIf { it != -1 } ?: 443
                if (port !in 1..65535) return null
                return Origin(host, port)
            }
        }
    }
}
