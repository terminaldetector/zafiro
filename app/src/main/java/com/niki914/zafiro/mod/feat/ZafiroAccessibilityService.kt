package com.niki914.zafiro.mod.feat

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.api.telemetry.Metrics
import com.niki914.zafiro.app.screen.AppScreens
import com.niki914.zafiro.app.screen.PhonePointer
import com.niki914.zafiro.app.screen.VirtualDisplayCard
import com.niki914.zafiro.app.trigger.VoiceTaskActivity

class ZafiroAccessibilityService : AccessibilityService() {

    private var shortcutController: AccessibilityButtonController? = null
    private val voiceShortcut = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            startActivity(Intent(this@ZafiroAccessibilityService, VoiceTaskActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Metrics.markColdStart("service")
        serviceInfo = serviceInfo?.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        shortcutController?.unregisterAccessibilityButtonCallback(voiceShortcut)
        shortcutController = accessibilityButtonController.also {
            it.registerAccessibilityButtonCallback(voiceShortcut)
        }
        SystemAccessibilityDriver.attach(this)
        PhonePointer.attach(this)
        AppScreens.restoreCard()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
            type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ) {
            val displayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                event.displayId
            } else {
                Display.DEFAULT_DISPLAY
            }
            SystemAccessibilityDriver.recordUiEvent(displayId)
        }
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        shortcutController?.unregisterAccessibilityButtonCallback(voiceShortcut)
        shortcutController = null
        VirtualDisplayCard.hideOnMain()
        PhonePointer.detach()
        SystemAccessibilityDriver.detach()
        super.onDestroy()
    }
}
