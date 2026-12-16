// 保护：自动化工具不能更改辅助功能开关或在黑名单应用中操作。
package com.niki914.zafiro.app.screen

import com.niki914.zafiro.api.screen.ScreenRestrictions
import com.niki914.zafiro.api.screen.ShowTarget
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenRestrictionsPhoneScreenAccessTest {
    @After fun reset() {
        ScreenRestrictions.replace(emptySet())
        ScreenRestrictions.protectEditor(null)
    }

    @Test fun serviceSettingsStayManualWithAnEmptyBlockList() {
        for (pkg in listOf("com.android.settings", "com.miui.settings", "com.android.accessibilitymenu")) {
            assertEquals("MANUAL_SETTINGS_ONLY", launchDenial(ShowTarget.PackageName(pkg)))
            assertEquals("MANUAL_SETTINGS_ONLY", ScreenRestrictions.denied(pkg, input = true))
        }
        assertEquals("MANUAL_SETTINGS_ONLY", launchDenial(ShowTarget.Uri("android.settings.ACCESSIBILITY_SETTINGS")))
        assertNull(launchDenial(ShowTarget.PackageName("org.example.settings")))
    }

    @Test fun listProtectsExistingWindowAsWellAsFreshBrowserLaunch() {
        val input = mutableSetOf("org.browser")
        ScreenRestrictions.replace(input)
        input.clear()
        assertEquals("APP_BLOCKED", launchDenial(ShowTarget.PackageName("org.browser", "https://example.org")))
        assertEquals("APP_BLOCKED", ScreenRestrictions.denied("org.browser", false))
        assertNull(ScreenRestrictions.denied("org.browser.beta", false))
        ScreenRestrictions.replace(emptySet())
        assertNull(ScreenRestrictions.denied("org.browser", true))
    }

    @Test fun ownEditorCannotBeChangedByComputerUse() {
        ScreenRestrictions.protectEditor("org.client")
        assertEquals("MANUAL_SETTINGS_ONLY", ScreenRestrictions.denied("org.client", true))
        assertNull(ScreenRestrictions.denied("org.other", true))
        ScreenRestrictions.protectEditor(null)
        assertNull(ScreenRestrictions.denied("org.client", true))
    }
}
