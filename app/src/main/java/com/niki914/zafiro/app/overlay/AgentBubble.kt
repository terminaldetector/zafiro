package com.niki914.zafiro.app.overlay

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PendingActions
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.trigger.LiveVoice
import com.niki914.zafiro.app.trigger.VoiceState
import com.niki914.zafiro.app.trigger.VoiceTaskActivity
import com.niki914.zafiro.remoteview.floatingball.FloatingBallActionButton
import com.niki914.zafiro.remoteview.floatingball.FloatingBallUiState

private enum class Phase(val label: Int) {
    Review(R.string.bubble_approve),
    Preparing(R.string.bubble_load),
    Speaking(R.string.bubble_speak),
    Paused(R.string.voice_paused),
    Listening(R.string.bubble_listen),
    Working(R.string.bubble_work),
    Idle(R.string.app_name),
}

private fun phase(agent: FloatingBallUiState, voice: VoiceState) = when {
    agent.isApprovalPending || voice.waitingApproval -> Phase.Review
    voice.speaking -> Phase.Speaking
    voice.paused -> Phase.Paused
    voice.active && !voice.ready -> Phase.Preparing
    voice.partial.isNotBlank() -> Phase.Listening
    agent.isStopEnabled || voice.working -> Phase.Working
    voice.active -> Phase.Listening
    else -> Phase.Idle
}

@Composable
internal fun AgentBubble(agent: FloatingBallUiState, onClick: () -> Unit) {
    val voice by LiveVoice.state.collectAsState()
    val phase = phase(agent, voice)
    val accent = if (phase == Phase.Review) Color(0xFFFFBE56) else Color(0xFF66FF8F)
    val icon = when (phase) {
        Phase.Review -> Icons.Rounded.PendingActions
        Phase.Preparing -> Icons.Rounded.HourglassTop
        Phase.Speaking -> Icons.Rounded.GraphicEq
        Phase.Paused -> Icons.Rounded.MicOff
        Phase.Listening -> Icons.Rounded.Mic
        Phase.Working -> Icons.Rounded.TouchApp
        Phase.Idle -> Icons.Rounded.Bolt
    }
    FloatingBallActionButton(
        icon = icon,
        onClick = onClick,
        contentDescription = stringResource(R.string.bubble_open) + ", " + stringResource(phase.label),
        backgroundColor = Color(0xFF08110D),
        contentColor = accent,
        border = BorderStroke(1.dp, accent.copy(alpha = if (voice.active) 1f else 0.48f)),
        iconSize = 25.dp,
    )
}

@Composable
internal fun AgentHeader(agent: FloatingBallUiState, collapse: () -> Unit) {
    val voice by LiveVoice.state.collectAsState()
    val context = LocalContext.current
    val phase = phase(agent, voice)
    val detail = when {
        voice.speaking -> stringResource(R.string.bubble_skip)
        voice.paused -> stringResource(R.string.voice_resume)
        voice.partial.isNotBlank() -> voice.partial
        voice.download != null -> "${voice.download}%"
        !agent.preview.isNullOrBlank() -> agent.preview.orEmpty()
        voice.active -> stringResource(R.string.app_name)
        else -> stringResource(R.string.bubble_voice)
    }
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f)
                .clickable(enabled = voice.speaking, onClickLabel = stringResource(R.string.voice_skip)) {
                    LiveVoice.skipReply.value++
                }
                .padding(start = 8.dp),
        ) {
            Text(stringResource(phase.label), style = MaterialTheme.typography.labelLarge, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = {
            if (voice.paused) {
                LiveVoice.togglePause()
            } else if (LiveVoice.state.value.active) {
                LiveVoice.stop(context)
            } else {
                collapse()
                context.startActivity(Intent(context, VoiceTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }) {
            Icon(
                if (voice.active && !voice.paused) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                stringResource(if (voice.paused) R.string.voice_resume else if (voice.active) R.string.voice_stop else R.string.voice_task_record),
            )
        }
    }
}
