package com.niki914.zafiro.app.overlay

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.PowerManager
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.ViewConfiguration
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.api.AgentManager
import com.niki914.zafiro.api.TurnStart
import com.niki914.zafiro.api.model.Draft
import com.niki914.zafiro.app.parallel.ParallelTasks
import com.niki914.zafiro.app.parallel.TaskRouting
import com.niki914.zafiro.app.parallel.TextDispatch
import com.niki914.zafiro.app.trigger.VoiceOutput
import com.niki914.zafiro.app.parallel.dispatchText
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.trigger.LiveVoice
import com.niki914.zafiro.remoteview.floatingball.FloatingBallTokens
import com.niki914.zafiro.remoteview.floatingball.FloatingBallViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** A single-line IME window. Only an explicit tap gives the editor keyboard focus. */
internal class FloatingTextLine(
    private val context: Context,
    private val wm: WindowManager,
    private val ball: FloatingBallTouchLayout,
    private val manager: AgentManager,
) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    private val idleFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_SECURE
    private val params = WindowManager.LayoutParams(dp(184), dp(44),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, idleFlags, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        windowAnimations = 0
    }
    private val ime get() = context.getSystemService(InputMethodManager::class.java)
    private val green = Color.rgb(124, 255, 165)
    private val row = object : LinearLayout(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_OUTSIDE && editing != null) finish()
            return super.dispatchTouchEvent(event)
        }
    }
    private val label = object : TextView(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var startX = 0f
        private var startY = 0f
        private var moved = false
        private var owner: Agent? = null

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    moved = false
                    owner = manager.main
                    isPressed = true
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                    owner = null
                    isPressed = false
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (dx * dx + dy * dy > slop * slop) moved = true
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        isPressed = false
                        val target = owner
                        owner = null
                        if (target !== manager.main || !collapsed || !unlocked() || editing != null) return true
                        if (!moved) return performClick()
                        val scale = resources.displayMetrics.density
                        val swipe = lineSwipe(dx / scale, dy / scale, event.eventTime - event.downTime)
                        if (swipe != null && VoiceOutput.read(context).gestures && handleSwipe(swipe)) {
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        }
                    }
                }
            }
            return true
        }

        override fun performClick(): Boolean = super.performClick()
    }
    private val editor = object : EditText(context) {
        override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                finish()
                return true
            }
            return super.onKeyPreIme(keyCode, event)
        }
    }
    private val send = TextView(context)
    private var editing: Agent? = null
    private var collapsed = false
    private var registered = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                finish()
                row.visibility = View.GONE
            } else position()
        }
    }

    fun attach(owner: OverlayLifecycleOwner, vm: FloatingBallViewModel) {
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = GradientDrawable().apply {
            setColor(Color.rgb(10, 25, 18))
            cornerRadius = dp(22).toFloat()
            setStroke(dp(1), Color.argb(125, 103, 255, 155))
        }
        row.setPadding(dp(13), 0, dp(4), 0)
        label.apply {
            setTextColor(green)
            textSize = 14f
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { begin() }
            listOf(
                LineSwipe.Next to R.string.shift_next, LineSwipe.Previous to R.string.shift_previous,
                LineSwipe.Brief to R.string.shift_summary, LineSwipe.Silence to R.string.voice_skip,
            ).forEach { (action, name) ->
                ViewCompat.addAccessibilityAction(this, context.getString(name)) { _, _ ->
                    collapsed && unlocked() && editing == null && VoiceOutput.read(context).gestures && handleSwipe(action)
                }
            }
        }
        editor.apply {
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            textSize = 15f
            background = null
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setHint(R.string.voice_line_message)
            setOnEditorActionListener { _, action, event ->
                val isSubmit = action == EditorInfo.IME_ACTION_SEND ||
                    event?.let { it.keyCode == KeyEvent.KEYCODE_ENTER && it.action == KeyEvent.ACTION_DOWN } == true
                if (isSubmit) submit()
                isSubmit
            }
            visibility = View.GONE
        }
        send.apply {
            textSize = 21f
            text = "↑"
            gravity = Gravity.CENTER
            setTextColor(green)
            contentDescription = context.getString(R.string.voice_line_send)
            setOnClickListener { submit() }
            visibility = View.GONE
        }
        row.addView(label, LinearLayout.LayoutParams(0, -1, 1f))
        row.addView(editor, LinearLayout.LayoutParams(0, -1, 1f))
        row.addView(send, LinearLayout.LayoutParams(dp(44), -1))
        row.visibility = View.GONE
        wm.addView(row, params)
        ContextCompat.registerReceiver(context, screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
        ball.onBallMoved = ::position
        owner.lifecycleScope.launch {
            combine(vm.uiStateFlow, LiveVoice.state, manager.mainFlow) { ui, voice, agent ->
                if (editing != null && editing !== agent) finish()
                collapsed = ui.ballState.isCollapsed && !ui.isApprovalPending
                when {
                    voice.paused -> context.getString(R.string.voice_paused)
                    voice.partial.isNotBlank() -> voice.partial.takeLast(32)
                    voice.speaking -> voice.spoken
                    voice.queued.isNotBlank() -> voice.queued
                    voice.download != null -> context.getString(R.string.voice_download, voice.download)
                    voice.dialogue.isNotBlank() -> voice.dialogue.substringAfterLast('\n')
                    ui.isStopEnabled -> context.getString(R.string.bubble_work)
                    voice.active -> context.getString(R.string.bubble_listen)
                    else -> context.getString(R.string.voice_line_message)
                }
            }.collect {
                label.text = it.replace('\n', ' ')
                if (!collapsed && editing != null) finish()
                position()
            }
        }
    }

    private fun unlocked() = !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
        context.getSystemService(PowerManager::class.java).isInteractive

    private fun position() {
        if (!row.isAttachedToWindow) return
        val metrics = context.resources.displayMetrics
        val diameter = (FloatingBallTokens.buttonDiameter * metrics.density).toInt()
        val width = minOf(dp(if (editing == null) 184 else 272), metrics.widthPixels - diameter - dp(16))
        if (!collapsed || width < dp(90) || !unlocked()) {
            row.visibility = View.GONE
            return
        }
        row.visibility = View.VISIBLE
        val left = if (ball.ballX + diameter / 2 < metrics.widthPixels / 2) ball.ballX + diameter + dp(6)
            else ball.ballX - width - dp(6)
        val x = left.coerceIn(dp(4), metrics.widthPixels - width - dp(4))
        val y = if (editing == null) ball.ballY + (diameter - params.height) / 2
            else minOf(ball.ballY, metrics.heightPixels / 3)
        val flags = if (editing == null) idleFlags else
            (idleFlags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        if (x == params.x && y == params.y && width == params.width && flags == params.flags) return
        params.width = width
        params.flags = flags
        params.x = x
        params.y = y
        runCatching { wm.updateViewLayout(row, params) }
    }

    private fun handleSwipe(action: LineSwipe): Boolean {
        val voice = LiveVoice.state.value
        return when (action) {
            LineSwipe.Next, LineSwipe.Previous -> {
                // Use the same ordered media queue as spoken commands, with no model or activity launch.
                val command = context.getString(if (action == LineSwipe.Next) R.string.shift_next else R.string.shift_previous)
                if (TaskRouting.player(command) == null) return false
                ParallelTasks.start(manager.main, command)
            }
            LineSwipe.Brief -> {
                if (!voice.ready || voice.paused || LiveVoice.owner !== manager.main) return false
                LiveVoice.readBrief?.invoke() ?: return false
                true
            }
            LineSwipe.Silence -> {
                if (!voice.speaking || LiveVoice.owner !== manager.main) return false
                LiveVoice.skipReply.value++
                true
            }
        }
    }

    private fun begin() {
        if (!unlocked()) return
        editing = manager.main
        label.visibility = View.GONE
        editor.visibility = View.VISIBLE
        send.visibility = View.VISIBLE
        position()
        editor.requestFocus()
        editor.postDelayed({ if (editing != null) ime.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }, 120L)
    }

    private fun submit() {
        val agent = editing ?: return
        if (!unlocked() || manager.main !== agent) return finish()
        val message = editor.text.toString().trim()
        if (message.isEmpty()) return finish()
        fun handle(forceBusy: Boolean): Boolean {
            when (dispatchText(agent, message, forceBusy)) {
                TextDispatch.Main -> return false
                TextDispatch.InChat, TextDispatch.Accepted -> finish()
                TextDispatch.Full -> editor.error = context.getString(R.string.voice_parallel_failed)
                TextDispatch.DeferredUnavailable -> editor.error = context.getString(R.string.parallel_wait)
            }
            return true
        }
        if (handle(false)) return
        val draft = agent.draft.value
        val result = try {
            agent.updateDraft { Draft(text = message) }
            agent.stream("overlay")
        } finally {
            agent.updateDraft { draft }
        }
        if (result == TurnStart.Started) finish()
        else if (result != TurnStart.Busy || !handle(true)) editor.error = context.getString(R.string.parallel_wait)
    }

    private fun finish() {
        editing = null
        ime.hideSoftInputFromWindow(row.windowToken, 0)
        editor.clearFocus()
        editor.setText("")
        editor.error = null
        editor.visibility = View.GONE
        send.visibility = View.GONE
        label.visibility = View.VISIBLE
        position()
    }

    fun detach() {
        ball.onBallMoved = null
        if (registered) context.unregisterReceiver(screen)
        if (row.isAttachedToWindow) wm.removeViewImmediate(row)
    }
}
