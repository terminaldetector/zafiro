package com.niki914.zafiro.app.ui.sitecheck

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.niki914.uikit.infra.nav.pageViewModel
import com.niki914.uikit.screen.ReportTitleBarCollapsed
import com.niki914.uikit.screen.zafiroScreenBottomPadding
import com.niki914.uikit.screen.zafiroScreenTopPadding
import com.niki914.zafiro.app.R

@Composable
internal fun SiteCheckContent(viewModel: SiteCheckViewModel = pageViewModel()) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val state by viewModel.uiStateFlow.collectAsState()

    ReportTitleBarCollapsed { false }

    LaunchedEffect(context, viewModel) {
        viewModel.uiEffect.collect { url ->
            val intent = Intent(Intent.ACTION_VIEW, url.toString().toUri()).setClassName(
                "com.terminaldetector.zephyr.direct",
                "com.terminaldetector.zephyr.direct.DirectBrowserActivity",
            )
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                viewModel.sendIntent(SiteCheckIntent.DirectUnavailable)
            } catch (_: SecurityException) {
                viewModel.sendIntent(SiteCheckIntent.DirectUnavailable)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = zafiroScreenTopPadding(8.dp),
                bottom = zafiroScreenBottomPadding(8.dp),
            ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = state.input,
            onValueChange = { viewModel.sendIntent(SiteCheckIntent.EditUrl(it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.site_check_url)) },
            singleLine = true,
            isError = state.inputError != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (engine in SiteEngine.entries) {
                FilterChip(
                    selected = state.engine == engine,
                    onClick = { viewModel.sendIntent(SiteCheckIntent.SelectEngine(engine)) },
                    label = { Text(stringResource(engine.title)) },
                )
            }
        }
        Button(onClick = {
            focusManager.clearFocus()
            viewModel.sendIntent(SiteCheckIntent.Start)
        }) {
            Text(stringResource(R.string.site_check_start))
        }
        TextButton(onClick = {
            focusManager.clearFocus()
            viewModel.sendIntent(SiteCheckIntent.OpenDirect)
        }) {
            Text(stringResource(R.string.site_check_direct))
        }
        Text(
            text = stringResource(R.string.site_check_direct_help),
            style = MaterialTheme.typography.bodySmall,
        )
        state.inputError?.let {
            Text(text = stringResource(it), color = MaterialTheme.colorScheme.error)
        }

        val request = state.request
        val result = state.result
        if (request != null && result != null) {
            val status = result.code?.let { stringResource(result.status, it) }
                ?: stringResource(result.status)
            Text(
                text = "${stringResource(request.engine.title)} · $status",
                style = MaterialTheme.typography.titleSmall,
            )
            result.title?.takeIf(String::isNotBlank)?.let {
                Text(text = it, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(result.url, maxLines = 2, overflow = TextOverflow.Ellipsis)

            key(request.id) {
                SiteEngineView(request, Modifier.fillMaxWidth().weight(1f)) {
                    viewModel.sendIntent(SiteCheckIntent.Report(request.id, it))
                }
            }
        }
    }
}
