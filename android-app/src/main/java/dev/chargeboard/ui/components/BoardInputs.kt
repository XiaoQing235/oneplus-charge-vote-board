package dev.chargeboard.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.window.WindowBottomSheet
import io.github.suqi8.coui.kmp.window.WindowDialog

internal enum class ActionTone { Primary, Secondary, Quiet, Danger }

@Composable
internal fun BoardButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: ActionTone = ActionTone.Secondary,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = COUITheme.colorScheme
    val (fill, ink) = when (tone) {
        ActionTone.Primary -> palette.primary to palette.onPrimary
        ActionTone.Secondary -> palette.secondaryButton to palette.labelPrimary
        ActionTone.Quiet -> Color.Transparent to palette.primaryText
        ActionTone.Danger -> palette.error to palette.onError
    }
    val quiet = tone == ActionTone.Quiet
    Button(
        onClick = onClick, modifier = modifier, enabled = enabled,
        minHeight = if (quiet) 38.dp else 44.dp, minWidth = 0.dp,
        insideMargin = PaddingValues(horizontal = if (quiet) 9.dp else 16.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(color = fill, contentColor = ink,
            disabledColor = if (quiet) Color.Transparent else palette.container8),
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) ink else palette.labelTertiary) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() }
        }
    }
}

@Composable
internal fun BoardField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    placeholder: String = "",
    singleLine: Boolean = false,
    isError: Boolean = false,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    textStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    leadingIcon: (@Composable () -> Unit)? = null,
    suffix: (@Composable () -> Unit)? = null,
    supportingText: String = "",
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
) {
    val colors = COUITheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (label.isNotBlank()) Text(label, style = MaterialTheme.typography.bodySmall,
            color = if (isError) colors.error else colors.labelPrimaryVariant)
        TextField(
            value, onValueChange,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label.ifBlank { placeholder } },
            label = placeholder, backgroundMode = TextFieldMode.Rectangle,
            insideMargin = DpSize(12.dp, 10.dp), cornerRadius = 14.dp, minHeight = 46.dp,
            enabled = enabled, readOnly = readOnly, isError = isError, showClearButton = singleLine && !readOnly,
            singleLine = singleLine, keyboardOptions = keyboardOptions, textStyle = textStyle,
            leadingIcon = leadingIcon, trailingIcon = suffix, minLines = minLines, maxLines = maxLines,
        )
        if (supportingText.isNotBlank()) Text(supportingText, style = MaterialTheme.typography.bodySmall,
            color = if (isError) colors.error else colors.labelSecondary)
    }
}

@Composable
internal fun BoardSheet(onDismissRequest: () -> Unit, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(true) }
    WindowBottomSheet(show = open, onDismissRequest = { open = false }, onDismissFinished = onDismissRequest,
        showDragHandle = true, insideMargin = DpSize(0.dp, 0.dp), materialStroke = true) {
        Box(Modifier.fillMaxWidth().imePadding()) { content() }
    }
}

@Composable
internal fun BoardDialog(
    onDismissRequest: () -> Unit,
    title: String,
    icon: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
) {
    WindowDialog(show = true, title = title, onDismissRequest = onDismissRequest,
        customContent = if (text == null && icon == null) null else {
            {
                Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    icon?.invoke()
                    text?.invoke()
                }
            }
        }) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically) {
            dismissButton()
            confirmButton()
        }
    }
}
