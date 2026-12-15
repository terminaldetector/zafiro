package com.niki914.zafiro.app.ui.route

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.niki914.uikit.base.BaseTheme
import com.niki914.uikit.screen.ProvideZafiroScreenContentForPreview
import com.niki914.zafiro.app.ui.content.StartupPageContent
import com.niki914.zafiro.app.ui.model.StartupAssistantUi
import com.niki914.zafiro.app.ui.nav.OnboardingThemePage
import com.niki914.zafiro.app.ui.nav.ZafiroPage

@Composable
internal fun StartupPageRoute(
    startupAssistantUi: StartupAssistantUi,
    onPush: (ZafiroPage) -> Unit,
) {
    StartupPageContent(onContinue = { onPush(OnboardingThemePage) })
}

@Preview(name = "Zephyr Welcome", showBackground = true, widthDp = 420, heightDp = 900)
@Composable
private fun StartupPageRouteNormalPreview() {
    BaseTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            ProvideZafiroScreenContentForPreview(topPadding = 0.dp) {
                StartupPageContent(
                    onContinue = {},
                )
            }
        }
    }
}
