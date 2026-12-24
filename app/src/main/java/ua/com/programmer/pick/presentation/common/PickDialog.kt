package ua.com.programmer.pick.presentation.common

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ua.com.programmer.pick.R
import ua.com.programmer.pick.ui.theme.ButtonShape
import ua.com.programmer.pick.ui.theme.CardShape

/**
 * The one frame for every dialog of the app. [isAlert] paints it red: a scan or
 * a value was refused and the worker has to notice.
 */
@Composable
fun PickDialog(
    title: String?,
    onDismiss: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    isAlert: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = icon,
        title = title?.let { { Text(it) } },
        text = content,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        shape = CardShape,
        containerColor = if (isAlert) colors.errorContainer else colors.surface,
        titleContentColor = if (isAlert) colors.onErrorContainer else colors.onSurface,
        textContentColor = if (isAlert) colors.onErrorContainer else colors.onSurfaceVariant,
    )
}

/** The action the dialog is about. */
@Composable
fun DialogConfirmButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isDestructive: Boolean = false,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = ButtonShape,
        colors = if (isDestructive) {
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            )
        } else {
            ButtonDefaults.buttonColors()
        },
    ) { Text(text) }
}

@Composable
fun DialogDismissButton(onClick: () -> Unit, text: String = stringResource(R.string.cancel)) {
    TextButton(onClick = onClick, shape = ButtonShape) { Text(text) }
}

/** A refusal to read and close. */
@Composable
fun AlertMessageDialog(message: String, onDismiss: () -> Unit, title: String? = null) {
    PickDialog(
        title = title,
        onDismiss = onDismiss,
        isAlert = true,
        confirmButton = {
            DialogConfirmButton(stringResource(R.string.ok), onDismiss, isDestructive = true)
        },
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge)
    }
}
