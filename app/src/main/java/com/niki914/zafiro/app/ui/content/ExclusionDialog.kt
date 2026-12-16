package com.niki914.zafiro.app.ui.content

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.niki914.uikit.dialog.ZafiroDialog
import com.niki914.uikit.dialog.ZafiroDialogButton
import com.niki914.uikit.textfield.ZafiroTextField
import com.niki914.zafiro.api.screen.ScreenRestrictions
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.ui.model.ExclusionApp

@Composable
internal fun ExclusionDialog(
    apps: List<ExclusionApp>, blocked: Set<String>,
    onChange: (String, Boolean) -> Unit, onClose: () -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    val pkg = LocalContext.current.packageName
    DisposableEffect(pkg) {
        ScreenRestrictions.protectEditor(pkg)
        onDispose { ScreenRestrictions.protectEditor(null) }
    }
    ZafiroDialog(
        visible = true, onDismissRequest = onClose,
        title = { Text(stringResource(R.string.screen_exclusions)) },
        text = { Text(stringResource(R.string.screen_exclusions_detail)) },
        content = {
            ZafiroTextField(search, { search = it }, Modifier.fillMaxWidth(),
                placeholder = stringResource(R.string.screen_exclusions_search), singleLine = true)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 310.dp)) {
                items(apps.filter { it.title.contains(search, true) || it.pkg.contains(search, true) },
                    key = { it.pkg }) { item ->
                    val checked = item.pkg in blocked
                    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                        onChange(item.pkg, it)
                    }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.title, style = MaterialTheme.typography.titleSmall)
                            Text(item.pkg, style = MaterialTheme.typography.bodySmall)
                        }
                        Checkbox(checked = checked, onCheckedChange = null)
                    }
                }
            }
        },
        actions = {
            ZafiroDialogButton(text = stringResource(R.string.screen_exclusions_done),
                onClick = onClose, isPrimary = true)
        },
    )
}
