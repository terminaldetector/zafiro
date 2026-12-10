package com.niki914.zafiro.app.ui.sitecheck

import androidx.annotation.StringRes
import com.niki914.uikit.base.ComposeMVIViewModel
import com.niki914.zafiro.app.R
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class SiteEngine(@StringRes val title: Int) {
    Chromium(R.string.site_check_chromium),
    Gecko(R.string.site_check_gecko),
}

internal fun siteCheckUrl(input: String): HttpUrl? =
    input.trim().toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }

internal data class SiteRequest(val id: Long, val engine: SiteEngine, val url: String)

internal data class SiteCheckState(
    val input: String = "",
    val engine: SiteEngine = SiteEngine.Chromium,
    val request: SiteRequest? = null,
    val result: SiteResult? = null,
    @StringRes val inputError: Int? = null,
)

internal data class SiteResult(
    val url: String,
    val title: String? = null,
    @StringRes val status: Int = R.string.site_check_loading,
    val code: Int? = null,
)

internal sealed interface SiteCheckIntent {
    data class EditUrl(val input: String) : SiteCheckIntent
    data class SelectEngine(val engine: SiteEngine) : SiteCheckIntent
    data object Start : SiteCheckIntent
    data object OpenDirect : SiteCheckIntent
    data object DirectUnavailable : SiteCheckIntent
    data class Report(val requestId: Long, val result: SiteResult) : SiteCheckIntent
}

internal class SiteCheckViewModel : ComposeMVIViewModel<SiteCheckIntent, SiteCheckState, HttpUrl>() {
    private var nextId = 0L

    override fun initUiState() = SiteCheckState()

    override suspend fun handleIntent(intent: SiteCheckIntent) {
        when (intent) {
            is SiteCheckIntent.EditUrl -> updateState { copy(input = intent.input, inputError = null) }
            is SiteCheckIntent.SelectEngine -> updateState { copy(engine = intent.engine) }
            SiteCheckIntent.Start -> start()
            SiteCheckIntent.OpenDirect -> openDirect()
            SiteCheckIntent.DirectUnavailable -> updateState {
                copy(inputError = R.string.site_check_direct_unavailable)
            }
            is SiteCheckIntent.Report -> {
                if (currentState.request?.id == intent.requestId) {
                    updateState { copy(result = intent.result) }
                }
            }
        }
    }

    private fun start() {
        val url = siteCheckUrl(currentState.input)
        if (url == null) {
            updateState { copy(inputError = R.string.site_check_invalid_url) }
            return
        }
        updateState {
            val request = SiteRequest(++nextId, engine, url.toString())
            copy(request = request, result = SiteResult(request.url), inputError = null)
        }
    }

    private fun openDirect() {
        val url = siteCheckUrl(currentState.input)
        when {
            url == null -> updateState { copy(inputError = R.string.site_check_invalid_url) }
            !url.isHttps -> updateState { copy(inputError = R.string.site_check_direct_https) }
            else -> {
                updateState { copy(inputError = null) }
                sendEffect(url)
            }
        }
    }
}
