package ua.com.programmer.pick.presentation.task

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import ua.com.programmer.pick.R
import ua.com.programmer.pick.domain.model.TaskActionButton
import ua.com.programmer.pick.domain.model.TaskExpect
import ua.com.programmer.pick.presentation.common.DestructiveConfirmDialog
import ua.com.programmer.pick.presentation.common.OfflineBanner
import ua.com.programmer.pick.presentation.common.PickAppBar
import ua.com.programmer.pick.presentation.common.QuantityDialog
import ua.com.programmer.pick.presentation.common.LocalNotices
import ua.com.programmer.pick.presentation.common.NoticesHost
import androidx.compose.ui.platform.LocalResources

/**
 * One screen for every guided task. It renders `title / hint / lock_info /
 * rows / actions / expect` and sends one action back — no per-flow code, no
 * branch on the step id. Laid out like the document screen: the task type in
 * the top bar (cancel in its menu), the step as a header card, the rows as
 * line cards, the keys docked at the bottom with the primary one under the
 * thumb.
 *
 * Back leaves the screen; the task stays open on the server and reappears
 * under *Unfinished tasks* on Home. Only the server's `cancel` action closes it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskScreen(
    onNavigateBack: () -> Unit,
    onNavigateHome: () -> Unit,
    onNavigateToDocuments: (String?) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TaskViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val notices = LocalNotices.current
    val resources = LocalResources.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var confirmAction by remember { mutableStateOf<TaskActionButton?>(null) }
    var manualEntryFor by remember { mutableStateOf<TaskExpect?>(null) }
    var qtyDialogOpen by remember { mutableStateOf(false) }

    // A quantity step asks for one thing, so its dialog opens on arrival. Keyed
    // by step id: a stale-step re-render of the same step does not reopen it
    // after the worker dismissed it.
    LaunchedEffect(uiState.step?.id) {
        qtyDialogOpen = uiState.expect == TaskExpect.QTY && uiState.canAct
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is TaskUiEvent.ShowToast ->
                    notices.show(event.serverText ?: resources.getString(event.messageType.resId))

                is TaskUiEvent.NavigateHome -> onNavigateHome()
                is TaskUiEvent.NavigateToDocuments -> onNavigateToDocuments(event.documentId)
                is TaskUiEvent.VibrateError -> view.performHapticFeedback(
                    android.view.HapticFeedbackConstants.LONG_PRESS,
                )
            }
        }
    }

    // D4: the task screen is the heartbeat. A guided document is never in the
    // orchestrator's heldStageLocks, so nothing else extends the server-side
    // cell / line locks while the worker is on this screen.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.heartbeat()
                delay(TaskViewModel.HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    // An info message is an acknowledgement, not a warning: let it fade.
    LaunchedEffect(uiState.message) {
        if (uiState.message?.isInfo == true) {
            delay(INFO_MESSAGE_TIMEOUT_MS)
            viewModel.dismissMessage()
        }
    }

    val dimens = rememberTaskDimens()
    val typeLabels by viewModel.typeLabels.collectAsState()
    val typeLabel = uiState.task?.type?.let { typeLabels[it] ?: it }
    // `cancel` goes to the top bar's menu; the rest dock at the bottom.
    val cancelAction = uiState.actions.firstOrNull { it.code == TaskViewModel.ACTION_CANCEL }
    val primaryAction = uiState.actions.firstOrNull { it.isPrimary }
    val secondaryActions = uiState.actions.filter { it != cancelAction && it != primaryAction }
    val onAction: (TaskActionButton) -> Unit = { action ->
        when {
            // `manual_cell` carries the typed address, so the server's button
            // opens the dialog instead of posting an empty value.
            action.code == TaskViewModel.ACTION_MANUAL_CELL -> manualEntryFor = TaskExpect.CELL
            action.needsConfirmation() -> confirmAction = action
            else -> viewModel.onAction(action.code)
        }
    }
    var menuOpen by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        snackbarHost = { NoticesHost() },
        topBar = {
            PickAppBar(
                title = typeLabel ?: stringResource(R.string.task_title),
                onNavigateBack = {
                    viewModel.onLeaveScreen()
                    onNavigateBack()
                },
                actions = {
                    if (cancelAction != null && !uiState.isFinished) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.guided_more_actions_cd),
                                )
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(cancelAction.label, color = MaterialTheme.colorScheme.error) },
                                    enabled = uiState.canAct,
                                    onClick = {
                                        menuOpen = false
                                        onAction(cancelAction)
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            TaskBottomBar(
                primary = primaryAction,
                secondary = secondaryActions,
                showQtyField = uiState.expect == TaskExpect.QTY && !uiState.isFinished,
                qtyInput = uiState.qtyInput,
                // The final screen's single `done` needs no connection.
                enabled = uiState.canAct || uiState.isFinished,
                isSending = uiState.isSending,
                dimens = dimens,
                onQtyEntry = { qtyDialogOpen = true },
                onAction = onAction,
                manualEntryLabel = uiState.manualEntryLabel().takeIf { !uiState.isFinished },
                onManualEntry = { manualEntryFor = uiState.expect },
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) {
            OfflineBanner(isOffline = !uiState.isOnline)
            uiState.message?.let { TaskMessageBanner(message = it) }
            if (uiState.retryOperationId != null) {
                TaskRetryBar(onRetry = viewModel::retryPending)
            }

            if (uiState.isLoading && uiState.step == null) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(modifier = Modifier.height(48.dp))
                    CircularProgressIndicator()
                }
                return@Column
            }

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                uiState.step?.let { step ->
                    item {
                        TaskStepCard(
                            title = step.title ?: typeLabel.orEmpty(),
                            target = step.target,
                            hint = step.hint,
                            lockInfo = step.lockInfo,
                            expect = if (uiState.isFinished) TaskExpect.NONE else uiState.expect,
                            dimens = dimens,
                        )
                    }
                }
                items(uiState.step?.rows.orEmpty()) { row ->
                    val pickValue = row.value?.takeIf { uiState.canAct && !uiState.isFinished }
                    TaskRowItem(
                        row = row,
                        dimens = dimens,
                        onClick = pickValue?.let { v -> { viewModel.pickBatch(v) } },
                    )
                }
            }
        }
    }

    confirmAction?.let { action ->
        DestructiveConfirmDialog(
            title = action.label,
            confirmText = action.label,
            message = stringResource(
                if (action.code == TaskViewModel.ACTION_CANCEL) R.string.task_cancel_message
                else R.string.task_no_stock_confirm,
            ),
            onConfirm = {
                confirmAction = null
                viewModel.onAction(action.code)
            },
            onDismiss = { confirmAction = null },
            // "Cancel" on a dialog about cancelling reads both ways.
            dismissText = stringResource(R.string.no),
        )
    }

    if (qtyDialogOpen && uiState.expect == TaskExpect.QTY && !uiState.isFinished) {
        QuantityDialog(
            label = stringResource(R.string.task_enter_quantity),
            title = uiState.step?.title ?: stringResource(R.string.task_enter_quantity),
            initialValue = uiState.qtyInput,
            confirmLabel = uiState.primaryAction?.label ?: stringResource(R.string.ok),
            onSubmit = { value ->
                qtyDialogOpen = false
                viewModel.onQtyInputChange(value)
                viewModel.confirmQuantity()
            },
            onDismiss = { qtyDialogOpen = false },
        )
    }

    manualEntryFor?.let { expect ->
        TaskManualEntryDialog(
            title = stringResource(
                if (expect == TaskExpect.CELL) R.string.task_enter_cell else R.string.task_enter_document,
            ),
            onSubmit = { value ->
                manualEntryFor = null
                if (expect == TaskExpect.CELL) viewModel.submitManualCell(value)
                else viewModel.submitManualValue(value)
            },
            onDismiss = { manualEntryFor = null },
        )
    }
}

private const val INFO_MESSAGE_TIMEOUT_MS = 4_000L

/**
 * A document number may always be typed, because the receiving picker accepts
 * it as a scan; that button is app chrome. A cell is typed through the server's
 * own `manual_cell` button in the actions bar, so the panel offers nothing for
 * it — one button, in the server's order and with the server's label.
 */
@Composable
private fun TaskUiState.manualEntryLabel(): String? = when (expect) {
    TaskExpect.DOCUMENT -> stringResource(R.string.task_manual_entry)
    else -> null
}

private fun TaskActionButton.needsConfirmation(): Boolean =
    code == TaskViewModel.ACTION_CANCEL || code == TaskViewModel.ACTION_NO_STOCK
