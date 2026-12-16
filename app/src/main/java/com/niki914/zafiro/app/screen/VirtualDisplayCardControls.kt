package com.niki914.zafiro.app.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.niki914.zafiro.app.R
import com.niki914.zafiro.remoteview.floatingball.DockSide

@Composable
internal fun CompactWindowHandle(
    side: DockSide,
    onRestore: () -> Unit,
    onHide: () -> Unit,
    onNextWindow: () -> Unit,
) {
    val state by AppScreens.foregroundState.collectAsState()
    val restore = stringResource(R.string.window_preview_restore)
    val hide = stringResource(R.string.window_preview_hide)
    val next = stringResource(R.string.window_next)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                // Draw directly in pixels so high-density displays keep the same three-pixel line.
                val width = 3f
                val x = if (side.isRight) size.width - width else 0f
                drawRect(Color(0xFF6AFF9D), Offset(x, 0f), Size(width, size.height))
            }
            .semantics {
                contentDescription = restore
                customActions = buildList {
                    if ((state?.windowCount ?: 0) > 1) {
                        add(CustomAccessibilityAction(next) { onNextWindow(); true })
                    }
                    add(CustomAccessibilityAction(hide) { onHide(); true })
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onRestore,
            ),
    )
}

@Composable
internal fun WindowSwitcher(onNextWindow: () -> Unit) {
    val state by AppScreens.foregroundState.collectAsState()
    val current = state?.takeIf { it.windowCount > 1 } ?: return
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.5f))
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.window_next),
                onClick = onNextWindow,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "${current.windowNumber}/${current.windowCount}",
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
        )
    }
}

@Composable
internal fun WindowCloseOptions(onHide: () -> Unit, onTerminate: () -> Unit, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // Keep the choice inside the overlay. Never forward a tap on this panel to the virtual display.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surfaceContainerHigh)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onCancel,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 180.dp)
                .verticalScroll(rememberScrollState())
                .padding(4.dp),
        ) {
            WindowOption(stringResource(R.string.window_preview_hide), colors.primary, onHide)
            WindowOption(stringResource(R.string.window_preview_terminate), colors.error, onTerminate)
            WindowOption(stringResource(R.string.dialog_cancel), colors.onSurface, onCancel)
        }
    }
}

@Composable
private fun WindowOption(label: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = color, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}
