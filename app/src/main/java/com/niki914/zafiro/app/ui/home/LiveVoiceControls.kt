package com.niki914.zafiro.app.ui.home

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.niki914.uikit.control.ZafiroSwitch
import com.niki914.uikit.dialog.ZafiroDialog
import com.niki914.uikit.dialog.ZafiroDialogButton
import com.niki914.uikit.infra.component.ZafiroChip
import com.niki914.uikit.infra.nav.pageViewModel
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.trigger.LiveVoice
import com.niki914.zafiro.app.ui.helper.ZafiroToast
import com.niki914.zafiro.app.ui.model.FloatingBallSettingsIntent
import com.niki914.zafiro.app.ui.model.FloatingBallSettingsViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val ENGLISH = "english"
private const val PRECISE_ASR = "precise_asr"
private const val HIDE_VOICE_HINT = "hide_voice_hint"

@Composable
internal fun rememberVoiceClick(visible: Boolean): () -> Unit {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("zephyr_voice", Context.MODE_PRIVATE) }
    val audio = remember(context) { context.getSharedPreferences("zephyr_audio", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val shortcut by LiveVoice.shortcut.collectAsState()
    var prompt by rememberSaveable { mutableStateOf(false) }
    var english by rememberSaveable { mutableStateOf(false) }
    var precise by rememberSaveable { mutableStateOf(false) }
    var hideHint by rememberSaveable { mutableStateOf(false) }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (!visible || LiveVoice.state.value.active) return@rememberLauncherForActivityResult
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ZafiroToast.show(R.string.voice_mic_error)
            return@rememberLauncherForActivityResult
        }
        val hideAfterStart = hideHint
        preferences.edit().putBoolean(ENGLISH, english).apply()
        audio.edit().putBoolean(PRECISE_ASR, precise).apply()
        LiveVoice.start(context)
        scope.launch {
            // A denied or failed start must never suppress the explanation.
            val state = LiveVoice.state.first { !it.active || it.ready }
            if (state.active && state.ready) preferences.edit().putBoolean(HIDE_VOICE_HINT, hideAfterStart).apply()
        }
    }

    fun requestPermissions() {
        prompt = false
        val required = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) required.add(Manifest.permission.POST_NOTIFICATIONS)
        permissions.launch(required.toTypedArray())
    }

    fun begin(userTappedMicrophone: Boolean) {
        english = preferences.getBoolean(ENGLISH, false)
        precise = audio.getBoolean(PRECISE_ASR, false)
        hideHint = preferences.getBoolean(HIDE_VOICE_HINT, false)
        if (userTappedMicrophone && hideHint) requestPermissions() else prompt = true
    }

    LaunchedEffect(shortcut, visible) {
        if (visible && shortcut) {
            val fromOverlay = LiveVoice.overlayRequest
            LiveVoice.overlayRequest = false
            LiveVoice.shortcut.value = false
            if (!LiveVoice.state.value.active) begin(userTappedMicrophone = fromOverlay)
        }
    }

    ZafiroDialog(
        visible = prompt && visible,
        onDismissRequest = { prompt = false },
        title = {
            Text(stringResource(R.string.voice_task_title), style = MaterialTheme.typography.headlineSmall)
        },
        text = {
            Column(Modifier.heightIn(max = 410.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (useEnglish in listOf(false, true)) {
                        ZafiroChip(
                            selected = english == useEnglish,
                            onClick = { english = useEnglish },
                            label = stringResource(if (useEnglish) R.string.voice_english else R.string.voice_russian),
                            modifier = Modifier.weight(1f).semantics { selected = english == useEnglish },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .toggleable(precise, role = Role.Switch) { precise = it },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(R.string.voice_noise_filter), style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(R.string.voice_noise_filter_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ZafiroSwitch(checked = precise, onCheckedChange = null)
                }
                Text(
                    listOf(
                        stringResource(if (english) R.string.voice_consent_english else R.string.voice_consent_russian),
                        stringResource(R.string.voice_consent),
                    ).joinToString("\n\n"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth().toggleable(hideHint, role = Role.Checkbox) { hideHint = it }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Checkbox(checked = hideHint, onCheckedChange = null)
                    Text(stringResource(R.string.voice_hide_hint), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        actions = {
            ZafiroDialogButton(text = stringResource(R.string.dialog_cancel), onClick = { prompt = false })
            ZafiroDialogButton(
                text = stringResource(R.string.voice_task_record),
                onClick = { requestPermissions() },
                isPrimary = true,
            )
        },
    )
    return {
        if (LiveVoice.state.value.active) LiveVoice.stop(context) else begin(userTappedMicrophone = true)
    }
}

@Composable
internal fun VoiceStrip() {
    val voice = LiveVoice.state.collectAsState().value
    if (!voice.active && voice.error == null) return
    val context = LocalContext.current
    val accent = when {
        voice.waitingApproval -> Color(0xFFFFCE77)
        voice.paused -> Color(0xFFBCC7C1)
        voice.speaking -> Color(0xFF83EDDB)
        else -> Color(0xFF7AFFA4)
    }
    val english = if (voice.active) voice.english else remember(context) {
        context.getSharedPreferences("zephyr_voice", Context.MODE_PRIVATE).getBoolean(ENGLISH, false)
    }
    val status = when {
        !voice.active -> R.string.voice_unavailable
        voice.paused -> R.string.voice_paused
        !voice.ready -> R.string.bubble_load
        voice.speaking -> R.string.bubble_speak
        voice.partial.isNotBlank() -> R.string.voice_hearing
        voice.waitingApproval -> R.string.bubble_approve
        voice.working -> R.string.voice_live_work
        else -> R.string.bubble_listen
    }
    val caption = when {
        voice.error != null -> stringResource(voice.error)
        voice.paused -> stringResource(R.string.voice_resume_hint)
        voice.download != null -> stringResource(R.string.voice_download, voice.download)
        !voice.ready -> stringResource(R.string.voice_loading)
        voice.partial.isNotBlank() -> voice.partial
        voice.queued.isNotBlank() -> stringResource(R.string.voice_queued, voice.queued)
        voice.speaking -> voice.spoken
        voice.waitingApproval -> stringResource(R.string.voice_approval)
        voice.dialogue.isNotBlank() -> voice.dialogue
        voice.working -> stringResource(if (english) R.string.voice_work_hint_en else R.string.voice_work_hint)
        else -> stringResource(if (english) R.string.voice_hint_en else R.string.voice_hint)
    }
    Column(
        Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 8.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.horizontalGradient(listOf(Color(0xFF11251D), Color(0xFF0C1512))))
            .border(1.dp, accent.copy(alpha = .22f), RoundedCornerShape(22.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            VoiceLevel(accent, voice.paused || !voice.ready)
            Text(stringResource(status), color = accent, style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 8.dp))
            val languageHint = stringResource(R.string.voice_language_hint)
            IconButton(
                modifier = Modifier.semantics { contentDescription = languageHint },
                onClick = {
                    if (LiveVoice.state.value.active) LiveVoice.stop(context)
                    LiveVoice.overlayRequest = false
                    LiveVoice.shortcut.value = true
                },
            ) {
                Text(stringResource(if (english) R.string.voice_en else R.string.voice_ru),
                    color = Color(0xFFDAE7E0), style = MaterialTheme.typography.labelLarge)
            }
            if (voice.active) {
                val overlay = pageViewModel<FloatingBallSettingsViewModel>()
                val settings by overlay.uiStateFlow.collectAsState()
                IconToggleButton(
                    checked = settings.enabled,
                    onCheckedChange = { overlay.sendIntent(FloatingBallSettingsIntent.ToggleEnabled(it)) },
                ) {
                    Icon(Icons.Rounded.PictureInPictureAlt, stringResource(R.string.ui_settings_general_floating_ball),
                        tint = if (settings.enabled) accent else Color(0xFFBCC7C1))
                }
                val action = when {
                    voice.speaking -> R.string.voice_skip
                    voice.paused -> R.string.voice_resume
                    else -> R.string.voice_pause
                }
                IconButton(
                    enabled = voice.ready,
                    onClick = {
                        if (voice.speaking) LiveVoice.skipReply.value++ else LiveVoice.togglePause()
                    },
                    modifier = Modifier.background(if (voice.ready) accent else accent.copy(alpha = .3f), CircleShape),
                ) {
                    Icon(when {
                        voice.speaking -> Icons.Rounded.SkipNext
                        voice.paused -> Icons.Rounded.PlayArrow
                        else -> Icons.Rounded.Pause
                    }, stringResource(action), tint = Color(0xFF0B2417))
                }
            }
        }
        Text(caption, color = if (voice.error != null) Color(0xFFFFB6AB) else Color(0xFFE5EFE9),
            style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 9.dp))
        voice.download?.let { percent ->
            Canvas(Modifier.fillMaxWidth().height(4.dp).padding(horizontal = 5.dp)) {
                drawRoundRect(accent.copy(alpha = .22f), cornerRadius = CornerRadius(size.height))
                drawRoundRect(accent, size = size.copy(width = size.width * percent / 100f),
                    cornerRadius = CornerRadius(size.height))
            }
        }
    }
}

@Composable
private fun VoiceLevel(color: Color, inactive: Boolean) {
    val levels by LiveVoice.levels.collectAsState()
    Canvas(Modifier.size(34.dp, 28.dp)) {
        val dx = size.width / levels.size
        levels.forEachIndexed { index, level ->
            val half = if (inactive) 1.dp.toPx() else 1.5.dp.toPx() + level * (size.height * .42f)
            val x = (index + .5f) * dx
            drawLine(color.copy(alpha = .45f + .55f * index / levels.lastIndex),
                Offset(x, center.y - half), Offset(x, center.y + half), 2.6.dp.toPx(), StrokeCap.Round)
        }
    }
}
