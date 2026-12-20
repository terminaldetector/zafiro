package com.niki914.zafiro.app.trigger

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.niki914.zafiro.app.MainActivity

/** Shortcuts can show the chat prompt. An exported ASSIST intent never starts the microphone. */
class VoiceTaskActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LiveVoice.overlayRequest = intent.action != Intent.ACTION_ASSIST &&
            intent.component?.className == VoiceTaskActivity::class.java.name
        LiveVoice.shortcut.value = true
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }
}
