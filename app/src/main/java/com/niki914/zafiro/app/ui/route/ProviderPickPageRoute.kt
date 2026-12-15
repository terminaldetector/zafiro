package com.niki914.zafiro.app.ui.route

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.niki914.zafiro.app.ui.content.ProviderSelectionPageContent
import com.niki914.zafiro.app.ui.content.SelectionOption
import com.niki914.zafiro.app.ui.model.ProviderPool
import com.niki914.zafiro.app.ui.model.ProviderSpecs
import com.niki914.zafiro.app.ui.nav.ConfigurePage
import com.niki914.zafiro.app.ui.nav.TextTitle
import com.niki914.zafiro.app.ui.nav.ZafiroPage

@Composable
internal fun ProviderPickPageRoute(onPush: (ZafiroPage) -> Unit) {
    ProviderPicker { id, title ->
        onPush(ConfigurePage(providerId = id, explicitTitleSpec = TextTitle(title)))
    }
}

@Composable
internal fun ProviderPicker(onSelect: (id: String, title: String) -> Unit) {
    ProviderSelectionPageContent(
        groups = ProviderPool.entries.map { pool ->
            stringResource(pool.titleRes) to ProviderSpecs.all.filter { it.pool == pool }.map { spec ->
                val title = spec.brandNameRes?.let { stringResource(it) } ?: spec.brandName
                val colors = providerButtonColorsOrNull(spec)
                SelectionOption(
                    id = spec.id,
                    title = title,
                    summary = spec.summaryRes?.let { stringResource(it) },
                    leadingIconRes = spec.iconRes,
                    tintLeadingIcon = spec.tintIcon,
                    darkContainerColor = colors?.darkContainerColor,
                    lightContainerColor = colors?.lightContainerColor,
                    darkContentColor = colors?.darkContentColor,
                    lightContentColor = colors?.lightContentColor,
                    darkIconColor = colors?.darkIconColor,
                    lightIconColor = colors?.lightIconColor,
                    onClick = { onSelect(spec.id, title) },
                )
            }
        },
    )
}
