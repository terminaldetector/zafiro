package com.niki914.zafiro.app.ui.content

import com.niki914.zafiro.business.permission.SessionPermissions
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.niki914.uikit.button.ZafiroTonalButton
import com.niki914.uikit.control.ZafiroSwitch
import com.niki914.uikit.dialog.ZafiroDialog
import com.niki914.uikit.dialog.ZafiroDialogButton
import com.niki914.uikit.infra.component.ZafiroChip
import com.niki914.uikit.infra.component.settings.SettingsPageSpec
import com.niki914.uikit.infra.component.settings.SettingsRowAction
import com.niki914.uikit.infra.component.settings.SettingsRowSpec
import com.niki914.uikit.infra.component.settings.SettingsSectionSpec
import com.niki914.uikit.infra.component.settings.SettingsSpecPageContent
import com.niki914.uikit.infra.nav.pageViewModel
import com.niki914.uikit.textfield.ZafiroOutlinedTextField
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.mesh.MeshRole
import com.niki914.zafiro.app.ui.helper.ZafiroToast
import com.niki914.zafiro.app.ui.model.MeshIntent
import com.niki914.zafiro.app.ui.model.MeshUiState
import com.niki914.zafiro.app.ui.model.MeshViewModel
import com.niki914.zafiro.app.ui.model.meshEfforts

@Composable
internal fun MeshContent(viewModel: MeshViewModel = pageViewModel()) {
    val state by viewModel.uiStateFlow.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(viewModel, context) {
        viewModel.uiEffect.collect { copy ->
            val clip = ClipData.newPlainText("Zephyr Mesh", copy.text)
            if (copy.sensitive) {
                clip.description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
            val result = runCatching { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }
            ZafiroToast.show(if (result.isSuccess) R.string.mesh_copied else R.string.mesh_error)
        }
    }
    val session = state.session
    MeshQrDialog(state, viewModel::sendIntent)
    val active = session.connected || session.connecting
    val sections = mutableListOf<SettingsSectionSpec>()
    val actions = mutableListOf<SettingsRowSpec>()
    if (session.connected && state.peer.isNotEmpty()) {
        val send = stringResource(if (state.peer == "*") R.string.mesh_send_all else R.string.mesh_send)
        actions += SettingsRowSpec.Action("send", send, enabled = state.canSend)
    }
    if (active) {
        if (session.role != MeshRole.Device && session.self.isNotEmpty()) {
            actions += SettingsRowSpec.Action("qr", stringResource(R.string.mesh_invite))
        }
        actions += SettingsRowSpec.Action("disconnect", stringResource(R.string.mesh_disconnect))
    } else {
        actions += SettingsRowSpec.Action("connect", stringResource(R.string.mesh_connect), enabled = state.canConnect)
    }
    sections += SettingsSectionSpec(rows = actions)
    for (item in session.inbox) {
        val header = stringResource(R.string.mesh_item, meshKindName(item.kind), item.from)
        val rows = mutableListOf<SettingsRowSpec>(SettingsRowSpec.Message(item.text))
        if (item.kind in setOf("task", "open_app") && item.pending && session.connected) {
            rows += SettingsRowSpec.Action("review.${item.id}", stringResource(R.string.mesh_review))
        }
        sections += SettingsSectionSpec(title = header, rows = rows)
    }
    SettingsSpecPageContent(
        spec = SettingsPageSpec(
            description = stringResource(when {
                session.connected -> R.string.mesh_online
                session.connecting -> R.string.mesh_connecting
                else -> R.string.mesh_setup
            }),
            sections = sections,
        ),
        contentBeforeSections = {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.failed || session.error.isNotBlank()) {
                    val error = when (session.error) {
                        "invalid" -> R.string.mesh_invalid
                        "offline" -> R.string.mesh_offline
                        "full" -> R.string.mesh_full
                        "relay" -> R.string.mesh_relay_error
                        "lan" -> R.string.mesh_lan_error
                        "ble" -> R.string.mesh_ble_error
                        "service" -> R.string.mesh_service_error
                        "model" -> R.string.mesh_model_error
                        else -> R.string.mesh_error
                    }
                    Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                }
                if (active) {
                    val lan = stringResource(if (session.lan) R.string.mesh_on else R.string.mesh_off)
                    val wan = stringResource(if (session.wan) R.string.mesh_on else R.string.mesh_off)
                    val ble = stringResource(if (session.ble) R.string.mesh_on else R.string.mesh_off)
                    Text(stringResource(R.string.mesh_links, lan, wan, ble), style = MaterialTheme.typography.labelLarge)
                }
                if (!active) MeshSetup(state, viewModel::sendIntent)
                if (session.connected) MeshCompose(state, viewModel::sendIntent)
            }
        },
        onAction = { action ->
            if (action is SettingsRowAction.Click) {
                when (action.id) {
                    "connect" -> {
                        if (state.bluetooth && !SessionPermissions.canUseMeshBluetooth(context)) {
                            viewModel.sendIntent(MeshIntent.Bluetooth(false, denied = true))
                        } else viewModel.sendIntent(MeshIntent.Connect)
                    }
                    "qr" -> viewModel.sendIntent(MeshIntent.Invite)
                    "disconnect" -> viewModel.sendIntent(MeshIntent.Disconnect)
                    "send" -> viewModel.sendIntent(MeshIntent.Send)
                    else -> if (action.id.startsWith("review.")) {
                        viewModel.sendIntent(MeshIntent.Review(action.id.removePrefix("review.")))
                    }
                }
            }
        },
    )

    state.review?.let { item ->
        ZafiroDialog(
            visible = true,
            onDismissRequest = { viewModel.sendIntent(MeshIntent.Review(null)) },
            title = { Text(stringResource(R.string.mesh_confirm, item.from), style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(item.text, style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(if (item.kind == "open_app") R.string.mesh_open_consent else R.string.mesh_consent), color = MaterialTheme.colorScheme.primary)
                }
            },
            actions = {
                ZafiroDialogButton(
                    text = stringResource(R.string.mesh_reject),
                    onClick = { viewModel.sendIntent(MeshIntent.Decide(item.id, false)) },
                )
                ZafiroDialogButton(
                    text = stringResource(R.string.mesh_accept),
                    onClick = { viewModel.sendIntent(MeshIntent.Decide(item.id, true)) },
                    isPrimary = true,
                )
            },
        )
    }
}

private tailrec fun Context.meshActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.meshActivity()
    else -> null
}

@Composable
private fun MeshSetup(state: MeshUiState, send: (MeshIntent) -> Unit) {
    // Shield the setup view before displaying a code. Keep an existing secure flag intact.
    val window = LocalContext.current.meshActivity()?.window
    DisposableEffect(window) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val added = window != null && window.attributes.flags and flag == 0
        if (added) window?.addFlags(flag)
        onDispose { if (added) window?.clearFlags(flag) }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.mesh_local), modifier = Modifier.weight(1f))
        ZafiroSwitch(checked = state.local, onCheckedChange = { send(MeshIntent.Local(it)) })
    }
    if (Build.VERSION.SDK_INT >= 31) {
        val context = LocalContext.current
        val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val allowed = SessionPermissions.canUseMeshBluetooth(context)
            send(MeshIntent.Bluetooth(allowed, denied = !allowed))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mesh_bluetooth), modifier = Modifier.weight(1f))
            ZafiroSwitch(checked = state.bluetooth, onCheckedChange = { enabled ->
                if (enabled && !SessionPermissions.canUseMeshBluetooth(context)) request.launch(SessionPermissions.meshRequest())
                else send(MeshIntent.Bluetooth(enabled))
            })
        }
        if (state.bluetoothDenied) {
            Text(stringResource(R.string.mesh_ble_permission), color = MaterialTheme.colorScheme.error)
        }
    }
    Text(
        stringResource(if (state.local || state.bluetooth) R.string.mesh_wss_optional else R.string.mesh_wss_required),
        style = MaterialTheme.typography.bodySmall,
    )
    ZafiroOutlinedTextField(
        value = state.url, onValueChange = { send(MeshIntent.Url(it)) },
        placeholder = stringResource(R.string.mesh_url), singleLine = true, modifier = Modifier.fillMaxWidth(),
    )
    if (state.url.isNotEmpty() && !state.validUrl) {
        Text(stringResource(R.string.mesh_bad_url), color = MaterialTheme.colorScheme.error)
    }
    ZafiroOutlinedTextField(
        value = state.name, onValueChange = { send(MeshIntent.Name(it)) },
        placeholder = stringResource(R.string.mesh_name), singleLine = true, modifier = Modifier.fillMaxWidth(),
    )
    if (state.name.trim().length > 32) Text(stringResource(R.string.mesh_name_length), color = MaterialTheme.colorScheme.error)
    MeshQuickStart(state, send)
    Text(stringResource(R.string.mesh_group_setup), style = MaterialTheme.typography.titleMedium)
    // The kit field lacks a password keyboard option. Never send the code to keyboard prediction.
    OutlinedTextField(
        value = state.secret,
        onValueChange = { send(MeshIntent.Secret(it)) },
        label = { Text(stringResource(R.string.mesh_secret)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    if (state.secret.isNotEmpty() && state.room.isEmpty()) {
        Text(stringResource(R.string.mesh_code_length), color = MaterialTheme.colorScheme.error)
    }
    if (state.reveal && window != null && state.room.isNotEmpty()) {
        Text(state.secret, modifier = Modifier.clearAndSetSemantics {}, fontFamily = FontFamily.Monospace)
        Text(stringResource(R.string.mesh_copy_warning), style = MaterialTheme.typography.bodySmall)
        ZafiroTonalButton(
            text = stringResource(R.string.mesh_copy_secret), onClick = { send(MeshIntent.Copy(true)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (state.secret.isEmpty()) {
        ZafiroTonalButton(
            text = stringResource(R.string.mesh_generate), onClick = { send(MeshIntent.Generate) },
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        ZafiroTonalButton(
            text = stringResource(if (state.reveal) R.string.mesh_hide else R.string.mesh_show),
            onClick = { send(MeshIntent.ShowCode) }, modifier = Modifier.fillMaxWidth(),
        )
    }
    Text(stringResource(R.string.mesh_private), style = MaterialTheme.typography.bodySmall)
    Text(stringResource(R.string.mesh_disclosure), style = MaterialTheme.typography.bodySmall)
    if (state.room.isNotEmpty()) {
        Text(stringResource(R.string.mesh_room), style = MaterialTheme.typography.labelLarge)
        Text(state.room, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        ZafiroTonalButton(
            text = stringResource(R.string.mesh_copy_room), onClick = { send(MeshIntent.Copy(false)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun MeshCompose(state: MeshUiState, send: (MeshIntent) -> Unit) {
    val session = state.session
    val peers = session.peers.filterKeys { it != session.self }
    val ownLabel = stringResource(R.string.mesh_self, session.self.takeLast(8))
    val unknownModel = stringResource(R.string.mesh_unknown_model)
    val coordinator = when {
        session.coordinator == session.self -> ownLabel
        session.coordinator.isBlank() -> stringResource(R.string.mesh_no_coordinator)
        else -> listOfNotNull(peers[session.coordinator], session.coordinator.takeLast(8)).joinToString(" · ")
    }
    Text(stringResource(R.string.mesh_coordinator, coordinator), style = MaterialTheme.typography.titleMedium)
    if (session.role != MeshRole.Group) {
        if (session.role == MeshRole.Device) {
            Text(stringResource(R.string.mesh_device_info))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.mesh_media), modifier = Modifier.weight(1f))
                ZafiroSwitch(checked = session.allowMedia, onCheckedChange = { send(MeshIntent.Media(it)) })
            }
            if (session.coordinator !in peers) Text(stringResource(R.string.mesh_no_coordinator))
        } else {
            Text(stringResource(R.string.mesh_hub_info))
            if (session.devices.isEmpty()) Text(stringResource(R.string.mesh_wait_devices))
            for (id in session.devices) Text(stringResource(R.string.mesh_item, peers[id].orEmpty(), id.takeLast(8)))
        }
        return
    }
    if (!state.isCoordinator) {
        ZafiroTonalButton(
            text = stringResource(R.string.mesh_claim),
            onClick = { send(MeshIntent.Claim) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Text(ownLabel, style = MaterialTheme.typography.labelLarge)
    Text(session.models[session.self].orEmpty().ifBlank { unknownModel }, style = MaterialTheme.typography.bodyMedium)
    if (peers.isEmpty()) {
        Text(stringResource(R.string.mesh_waiting))
        return
    }
    Text(stringResource(R.string.mesh_to), style = MaterialTheme.typography.titleMedium)
    for ((id, name) in peers) {
        ZafiroChip(
            selected = id == state.peer,
            onClick = { send(MeshIntent.Select(id)) },
            label = stringResource(R.string.mesh_item, name, id.takeLast(8)) + "\n" +
                session.models[id].orEmpty().ifBlank { unknownModel },
            modifier = Modifier.fillMaxWidth().semantics { selected = id == state.peer },
        )
    }
    if (state.isCoordinator) {
        ZafiroChip(
            selected = state.peer == "*",
            onClick = { send(MeshIntent.Select("*")) },
            label = stringResource(R.string.mesh_all, peers.size),
            modifier = Modifier.fillMaxWidth().semantics { selected = state.peer == "*" },
        )
    }
    if (state.peer != "*" && state.peer !in peers) return
    if (state.peer != "*") for (line in state.kinds.chunked(2)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (kind in line) {
                ZafiroChip(
                    selected = kind == state.kind,
                    onClick = { send(MeshIntent.Kind(kind)) },
                    label = meshKindName(kind),
                    modifier = Modifier.weight(1f).semantics { selected = kind == state.kind },
                )
            }
        }
    }
    if (state.isCoordinator && state.kind == "task") {
        Text(stringResource(R.string.mesh_task_help), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.mesh_effort), style = MaterialTheme.typography.labelLarge)
        for (line in meshEfforts.chunked(2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (effort in line) {
                    ZafiroChip(
                        selected = effort == state.effort,
                        onClick = { send(MeshIntent.Effort(effort)) },
                        label = if (effort.isEmpty()) stringResource(R.string.mesh_default) else effort,
                        modifier = Modifier.weight(1f).semantics { selected = effort == state.effort },
                    )
                }
            }
        }
        Text(stringResource(R.string.mesh_effort_hint), style = MaterialTheme.typography.bodySmall)
    }
    ZafiroOutlinedTextField(
        value = state.draft, onValueChange = { send(MeshIntent.Draft(it)) },
        placeholder = stringResource(R.string.mesh_text), minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth(),
    )
    if (state.draft.trim().length > 2000) {
        Text(stringResource(R.string.mesh_text_length), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun meshKindName(kind: String): String = stringResource(
    when (kind) {
        "command" -> R.string.mesh_command
        "open_app" -> R.string.mesh_open_app
        "context" -> R.string.mesh_context
        "status" -> R.string.mesh_status
        "task" -> R.string.mesh_task
        "result" -> R.string.mesh_result
        "progress" -> R.string.mesh_progress
        else -> R.string.mesh_message
    },
)
