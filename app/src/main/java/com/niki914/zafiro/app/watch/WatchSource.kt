package com.niki914.zafiro.app.watch

import com.niki914.xsettings.XSettings
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.app.screen.AppScreens
import com.niki914.zafiro.app.screen.VirtualDisplayScreen
import com.niki914.zafiro.repo.SharedHttp
import com.niki914.zafiro.service.findService
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.StringReader
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.xml.parsers.SAXParserFactory

internal class WatchClosed : Exception()

/** One instance per task. Calls are serialized by the polling job on the IO dispatcher. */
internal class WatchSource(private val owner: String, private val rule: WatchRule) {
    private var boundScreen: VirtualDisplayScreen? = null
    private var boundPackage: String? = null

    suspend fun sample(): List<String> {
        currentCoroutineContext().ensureActive()
        val result = when (rule.kind) {
            "rss" -> feedTitles(fetch(rule.source))
            "json" -> {
                val body = fetch(rule.source)
                val value = jsonValue(body, rule.field)
                // A GitHub run is completed on both success and failure.
                val conclusion = if (rule.brief == BriefTopic.Build && rule.field.substringAfterLast('.') == "status" &&
                    value == "completed") {
                    runCatching { jsonValue(body, rule.field.removeSuffix("status") + "conclusion") }.getOrNull()
                } else null
                listOf(conclusion ?: value)
            }
            "screen" -> screenLabels()
            else -> error("Not a polling task")
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    private fun screenLabels(): List<String> {
        val screen = ownedScreen()
        val packageName = screen.currentContext().packageName?.takeIf { it.isNotBlank() } ?: throw WatchClosed()
        if (boundScreen != null && (screen !== boundScreen || packageName != boundPackage)) throw WatchClosed()
        boundScreen = screen
        boundPackage = packageName
        val labels = screen.port.observeLabels(packageName) ?: throw IOException("Window is not readable")
        if (ownedScreen() !== screen || screen.currentContext().packageName != packageName) throw WatchClosed()
        val matches = labels.asSequence().flatMap { it.lineSequence() }.map { it.trim() }
            .filter { it.contains(rule.match, ignoreCase = true) }.take(if (rule.brief == null) 1 else 2).toList()
        if (rule.brief != null) return listOfNotNull(matches.singleOrNull()?.takeIf { it.length <= 120 })
        return matches.map { it.take(500) }
    }

    private fun ownedScreen(): VirtualDisplayScreen {
        if (owner.isBlank() || rule.match.isBlank() ||
            findService<XSettings>()?.phoneUseConsentGranted?.value != true ||
            !SystemAccessibilityDriver.isConnected
        ) throw WatchClosed()
        val screen = AppScreens.get(ScreenId(rule.source), owner) as? VirtualDisplayScreen ?: throw WatchClosed()
        if (screen.ownerConversationId != owner) throw WatchClosed()
        return screen
    }
}

private const val MAX_BODY = 512L * 1024

private val watchClient by lazy {
    SharedHttp.client.newBuilder()
        .callTimeout(12, TimeUnit.SECONDS)
        .connectTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val addresses = Dns.SYSTEM.lookup(hostname)
                if (addresses.isEmpty() || !addresses.all(::isPublicAddress)) throw UnknownHostException()
                return addresses
            }
        })
        // A remote proxy resolves independently. Fail closed if one is configured for this URL.
        .proxySelector(object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> {
                val routes = ProxySelector.getDefault()?.select(uri) ?: throw IOException("Unknown proxy policy")
                if (routes.isEmpty() || routes.any { it.type() != Proxy.Type.DIRECT }) throw IOException("Proxy unsupported")
                return routes
            }

            override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
        })
        .build()
}

internal fun isPublicAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress
    ) return false
    val bytes = address.address
    fun octet(index: Int) = bytes[index].toInt() and 255
    val a = octet(0)
    val b = octet(1)
    val c = octet(2)
    if (bytes.size == 16) {
        // Global IPv6 unicast only. Exclude transition, benchmark and documentation ranges.
        return a in 0x20..0x3f && !(a == 0x20 && (b == 2 ||
            b == 1 && (c < 2 || c == 0x0d && octet(3) == 0xb8))) &&
            !(a == 0x3f && b == 0xff && c <= 0x0f)
    }
    return a in 1..223 && !(a == 100 && b in 64..127) &&
        !(a == 192 && (b == 0 && c in setOf(0, 2) || b == 88 && c == 99)) &&
        !(a == 198 && (b in 18..19 || b == 51 && c == 100)) && !(a == 203 && b == 0 && c == 113)
}

private val secretParams = setOf("key", "apikey", "token", "accesstoken", "authtoken", "auth", "authorization",
    "password", "secret", "signature", "xamzsignature", "xgoogsignature")

internal fun watchUrl(source: String): HttpUrl {
    val url = source.toHttpUrl()
    require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
    require(url.queryParameterNames.none { it.lowercase().replace("_", "").replace("-", "") in secretParams })
    val host = url.host.trimEnd('.')
    require(host != "localhost" && !host.endsWith(".localhost") && !host.endsWith(".local"))
    // Some HTTP client versions skip custom DNS for IP literals.
    if (':' in host || host.all { it == '.' || it in '0'..'9' }) {
        require(isPublicAddress(InetAddress.getByName(host)))
    }
    return url
}

private fun fetch(source: String): String {
    val request = Request.Builder().url(watchUrl(source)).build()
    return watchClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        val body = response.body ?: throw IOException("Empty response")
        if (body.contentLength() > MAX_BODY || body.source().request(MAX_BODY + 1)) {
            throw IOException("Watch response is too large")
        }
        body.string()
    }
}

internal fun feedTitles(xml: String): List<String> {
    // Reject the DTD before parsing the same decoded characters, even on Android's SAX implementation.
    require(!xml.contains("<!DOCTYPE", ignoreCase = true))
    val titles = mutableListOf<String>()
    val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
    parser.parse(InputSource(StringReader(xml)), object : DefaultHandler() {
        private var depth = 0
        private var entryDepth = 0
        private var entryNamespace = ""
        private var inTitle = false
        private val title = StringBuilder()

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw SAXException("External entities disabled")

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            depth++
            require(depth <= 64)
            if (depth == 1) require(localName in setOf("rss", "feed", "RDF"))
            if (entryDepth == 0 && localName in setOf("item", "entry")) {
                entryDepth = depth
                entryNamespace = uri
            } else if (entryDepth > 0 && depth == entryDepth + 1 && uri == entryNamespace &&
                localName == "title" && titles.size < 200
            ) {
                title.clear()
                inTitle = true
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (inTitle && title.length < 500) title.append(ch, start, minOf(500 - title.length, length))
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            if (inTitle && depth == entryDepth + 1) {
                title.toString().trim().replace(Regex("\\s+"), " ").takeIf { it.isNotEmpty() }?.let(titles::add)
                inTitle = false
            }
            if (depth == entryDepth) entryDepth = 0
            depth--
        }
    })
    return titles
}
