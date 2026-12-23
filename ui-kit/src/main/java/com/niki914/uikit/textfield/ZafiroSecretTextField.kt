package com.niki914.uikit.textfield

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

private object VisibleSecret : VisualTransformation {
    override fun filter(text: AnnotatedString) = TransformedText(text, OffsetMapping.Identity)
}

internal fun VisualTransformation.keyboardOptions() =
    if (this === VisibleSecret || this === MultilineSecret || this is PasswordVisualTransformation)
        KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default

internal fun Modifier.markSecret(transformation: VisualTransformation) =
    if (transformation === MultilineSecret) semantics { password() } else this

private object MultilineSecret : VisualTransformation {
    override fun filter(text: AnnotatedString) = TransformedText(
        AnnotatedString(buildString(text.length) {
            text.text.forEach { append(if (it == '\n') it else '•') }
        }), OffsetMapping.Identity,
    )
}

@Composable
fun ZafiroSecretTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    visible: Boolean,
    onToggleVisibility: () -> Unit,
    toggleVisibleContentDescription: String,
    toggleHiddenContentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    moveCursorToEndOnFocus: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
) {
    val contentDescription = if (visible) {
        toggleHiddenContentDescription
    } else {
        toggleVisibleContentDescription
    }

    ZafiroOutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = placeholder,
        modifier = modifier,
        enabled = enabled,
        singleLine = singleLine,
        maxLines = maxLines,
        moveCursorToEndOnFocus = moveCursorToEndOnFocus,
        visualTransformation = if (visible) {
            VisibleSecret
        } else if (!singleLine) {
            MultilineSecret
        } else {
            PasswordVisualTransformation()
        },
        trailingContent = {
            SecretFieldVisibilityAction(
                visible = visible,
                onToggleVisibility = onToggleVisibility,
                contentDescription = contentDescription,
                enabled = enabled,
            )
        },
    )
}

@Composable
private fun RowScope.SecretFieldVisibilityAction(
    visible: Boolean,
    onToggleVisibility: () -> Unit,
    contentDescription: String,
    enabled: Boolean,
) {
    IconButton(
        onClick = onToggleVisibility,
        enabled = enabled,
        modifier = Modifier.size(40.dp),
    ) {
        Icon(
            imageVector = if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
            contentDescription = contentDescription,
        )
    }
}
