package com.niki914.zafiro.app.trigger

import android.app.Activity
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.niki914.zafiro.business.permission.SessionPermissions

/** Android may report one assistant gesture through both the keyguard and a session. Main thread only. */
internal class HeadsetGesture {
    private var last: Long? = null

    enum class Action { Start, Interrupt, Resume, Ignore }

    fun accept(now: Long, state: VoiceState): Action {
        if (last?.let { now - it < 600 } == true) return Action.Ignore
        last = now
        return when {
            !state.active -> Action.Start
            !state.ready || !state.headset -> Action.Ignore
            state.paused -> Action.Resume
            state.speaking -> Action.Interrupt
            else -> Action.Ignore
        }
    }
}

private fun selected(context: Context) = VoiceInteractionService.isActiveService(
    context, ComponentName(context, ZephyrAssistant::class.java),
)

// Do not compete for the system's voice intent while the feature is off or another assistant owns it.
internal fun syncHeadsetIntents(context: Context, enabled: Boolean) {
    val component = ComponentName(context, HeadsetAssistantActivity::class.java)
    val state = if (enabled && Build.VERSION.SDK_INT >= 31 && selected(context)) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    } else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    val pm = context.packageManager
    if (pm.getComponentEnabledSetting(component) != state) {
        pm.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
    }
}

private object AssistantEntry {
    private val gestures = HeadsetGesture()

    // Only the system-bound assistant and signature-protected headset intents enter here.
    // The exported ACTION_ASSIST shortcut remains a prompt, even for an explicit intent.
    fun invoke(context: Context, allowPrompt: Boolean = false) {
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return
        if (!selected(context)) return
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio.mode != AudioManager.MODE_NORMAL) return
        val hasHeadset = Build.VERSION.SDK_INT >= 31 && runCatching {
            audio.availableCommunicationDevices.any { headsetType(it.type) }
        }.getOrDefault(false)
        if (!hasHeadset || !VoiceOutput.read(context).assistantGesture ||
            !SessionPermissions.canRecord(context) ||
            !context.getSharedPreferences("zephyr_audio", 0).getBoolean("auto_asr_setup", false)) {
            if (allowPrompt && context.getSystemService(PowerManager::class.java).isInteractive &&
                !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
                !LiveVoice.state.value.active) {
                val prompt = Intent(context, VoiceTaskActivity::class.java)
                    .setAction(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(prompt) }
            }
            return
        }
        when (gestures.accept(SystemClock.elapsedRealtime(), LiveVoice.state.value)) {
            HeadsetGesture.Action.Start -> LiveVoice.start(context, fromHeadset = true)
            HeadsetGesture.Action.Interrupt -> LiveVoice.skipReply.value++
            HeadsetGesture.Action.Resume -> LiveVoice.togglePause()
            HeadsetGesture.Action.Ignore -> Unit
        }
    }
}

class ZephyrAssistant : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        syncHeadsetIntents(this, VoiceOutput.read(this).assistantGesture)
    }

    override fun onShutdown() {
        syncHeadsetIntents(this, VoiceOutput.read(this).assistantGesture)
        super.onShutdown()
    }

    override fun onLaunchVoiceAssistFromKeyguard() = AssistantEntry.invoke(this)
}

class ZephyrAssistantSessions : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        object : VoiceInteractionSession(this) {
            override fun onCreate() {
                super.onCreate()
                setUiEnabled(false)
            }

            override fun onShow(args: Bundle?, showFlags: Int) {
                super.onShow(args, showFlags)
                // Never accept another app's request to start a local voice interaction.
                if (showFlags and (SHOW_SOURCE_ACTIVITY or SHOW_SOURCE_APPLICATION) == 0) {
                    AssistantEntry.invoke(this@ZephyrAssistantSessions, allowPrompt = true)
                }
                // Android must finish attaching the session before its token is released.
                Handler(Looper.getMainLooper()).post { finish() }
            }
        }
}

/** Some Android builds route the long press as a platform or Bluetooth voice intent. */
class HeadsetAssistantActivity : Activity() {
    override fun onResume() {
        super.onResume()
        when (intent.action) {
            Intent.ACTION_VOICE_COMMAND, RecognizerIntent.ACTION_VOICE_SEARCH_HANDS_FREE,
            RecognizerIntent.ACTION_WEB_SEARCH -> AssistantEntry.invoke(this)
        }
        finish()
    }
}

/** Required by VoiceInteractionServiceInfo. Keep Zephyr out of the system dictation picker.
 * Only LiveVoiceService owns audio capture. */
class ZephyrAssistantRecognition : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        listener.error(SpeechRecognizer.ERROR_CLIENT)
    }
    override fun onCancel(listener: Callback) = Unit
    override fun onStopListening(listener: Callback) = Unit
}
