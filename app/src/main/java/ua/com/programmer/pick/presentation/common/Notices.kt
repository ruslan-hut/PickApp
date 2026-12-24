package ua.com.programmer.pick.presentation.common

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Short notices, shared by all screens: many are followed by leaving the screen
 * ("completed", a task refused to open) and have to stay readable on the next
 * one. [show] returns at once, so the event behind the notice is not held up.
 */
class Notices(internal val hostState: SnackbarHostState, private val scope: CoroutineScope) {
    fun show(text: String) {
        scope.launch {
            hostState.currentSnackbarData?.dismiss()
            hostState.showSnackbar(text)
        }
    }
}

val LocalNotices = staticCompositionLocalOf<Notices> { error("Notices are provided by PickNavGraph") }

@Composable
fun rememberNotices(): Notices {
    val scope = rememberCoroutineScope()
    return remember { Notices(SnackbarHostState(), scope) }
}

/** For a screen's `snackbarHost`, which keeps it above that screen's bottom bar. */
@Composable
fun NoticesHost() = SnackbarHost(LocalNotices.current.hostState)
