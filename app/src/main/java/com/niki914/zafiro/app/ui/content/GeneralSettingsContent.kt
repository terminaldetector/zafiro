package com.niki914.zafiro.app.ui.content

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.niki914.uikit.dialog.ZafiroInputDialog
import com.niki914.uikit.infra.component.settings.SettingsPageSpec
import com.niki914.uikit.infra.component.settings.SettingsRowAction
import com.niki914.uikit.infra.component.settings.SettingsRowSpec
import com.niki914.uikit.infra.component.settings.SettingsSectionLayout
import com.niki914.uikit.infra.component.settings.SettingsSectionSpec
import com.niki914.uikit.infra.component.settings.SettingsSpecPageContent
import com.niki914.uikit.infra.nav.pageViewModel
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.trigger.MAX_GAIN_DB
import com.niki914.zafiro.app.trigger.VoiceTaskActivity
import com.niki914.zafiro.app.ui.model.GeneralSettingsIntent
import com.niki914.zafiro.app.ui.model.GeneralSettingsViewModel
import com.niki914.zafiro.app.ui.nav.FloatingBallSettingsPage
import com.niki914.zafiro.app.ui.nav.ZafiroPage
import kotlin.math.roundToInt

private const val ASSISTANT_GESTURE = "general.assistant_gesture"
private const val ASSISTANT_PICKER = "general.assistant_picker"
private const val HEADSET = "general.headset"
private const val NARRATE = "general.narrate"
private const val GESTURES = "general.gestures"
private const val GREETING = "general.greeting"
private const val VOICE_GAIN = "general.voice_gain"
private const val EXCLUSIONS = "general.screen_exclusions"
private const val VOICE_TASK_ROW_ID = "general.voice_task"
private const val FLOATING_BALL_NAV_ROW_ID = "general.floating_ball_nav"
private const val RESIDENT_NOTIFICATION_ROW_ID = "general.resident_notification"
private const val TURN_NOTIFICATION_ROW_ID = "general.turn_notification"
private const val LOAD_LAST_ROW_ID = "general.load_last"
private const val ALWAYS_SHOW_ACTIONS_ROW_ID = "general.always_show_message_actions"
private const val ALWAYS_SHOW_DETAILED_TOOL_OUTPUT_ROW_ID =
    "general.always_show_detailed_tool_output"
private const val VOICE_ASSISTANT_ISOLATED_SESSION_ROW_ID =
    "general.voice_assistant_isolated_session"

@Composable
fun GeneralSettingsContent(
    viewModel: GeneralSettingsViewModel = pageViewModel(),
    onPush: (ZafiroPage) -> Unit = {},
) {
    val uiState by viewModel.uiStateFlow.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.sendIntent(GeneralSettingsIntent.Load)
    }

    if (uiState.showExclusions) {
        ExclusionDialog(uiState.packages, uiState.blockedApps,
            onChange = { pkg, value -> viewModel.sendIntent(GeneralSettingsIntent.Block(pkg, value)) },
            onClose = { viewModel.sendIntent(GeneralSettingsIntent.CloseExclusions) },
        )
    }

    ZafiroInputDialog(
        visible = uiState.editingGreeting != null,
        onDismissRequest = { viewModel.sendIntent(GeneralSettingsIntent.DismissGreeting) },
        title = stringResource(R.string.voice_greeting),
        hint = stringResource(R.string.voice_greeting_hint),
        value = uiState.editingGreeting.orEmpty(),
        onValueChange = { viewModel.sendIntent(GeneralSettingsIntent.ChangeGreeting(it)) },
        placeholder = stringResource(R.string.voice_greeting_silent),
        positiveButtonText = stringResource(R.string.voice_save),
        onPositiveClick = { viewModel.sendIntent(GeneralSettingsIntent.SaveGreeting) },
        singleLine = false,
        maxLines = 3,
    )

    val spec = SettingsPageSpec(
        description = null,
        sections = listOf(
            SettingsSectionSpec(
                title = stringResource(R.string.ui_settings_general_group_floating_notification),
                layout = SettingsSectionLayout.GroupedCard,
                rows = listOf(
                    SettingsRowSpec.Navigation(
                        id = EXCLUSIONS,
                        title = stringResource(R.string.screen_exclusions),
                        summary = stringResource(R.string.screen_exclusions_count, uiState.blockedApps.size),
                    ),
                    SettingsRowSpec.Navigation(
                        id = VOICE_TASK_ROW_ID,
                        title = stringResource(R.string.voice_task_title),
                        summary = stringResource(R.string.voice_task_open_summary),
                    ),
                    SettingsRowSpec.Navigation(
                        id = FLOATING_BALL_NAV_ROW_ID,
                        title = stringResource(R.string.ui_settings_general_floating_ball),
                        summary = stringResource(R.string.ui_settings_general_floating_ball_summary),
                    ),
                    SettingsRowSpec.Toggle(
                        id = RESIDENT_NOTIFICATION_ROW_ID,
                        title = stringResource(R.string.ui_settings_general_resident_notification),
                        summary = stringResource(R.string.ui_settings_general_resident_notification_summary),
                        checked = uiState.residentNotificationEnabled,
                    ),
                    SettingsRowSpec.Toggle(
                        id = TURN_NOTIFICATION_ROW_ID,
                        title = stringResource(R.string.ui_settings_general_turn_notification),
                        summary = stringResource(R.string.ui_settings_general_turn_notification_summary),
                        checked = uiState.turnNotificationEnabled,
                    ),
                ),
            ),
            SettingsSectionSpec(
                title = stringResource(R.string.voice_output),
                layout = SettingsSectionLayout.GroupedCard,
                rows = listOf(
                    SettingsRowSpec.Navigation(
                        id = GREETING,
                        title = stringResource(R.string.voice_greeting),
                        summary = uiState.greeting.ifEmpty { stringResource(R.string.voice_greeting_silent) },
                    ),
                    SettingsRowSpec.Toggle(
                        id = HEADSET,
                        title = stringResource(R.string.voice_headset_only),
                        summary = stringResource(R.string.voice_headset_hint),
                        checked = uiState.headsetOnly,
                        enabled = android.os.Build.VERSION.SDK_INT >= 31,
                    ),
                    SettingsRowSpec.Toggle(
                        id = ASSISTANT_GESTURE,
                        title = stringResource(R.string.voice_assistant_gesture),
                        summary = stringResource(R.string.voice_assistant_gesture_hint),
                        checked = uiState.assistantGesture,
                        enabled = Build.VERSION.SDK_INT >= 31,
                    ),
                    SettingsRowSpec.Navigation(
                        id = ASSISTANT_PICKER,
                        title = stringResource(R.string.voice_assistant_picker),
                        summary = stringResource(R.string.voice_assistant_picker_hint),
                    ),
                    SettingsRowSpec.Toggle(
                        id = NARRATE,
                        title = stringResource(R.string.voice_narrate),
                        summary = stringResource(R.string.voice_narrate_hint),
                        checked = uiState.narrateSteps,
                    ),
                    SettingsRowSpec.Toggle(
                        id = GESTURES,
                        title = stringResource(R.string.voice_gestures),
                        summary = stringResource(R.string.voice_gestures_hint),
                        checked = uiState.gestures,
                    ),
                    SettingsRowSpec.Slider(
                        id = VOICE_GAIN,
                        title = stringResource(R.string.voice_gain),
                        summary = stringResource(R.string.voice_gain_hint),
                        value = uiState.gainDb.toFloat(),
                        valueRange = 0f..MAX_GAIN_DB.toFloat(),
                        steps = MAX_GAIN_DB - 1,
                        valueLabel = stringResource(R.string.voice_gain_db, uiState.gainDb),
                        startLabel = stringResource(R.string.voice_gain_db, 0),
                        endLabel = stringResource(R.string.voice_gain_db, MAX_GAIN_DB),
                    ),
                ),
            ),
            SettingsSectionSpec(
                title = stringResource(R.string.ui_settings_general_group_conversation),
                layout = SettingsSectionLayout.GroupedCard,
                rows = listOf(
                    SettingsRowSpec.Toggle(
                        id = LOAD_LAST_ROW_ID,
                        title = stringResource(R.string.ui_settings_general_load_last_conversation),
                        checked = uiState.loadLastConversation,
                    ),
                    SettingsRowSpec.Toggle(
                        id = ALWAYS_SHOW_ACTIONS_ROW_ID,
                        title = stringResource(R.string.ui_settings_general_always_show_message_actions),
                        checked = uiState.alwaysShowMessageActions,
                    ),
                    SettingsRowSpec.Toggle(
                        id = ALWAYS_SHOW_DETAILED_TOOL_OUTPUT_ROW_ID,
                        title = stringResource(R.string.ui_settings_general_always_show_detailed_tool_output),
                        summary = stringResource(R.string.ui_settings_general_always_show_detailed_tool_output_summary),
                        checked = uiState.alwaysShowDetailedToolOutput,
                    ),
                    SettingsRowSpec.Toggle(
                        id = VOICE_ASSISTANT_ISOLATED_SESSION_ROW_ID,
                        title = stringResource(R.string.ui_settings_general_voice_assistant_isolated_session),
                        summary = stringResource(R.string.ui_settings_general_voice_assistant_isolated_session_summary),
                        checked = uiState.voiceAssistantIsolatedSession,
                    ),
                ),
            ),
        ),
    )

    SettingsSpecPageContent(
        spec = spec,
        onAction = { action ->
            when (action) {
                is SettingsRowAction.Navigate ->
                    when (action.id) {
                        ASSISTANT_PICKER -> openAssistantPicker(context)
                        GREETING -> viewModel.sendIntent(GeneralSettingsIntent.EditGreeting)
                        EXCLUSIONS -> viewModel.sendIntent(GeneralSettingsIntent.OpenExclusions)
                        VOICE_TASK_ROW_ID -> context.startActivity(Intent(context, VoiceTaskActivity::class.java))
                        FLOATING_BALL_NAV_ROW_ID -> onPush(FloatingBallSettingsPage)
                    }

                is SettingsRowAction.SliderChanged -> if (action.id == VOICE_GAIN) {
                    viewModel.sendIntent(GeneralSettingsIntent.VoiceGain(action.value.roundToInt(), commit = false))
                }
                is SettingsRowAction.SliderCommit -> if (action.id == VOICE_GAIN) {
                    viewModel.sendIntent(GeneralSettingsIntent.VoiceGain(action.value.roundToInt(), commit = true))
                }
                is SettingsRowAction.ToggleChanged ->
                    when (action.id) {
                        ASSISTANT_GESTURE -> viewModel.sendIntent(GeneralSettingsIntent.AssistantGesture(action.checked))
                        HEADSET -> viewModel.sendIntent(GeneralSettingsIntent.HeadsetOnly(action.checked))
                        NARRATE -> viewModel.sendIntent(GeneralSettingsIntent.NarrateSteps(action.checked))
                        GESTURES -> viewModel.sendIntent(GeneralSettingsIntent.Gestures(action.checked))
                        RESIDENT_NOTIFICATION_ROW_ID -> viewModel.sendIntent(
                            GeneralSettingsIntent.ToggleResidentNotification(
                                action.checked
                            )
                        )

                        TURN_NOTIFICATION_ROW_ID -> viewModel.sendIntent(
                            GeneralSettingsIntent.ToggleTurnNotification(
                                action.checked
                            )
                        )

                        LOAD_LAST_ROW_ID -> viewModel.sendIntent(
                            GeneralSettingsIntent.ToggleLoadLastConversation(
                                action.checked
                            )
                        )

                        ALWAYS_SHOW_ACTIONS_ROW_ID -> viewModel.sendIntent(
                            GeneralSettingsIntent.ToggleAlwaysShowMessageActions(
                                action.checked
                            )
                        )

                        ALWAYS_SHOW_DETAILED_TOOL_OUTPUT_ROW_ID -> viewModel.sendIntent(
                            GeneralSettingsIntent.ToggleAlwaysShowDetailedToolOutput(
                                action.checked
                            )
                        )

                        VOICE_ASSISTANT_ISOLATED_SESSION_ROW_ID -> viewModel.sendIntent(
                            GeneralSettingsIntent.ToggleVoiceAssistantIsolatedSession(action.checked)
                        )
                    }

                else -> Unit
            }
        },
    )
}

private fun openAssistantPicker(context: Context) {
    if (Build.VERSION.SDK_INT >= 29) {
        val roles = context.getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && !roles.isRoleHeld(RoleManager.ROLE_ASSISTANT) &&
            runCatching { context.startActivity(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)) }.isSuccess
        ) return
    }
    for (action in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS)) {
        if (runCatching { context.startActivity(Intent(action)) }.isSuccess) return
    }
}
