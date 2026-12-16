package com.niki914.zafiro.app.ui.home.dialog

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.niki914.uikit.dialog.ZafiroDialog
import com.niki914.uikit.dialog.ZafiroDialogButton
import com.niki914.zafiro.app.R
import com.niki914.zafiro.repo.UpdateCheckHolder
import com.niki914.zafiro.repo.UpdateStep

@Composable
internal fun UpdateAvailableDialog(manual: Boolean) {
    val snapshot by UpdateCheckHolder.result.collectAsState()
    val state = snapshot?.takeIf { it.manual == manual } ?: return
    val step = state.step
    if (!manual && step == UpdateStep.Checking) return

    val context = LocalContext.current
    val release = state.release
    val apk = state.apk
    fun allowed() = runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
    fun install() {
        if (UpdateCheckHolder.result.value != state) return
        runCatching {
            check(apk != null && apk.isFile)
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apk)
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onSuccess { UpdateCheckHolder.dismiss() }.onFailure { UpdateCheckHolder.installFailed() }
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (allowed()) install() else UpdateCheckHolder.installFailed()
    }
    val message = when (step) {
        UpdateStep.Checking -> stringResource(R.string.cloud_checking)
        UpdateStep.Current -> stringResource(R.string.cloud_current)
        UpdateStep.Offline -> stringResource(R.string.cloud_offline)
        UpdateStep.Failed -> stringResource(R.string.cloud_failed)
        UpdateStep.Invalid -> stringResource(R.string.cloud_invalid)
        UpdateStep.InstallError -> stringResource(R.string.cloud_install_error)
        UpdateStep.Ready -> stringResource(if (allowed()) R.string.cloud_ready else R.string.cloud_permission)
        UpdateStep.Loading -> stringResource(R.string.cloud_loading, state.progress)
        UpdateStep.Available -> {
            requireNotNull(release)
            stringResource(
                if (release.preview) R.string.cloud_preview else R.string.cloud_stable,
                release.version, release.size / 1048576.0,
            )
        }
    }
    ZafiroDialog(
        visible = true,
        onDismissRequest = UpdateCheckHolder::dismiss,
        dismissOnBackgroundTap = false,
        title = { Text(stringResource(if (release == null) R.string.cloud_check else R.string.update_dialog_title)) },
        text = { Text(message) },
        content = {
            when (step) {
                UpdateStep.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                UpdateStep.Loading -> LinearProgressIndicator(
                    progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth(),
                )
                UpdateStep.Available -> if (!release?.notes.isNullOrBlank()) {
                    Text(release.notes, Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState()))
                }
                else -> Unit
            }
        },
        actions = {
            val close = when (step) {
                UpdateStep.Checking, UpdateStep.Loading -> R.string.cloud_cancel
                UpdateStep.Available -> R.string.update_dialog_cancel
                else -> R.string.cloud_close
            }
            ZafiroDialogButton(
                text = stringResource(close),
                onClick = UpdateCheckHolder::dismiss,
                isPrimary = step == UpdateStep.Current,
            )
            val action = when (step) {
                UpdateStep.Checking, UpdateStep.Loading, UpdateStep.Current -> null
                UpdateStep.Available -> R.string.cloud_download
                UpdateStep.Ready, UpdateStep.InstallError -> if (apk?.isFile == true) {
                    if (allowed()) R.string.cloud_install else R.string.cloud_allow
                } else R.string.cloud_download
                else -> R.string.cloud_retry
            }
            if (action != null) {
                ZafiroDialogButton(
                    text = stringResource(action),
                    onClick = {
                        when {
                            release == null -> UpdateCheckHolder.check(manual = true)
                            apk?.isFile != true -> UpdateCheckHolder.download(context)
                            allowed() -> install()
                            else -> runCatching {
                                settings.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + context.packageName)))
                            }.onFailure { UpdateCheckHolder.installFailed() }
                        }
                    },
                    isPrimary = true,
                )
            }
        },
    )
}
