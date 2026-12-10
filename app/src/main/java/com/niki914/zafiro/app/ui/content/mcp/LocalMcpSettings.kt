package com.niki914.zafiro.app.ui.content.mcp

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.niki914.uikit.dialog.ZafiroDialog
import com.niki914.uikit.dialog.ZafiroDialogButton
import com.niki914.uikit.infra.component.SettingsConnectedGroup
import com.niki914.uikit.infra.component.SettingsListItem
import com.niki914.zafiro.api.McpServiceStatus
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.ui.model.McpServiceSettingsIntent
import com.niki914.zafiro.app.ui.model.McpServiceSettingsUiState

@Composable
internal fun LocalMcpSettings(
    uiState: McpServiceSettingsUiState,
    sendIntent: (McpServiceSettingsIntent) -> Unit,
    onCopy: (String) -> Unit,
    localToken: () -> String?,
) {
    val status = uiState.localStatus
    SettingsConnectedGroup(title = stringResource(R.string.local_mcp_title)) {
        item { shape, standalone, _ ->
            val canStop = status is McpServiceStatus.Running || status == McpServiceStatus.Starting
            SettingsListItem(
                title = stringResource(if (canStop) R.string.local_mcp_stop else R.string.local_mcp_start),
                summary = when (status) {
                    McpServiceStatus.Starting -> stringResource(R.string.mcp_service_status_starting)
                    is McpServiceStatus.Error -> status.message
                    else -> stringResource(R.string.local_mcp_summary)
                },
                shape = shape,
                isStandaloneCard = standalone,
                onClick = { sendIntent(McpServiceSettingsIntent.ToggleLocalService) },
            )
        }
        if (status is McpServiceStatus.Running) {
            item { shape, standalone, _ ->
                val url = "http://${status.host}:${status.port}/mcp"
                SettingsListItem(
                    title = stringResource(R.string.local_mcp_copy_url),
                    summary = url,
                    shape = shape,
                    isStandaloneCard = standalone,
                    onClick = { onCopy(url) },
                )
            }
            item { shape, standalone, _ ->
                SettingsListItem(
                    title = stringResource(R.string.local_mcp_copy_token),
                    shape = shape,
                    isStandaloneCard = standalone,
                    onClick = { localToken()?.let(onCopy) },
                )
            }
        }
        item { shape, standalone, _ ->
            SettingsListItem(
                title = stringResource(R.string.local_mcp_refresh),
                summary = stringResource(R.string.local_mcp_proposal_hint),
                shape = shape,
                isStandaloneCard = standalone,
                onClick = { sendIntent(McpServiceSettingsIntent.ReloadLocalTools) },
            )
        }
        uiState.localTools.forEach { tool ->
            item { shape, standalone, _ ->
                SettingsListItem(
                    title = tool.name,
                    summary = tool.description.ifBlank {
                        stringResource(R.string.local_mcp_pending)
                    },
                    currentState = stringResource(
                        if (tool.enabled) R.string.local_mcp_approved else R.string.local_mcp_review,
                    ),
                    shape = shape,
                    isStandaloneCard = standalone,
                    onClick = { sendIntent(McpServiceSettingsIntent.ReviewLocalTool(tool)) },
                )
            }
        }
    }

    val tool = uiState.localReview ?: return
    val isReviewing = uiState.isReviewingLocalTool
    val close = {
        if (!isReviewing) sendIntent(McpServiceSettingsIntent.DismissLocalReview)
    }
    ZafiroDialog(
        visible = true,
        onDismissRequest = close,
        title = { Text(text = tool.name, style = MaterialTheme.typography.headlineSmall) },
        content = {
            if (!tool.enabled) Text(text = stringResource(R.string.local_mcp_review_prompt))
            SelectionContainer(modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                Text(text = tool.code, fontFamily = FontFamily.Monospace)
            }
            if (isReviewing) Text(text = stringResource(R.string.local_mcp_checking))
            uiState.localError?.let { Text(text = it, color = MaterialTheme.colorScheme.error) }
        },
        actions = {
            if (!isReviewing) {
                ZafiroDialogButton(
                    text = stringResource(R.string.local_mcp_remove),
                    onClick = { sendIntent(McpServiceSettingsIntent.DeleteLocalTool) },
                    isPrimary = false,
                )
                ZafiroDialogButton(
                    text = stringResource(R.string.local_mcp_close),
                    onClick = close,
                    isPrimary = tool.enabled,
                )
                if (!tool.enabled) {
                    ZafiroDialogButton(
                        text = stringResource(R.string.local_mcp_approve),
                        onClick = { sendIntent(McpServiceSettingsIntent.PublishLocalTool) },
                        isPrimary = true,
                    )
                }
            }
        },
    )
}
