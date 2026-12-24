package ua.com.programmer.pick.presentation.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import ua.com.programmer.pick.ui.theme.CardShape

/**
 * Whole-number entry, used by document lines, guided steps and parcel weight.
 * The initial value is selected, so typing replaces it.
 */
@Composable
fun QuantityDialog(
    title: String,
    initialValue: String,
    confirmLabel: String,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
    label: String? = null,
    supportingText: String? = null,
    isValid: (String) -> Boolean = { it.isNotEmpty() },
) {
    var value by remember {
        mutableStateOf(TextFieldValue(text = initialValue, selection = TextRange(0, initialValue.length)))
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    val canSubmit = isValid(value.text)

    PickDialog(
        title = title,
        onDismiss = onDismiss,
        confirmButton = { DialogConfirmButton(confirmLabel, { onSubmit(value.text) }, enabled = canSubmit) },
        dismissButton = { DialogDismissButton(onDismiss) },
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = { if (it.text.all(Char::isDigit)) value = it },
            singleLine = true,
            label = label?.let { { Text(it) } },
            supportingText = supportingText?.let { { Text(it) } },
            textStyle = MaterialTheme.typography.headlineSmall,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (canSubmit) onSubmit(value.text) }),
            shape = CardShape,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester),
        )
    }
}
