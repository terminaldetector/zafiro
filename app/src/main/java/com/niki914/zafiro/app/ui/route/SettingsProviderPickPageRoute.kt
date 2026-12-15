package com.niki914.zafiro.app.ui.route

import androidx.compose.runtime.Composable
import com.niki914.zafiro.app.ui.nav.SavedConfigDetailPage
import com.niki914.zafiro.app.ui.nav.ZafiroPage

@Composable
internal fun SettingsProviderPickPageRoute(onPush: (ZafiroPage) -> Unit) {
    ProviderPicker { id, title ->
        onPush(SavedConfigDetailPage(configId = null, configName = title, providerId = id))
    }
}
