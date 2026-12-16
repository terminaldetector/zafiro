package com.niki914.zafiro.accessibility.port

import android.view.Display
import com.niki914.zafiro.accessibility.driver.AccessibilityDriver
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.api.screen.DefaultDisplayPort as IDefaultDisplayPort

open class DefaultDisplayPort(
    driver: AccessibilityDriver = SystemAccessibilityDriver,
) : A11yDisplayPort(Display.DEFAULT_DISPLAY, driver), IDefaultDisplayPort
