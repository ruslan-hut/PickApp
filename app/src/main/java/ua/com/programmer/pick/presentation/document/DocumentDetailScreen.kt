package ua.com.programmer.pick.presentation.document

import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import ua.com.programmer.pick.domain.model.TaskActionButton
import ua.com.programmer.pick.domain.model.TaskExpect
import ua.com.programmer.pick.presentation.common.DestructiveConfirmDialog
import ua.com.programmer.pick.presentation.task.GuidedTaskSession
import ua.com.programmer.pick.presentation.task.TaskManualEntryDialog
import ua.com.programmer.pick.presentation.task.TaskQuantityDialog
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import kotlinx.coroutines.delay
import ua.com.programmer.pick.R
import ua.com.programmer.pick.domain.model.Box as DomainBox
import ua.com.programmer.pick.domain.model.DocumentBox
import ua.com.programmer.pick.presentation.printer.PrinterPickerDialog
import ua.com.programmer.pick.presentation.common.ClientLanguageChip
import ua.com.programmer.pick.presentation.common.EmptyState
import ua.com.programmer.pick.presentation.common.PickAppBar
import ua.com.programmer.pick.presentation.common.PickElevatedCard
import ua.com.programmer.pick.presentation.common.SearchBar
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import ua.com.programmer.pick.ui.theme.CardShape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentDetailScreen(
    modifier: Modifier = Modifier,
    documentId: String,
    onNavigateBack: (() -> Unit)? = null,
    onNavigateToTask: ((String) -> Unit)? = null,
    viewModel: DocumentDetailViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    // The document's guided task, when it is being worked in place.
    val guided by viewModel.guidedState.collectAsState()
    var guidedConfirmAction by remember { mutableStateOf<TaskActionButton?>(null) }
    var guidedManualCell by remember { mutableStateOf(false) }
    var guidedQtyOpen by remember { mutableStateOf(false) }
    val hostView = LocalView.current
    val hostContext = LocalContext.current
    val hostLifecycle = LocalLifecycleOwner.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current
    var barcodeAlert by remember { mutableStateOf<BarcodeAlertType?>(null) }
    // Dialog: ask user whether to save before leaving
    var showSaveOnBackDialog by remember { mutableStateOf(false) }
    // Dialog: confirm pack completion with parcel/package counts
    var showPackCompleteConfirm by remember { mutableStateOf(false) }
    // Dialog: confirm pause — save progress and exit without completing the stage
    var showPauseConfirm by remember { mutableStateOf(false) }
    // Dialog: orchestrator gave up trying to recover the worker's stage lock
    // (M5″ exhaustion). Holds the dropped counts captured at the moment the
    // event fired; the dialog text formats from these.
    var lockLost by remember { mutableStateOf<DocumentDetailUiEvent.LockLost?>(null) }
    // Line currently capturing a photo — drives the camera overlay.
    var capturingLineId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(documentId) {
        viewModel.load(documentId)
    }

    LaunchedEffect(Unit) {
        viewModel.uiEvents.collect { event ->
            when (event) {
                is DocumentDetailUiEvent.ShowToast -> {
                    val message = resources.getString(event.messageType.resId)
                    snackbarHostState.showSnackbar(message)
                }
                is DocumentDetailUiEvent.ShowBarcodeAlert -> {
                    barcodeAlert = event.alertType
                }
                is DocumentDetailUiEvent.NavigateBack -> {
                    onNavigateBack?.invoke()
                }
                is DocumentDetailUiEvent.NavigateToTask -> {
                    onNavigateToTask?.invoke(event.documentExternalId)
                }
                is DocumentDetailUiEvent.LockLost -> {
                    lockLost = event
                }
                is DocumentDetailUiEvent.GuidedToast -> {
                    Toast.makeText(
                        hostContext,
                        event.serverText ?: hostContext.getString(event.messageType.resId),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                is DocumentDetailUiEvent.ShowText -> {
                    snackbarHostState.showSnackbar(resources.getString(event.resId, *event.args.toTypedArray()))
                }
                is DocumentDetailUiEvent.GuidedVibrate -> {
                    hostView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                }
            }
        }
    }

    // D4: while a guided task runs here, this screen is its heartbeat — the
    // document is never in the orchestrator's heldStageLocks.
    val guidedActive = guided != null
    LaunchedEffect(hostLifecycle, guidedActive) {
        if (!guidedActive) return@LaunchedEffect
        hostLifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.guidedHeartbeat()
                delay(GuidedTaskSession.HEARTBEAT_INTERVAL_MS)
            }
        }
    }
    // A quantity step asks for one thing, so its dialog opens on arrival;
    // keyed by step id so a re-render of the same step does not reopen it.
    LaunchedEffect(guided?.step?.id) {
        val g = guided
        guidedQtyOpen = g != null && g.expect == TaskExpect.QTY && g.canAct
    }
    // An info message is an acknowledgement, not a warning: let it fade.
    LaunchedEffect(guided?.message) {
        if (guided?.message?.isInfo == true) {
            delay(4_000L)
            viewModel.guidedDismissMessage()
        }
    }

    if (capturingLineId != null) {
        LinePhotoCaptureOverlay(
            onCaptured = { bytes, rotation ->
                capturingLineId?.let { viewModel.onPhotoCaptured(it, bytes, rotation) }
                capturingLineId = null
            },
            onError = {
                capturingLineId = null
                viewModel.notifyPhotoCaptureFailed()
            },
            onDismiss = { capturingLineId = null }
        )
    }

    // Intercept back navigation when user owns an in-progress document
    BackHandler(enabled = uiState.canEdit) {
        showSaveOnBackDialog = true
    }
    // Guided: leaving is a pause — ask first, as the classic screen does.
    var showGuidedLeave by remember { mutableStateOf(false) }
    BackHandler(enabled = guided?.let { !it.isFinished } == true) {
        showGuidedLeave = true
    }
    if (showGuidedLeave) {
        AlertDialog(
            onDismissRequest = { showGuidedLeave = false },
            title = { Text(stringResource(R.string.guided_leave_title)) },
            text = { Text(stringResource(R.string.guided_leave_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showGuidedLeave = false
                    viewModel.guidedPauseAndLeave()
                }) { Text(stringResource(R.string.guided_leave_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showGuidedLeave = false }) { Text(stringResource(R.string.guided_leave_stay)) }
            },
        )
    }

    guided?.let { g ->
        if (guidedQtyOpen && g.expect == TaskExpect.QTY && !g.isFinished) {
            TaskQuantityDialog(
                title = g.step?.title ?: stringResource(R.string.task_enter_quantity),
                initialValue = g.qtyInput,
                confirmLabel = g.primaryAction?.label ?: stringResource(R.string.ok),
                onSubmit = { value ->
                    guidedQtyOpen = false
                    viewModel.guidedConfirmQuantity(value)
                },
                onDismiss = { guidedQtyOpen = false },
            )
        }
        if (guidedManualCell) {
            TaskManualEntryDialog(
                title = stringResource(R.string.task_enter_cell),
                onSubmit = { value ->
                    guidedManualCell = false
                    viewModel.guidedManualCell(value)
                },
                onDismiss = { guidedManualCell = false },
            )
        }
        guidedConfirmAction?.let { action ->
            DestructiveConfirmDialog(
                title = action.label,
                message = stringResource(
                    if (action.code == GuidedTaskSession.ACTION_CANCEL) R.string.task_cancel_message
                    else R.string.task_no_stock_confirm,
                ),
                onConfirm = {
                    guidedConfirmAction = null
                    viewModel.guidedAction(action.code)
                },
                onDismiss = { guidedConfirmAction = null },
                // "Cancel" on a dialog about cancelling reads both ways.
                dismissText = stringResource(R.string.no),
            )
        }
    }

    barcodeAlert?.let { alertType ->
        BarcodeAlertDialog(
            alertType = alertType,
            onDismiss = { barcodeAlert = null }
        )
    }

    // "Save document?" dialog shown when user tries to go back. The VM is the
    // single gate on whether the stage can complete — if any line is still
    // unacknowledged, it refuses and surfaces the blocking warning instead.
    if (showSaveOnBackDialog) {
        SaveOnBackDialog(
            onSave = {
                showSaveOnBackDialog = false
                viewModel.saveAndComplete()
            },
            onPause = {
                showSaveOnBackDialog = false
                viewModel.pauseDocument()
            },
            onRelease = {
                showSaveOnBackDialog = false
                viewModel.tryReleaseDocument()
            },
            onDismiss = { showSaveOnBackDialog = false }
        )
    }

    uiState.parkDialog?.let { dialog ->
        ParkDialog(
            state = dialog,
            isProcessing = uiState.isProcessingAction,
            onConfirm = { reasonId, note -> viewModel.parkDocument(reasonId, note) },
            onDismiss = { viewModel.dismissParkDialog() }
        )
    }

    // Parcel weight dialog — shown while a parcel scan is waiting for its weight.
    // Blocks further scans until the worker either confirms or cancels.
    if (uiState.printerPickerOpen) {
        PrinterPickerDialog(onClose = { picked -> viewModel.onPrinterPickerClosed(picked) })
    }

    uiState.pendingWeightBox?.let { pending ->
        ParcelWeightDialog(
            box = pending,
            onConfirm = { weight -> viewModel.confirmParcelWeight(weight) },
            onDismiss = { viewModel.cancelParcelWeight() }
        )
    }

    // Pack-stage completion dialog — confirms parcel/package counts and lets
    // the worker back out without sending STAGE_COMPLETE.
    if (showPackCompleteConfirm) {
        PackCompleteDialog(
            parcelCount = uiState.parcelCount,
            packageCount = uiState.packageCount,
            canComplete = uiState.canCompletePack,
            onConfirm = {
                showPackCompleteConfirm = false
                viewModel.completePackStage()
            },
            onDismiss = { showPackCompleteConfirm = false }
        )
    }

    // "Pause work?" confirmation — explicit exit with progress preserved
    if (showPauseConfirm) {
        PauseConfirmDialog(
            onConfirm = {
                showPauseConfirm = false
                viewModel.pauseDocument()
            },
            onDismiss = { showPauseConfirm = false }
        )
    }

    // M5″ recovery exhausted: server repudiated this device's lock and the
    // worker's dirty edits were dropped. Show the size of what was lost so
    // the worker can flag it to the supervisor, then route back to the list.
    // Dismissing or tapping OK both navigate back — the screen is no longer
    // valid for the doc that's been reassigned away.
    lockLost?.let { event ->
        val droppedFormatted = if (event.droppedActualSum == event.droppedActualSum.toLong().toDouble()) {
            event.droppedActualSum.toLong().toString()
        } else {
            String.format("%.1f", event.droppedActualSum)
        }
        val message = if (event.droppedLineCount > 0) {
            resources.getString(
                R.string.lock_lost_dialog_message_fmt,
                event.droppedLineCount,
                droppedFormatted,
            )
        } else {
            resources.getString(R.string.lock_lost_dialog_message_zero)
        }
        AlertDialog(
            onDismissRequest = {
                lockLost = null
                onNavigateBack?.invoke()
            },
            title = { Text(text = resources.getString(R.string.lock_lost_dialog_title)) },
            text = { Text(text = message) },
            confirmButton = {
                TextButton(onClick = {
                    lockLost = null
                    onNavigateBack?.invoke()
                }) {
                    Text(text = resources.getString(R.string.lock_lost_dialog_ok))
                }
            }
        )
    }

    // In-document search. The field is open while searchOpen; closing it
    // clears the query. Registered after the other back handlers so back
    // closes the search first.
    var searchOpen by remember { mutableStateOf(false) }
    val closeSearch = {
        searchOpen = false
        viewModel.setSearchQuery("")
    }
    BackHandler(enabled = searchOpen) { closeSearch() }
    // Search covers the products list only, not the boxes tab.
    val showSearchAction = uiState.document != null && uiState.lines.isNotEmpty() &&
        !(uiState.showBoxesTab && uiState.activeTab == DocumentDetailTab.BOXES)
    // While the search field is shown the header card is left out of the list
    // and the pinned progress bar stands in for it, as when it scrolls away:
    // the room goes to the results.
    val searchVisible = searchOpen && showSearchAction
    // Items above the first line: DocumentHeaderCard, left out while
    // searching. Read at call time — the search may close meanwhile.
    val linesListOffset = { if (searchOpen && showSearchAction) 0 else 1 }
    // New results start from the top of the list.
    LaunchedEffect(uiState.searchQuery) {
        if (uiState.searchQuery.isNotBlank()) listState.scrollToItem(0)
    }

    // A line the screen must bring into view (scan selection, first
    // unacknowledged line). If the search hides it, the search is dropped:
    // the worker acted on that line and has to see it. The scroll waits for
    // the list to contain the line again.
    // The sequence number makes a repeat request for the same line scroll again.
    var revealRequest by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val revealLine = { lineId: String ->
        if (uiState.searchQuery.isNotBlank() && uiState.visibleLines.none { it.id == lineId }) {
            closeSearch()
        }
        revealRequest = lineId to (revealRequest?.second ?: 0) + 1
    }
    LaunchedEffect(revealRequest) {
        val lineId = revealRequest?.first ?: return@LaunchedEffect
        // Waits out the search being cleared; once it is blank, a line still
        // missing is hidden by the unchecked filter and there is nothing to do.
        val lineIndex = snapshotFlow {
            uiState.visibleLines.indexOfFirst { it.id == lineId } to uiState.searchQuery.isBlank()
        }.first { (index, searchCleared) -> index >= 0 || searchCleared }.first
        if (lineIndex >= 0) {
            listState.animateScrollToItem(lineIndex + linesListOffset())
        }
    }

    // Blocking "unacknowledged lines" dialog — surfaced by the VM when the
    // collector tries to finish with any line still marked not-done. Scrolls
    // the list to the first offender so the fix is one tap away.
    if (uiState.firstUncheckedLineId != null) {
        val firstId = uiState.firstUncheckedLineId
        LaunchedEffect(firstId) {
            if (firstId != null) revealLine(firstId)
        }
        UncheckedLinesDialog(
            count = uiState.uncheckedLineCount,
            onDismiss = { viewModel.dismissUncheckedWarning() }
        )
    }

    // Auto-scroll to selected line when barcode is scanned
    LaunchedEffect(uiState.selectedLineId, uiState.scanFocusSeq) {
        val selectedId = uiState.selectedLineId ?: return@LaunchedEffect
        revealLine(selectedId)
    }

    // Show pinned progress bar when header card scrolls out of view
    val isHeaderScrolledAway by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0
        }
    }

    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            PickAppBar(
                title = uiState.document?.number ?: stringResource(R.string.documents),
                onNavigateBack = when {
                    // Show dialog instead of navigating directly
                    uiState.canEdit -> { { showSaveOnBackDialog = true } }
                    guided?.let { !it.isFinished } == true -> { { showGuidedLeave = true } }
                    else -> onNavigateBack
                },
                actions = {
                    if (showSearchAction) {
                        IconButton(onClick = { if (searchOpen) closeSearch() else searchOpen = true }) {
                            Icon(
                                imageVector = if (searchOpen) Icons.Default.Close else Icons.Default.Search,
                                contentDescription = stringResource(
                                    if (searchOpen) R.string.close_search_cd else R.string.search_lines_cd
                                )
                            )
                        }
                    }
                    if (uiState.canEdit) {
                        if (uiState.isProcessingAction) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .size(24.dp)
                                    .padding(end = 8.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            IconButton(onClick = { showPauseConfirm = true }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_pause_24),
                                    contentDescription = stringResource(R.string.pause_document_cd),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (uiState.isPackStage) {
                                        // Pack stage has its own confirm dialog showing parcel counts.
                                        showPackCompleteConfirm = true
                                    } else {
                                        // VM refuses and surfaces the blocking warning when any
                                        // line is still unacknowledged; otherwise it proceeds.
                                        viewModel.saveAndComplete()
                                    }
                                }
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_save_24),
                                    contentDescription = stringResource(R.string.save_complete_cd),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                },
                scrollBehavior = scrollBehavior
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            val g = guided
            when {
                // A park / resume is under way: nothing to tap twice.
                !uiState.showActionBar -> Unit
                // Guided mode: the task's step panel takes the bar's place.
                g != null -> GuidedStepPanel(
                    state = g,
                    targetUnit = viewModel.guidedTargetUnit(),
                    onAction = { action ->
                        when (action.code) {
                            // Carries a typed address: the dialog collects it.
                            GuidedTaskSession.ACTION_MANUAL_CELL -> guidedManualCell = true
                            GuidedTaskSession.ACTION_CANCEL, GuidedTaskSession.ACTION_NO_STOCK -> guidedConfirmAction = action
                            else -> viewModel.guidedAction(action.code)
                        }
                    },
                    onQtyEntry = { guidedQtyOpen = true },
                    onPickBatch = viewModel::guidedPickBatch,
                    onRetry = viewModel::guidedRetry,
                )
                // A guided document is started in place, never locked from here.
                uiState.canStartGuided -> GuidedStartBar(
                    labelRes = uiState.guidedButtonLabelRes,
                    onStartGuided = { viewModel.startGuidedTask() }
                )
                // Parked between Collect and Pack: why, and "Resume" when it is ours.
                uiState.isParked -> uiState.document?.let { doc ->
                    ParkedBar(
                        document = doc,
                        canResume = uiState.canResume,
                        isProcessing = uiState.isProcessingAction,
                        onResume = { viewModel.resumeParkedDocument() }
                    )
                }
                // Refused: no button to press again while the refresh runs.
                uiState.lockRefused && !uiState.hasStageLock -> LockRefusedBar()
                // A collected document back at PACK: the server may offer "Park".
                uiState.canTakeIntoWork && uiState.canPark -> TakeIntoWorkOrParkBar(
                    isProcessing = uiState.isProcessingAction,
                    onTakeIntoWork = { viewModel.takeIntoWork() },
                    onPark = { viewModel.openParkDialog() }
                )
                // Only show "Take into Work" button for LOADED documents
                uiState.canTakeIntoWork -> TakeIntoWorkBar(
                    isProcessing = uiState.isProcessingAction,
                    onTakeIntoWork = { viewModel.takeIntoWork() }
                )
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            if (searchVisible) {
                val searchFocus = remember { FocusRequester() }
                val keyboard = LocalSoftwareKeyboardController.current
                SearchBar(
                    query = uiState.searchQuery,
                    onQueryChange = viewModel::setSearchQuery,
                    placeholder = stringResource(R.string.search_lines_hint),
                    modifier = Modifier.focusRequester(searchFocus)
                )
                // Focus alone does not raise the keyboard on every device.
                LaunchedEffect(Unit) {
                    searchFocus.requestFocus()
                    keyboard?.show()
                }
            }

            // Pinned progress bar — appears when header card scrolls out of
            // view, and for as long as the search field replaces it
            if (uiState.document != null) {
                AnimatedVisibility(
                    visible = isHeaderScrolledAway || searchVisible,
                    enter = expandVertically(),
                    exit = shrinkVertically()
                ) {
                    PinnedProgressBar(
                        totalPlanned = uiState.document?.totalPlanned ?: 0.0,
                        totalActual = uiState.document?.totalActual ?: 0.0,
                        linesTotal = uiState.lines.size,
                        linesCompleted = uiState.lines.count { it.isCompleted },
                        requiresPlan = uiState.requiresPlan,
                        isOverCollected = uiState.hasOvercollectedLine,
                        filterActive = uiState.showOnlyUnchecked,
                        onToggleFilter = { viewModel.toggleUncheckedFilter() }
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
            ) {
                when {
                    uiState.isLoading -> {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(48.dp)
                                .align(Alignment.Center)
                        )
                    }

                    uiState.errorMessage != null -> {
                        val errKey = uiState.errorMessage
                        val errText = if (errKey == DocumentDetailViewModel.ERROR_LOADING_DOCUMENT) {
                            stringResource(R.string.error_loading_document)
                        } else {
                            errKey ?: ""
                        }
                        Text(
                            text = errText,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(16.dp)
                        )
                    }

                    uiState.document != null -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            // Tab bar — only when the document has reached the pack stage.
                            // Before PACK there are no boxes to show; after PACK the tab
                            // stays for read-only inspection through deliver.
                            if (uiState.showBoxesTab) {
                                val tabs = listOf(
                                    DocumentDetailTab.PRODUCTS to stringResource(R.string.tab_products),
                                    DocumentDetailTab.BOXES to stringResource(
                                        R.string.tab_boxes
                                    ) + " (" + uiState.documentBoxes.size + ")"
                                )
                                PrimaryTabRow(
                                    selectedTabIndex = tabs.indexOfFirst { it.first == uiState.activeTab }
                                        .coerceAtLeast(0)
                                ) {
                                    tabs.forEach { (tab, label) ->
                                        Tab(
                                            selected = uiState.activeTab == tab,
                                            onClick = { viewModel.setActiveTab(tab) },
                                            text = { Text(label) }
                                        )
                                    }
                                }
                            }

                            when {
                                uiState.showBoxesTab && uiState.activeTab == DocumentDetailTab.BOXES -> {
                                    BoxesTab(
                                        documentBoxes = uiState.documentBoxes,
                                        boxNamesById = uiState.boxNamesById,
                                        canRemove = uiState.isPackStage,
                                        onRemove = { boxNumber -> viewModel.removeBox(boxNumber) },
                                        labelPrint = LabelPrintState(
                                            enabled = uiState.document?.canPrintLabel == true,
                                            trackingNumber = uiState.document?.trackingNumber,
                                            inFlight = uiState.labelPrintInFlight,
                                        ),
                                        onPrintLabel = { seat -> viewModel.printLabel(seat) }
                                    )
                                }

                                else -> {
                                    LazyColumn(
                                        state = listState,
                                        modifier = Modifier.fillMaxSize(),
                                        contentPadding = PaddingValues(vertical = 8.dp)
                                    ) {
                                        if (!searchVisible) item {
                                            DocumentHeaderCard(
                                                clientName = uiState.document?.clientName ?: "",
                                                clientLanguage = uiState.document?.clientLanguage,
                                                isGuided = uiState.isGuidedCollect,
                                                warehouseName = uiState.document?.warehouseName ?: "",
                                                waybillForeign = uiState.document?.waybillForeign == true,
                                                notes = uiState.document?.notes,
                                                totalPlanned = uiState.document?.totalPlanned ?: 0.0,
                                                totalActual = uiState.document?.totalActual ?: 0.0,
                                                linesTotal = uiState.lines.size,
                                                linesCompleted = uiState.lines.count { it.isCompleted },
                                                requiresPlan = uiState.requiresPlan,
                                                isOverCollected = uiState.hasOvercollectedLine,
                                                filterActive = uiState.showOnlyUnchecked,
                                                onToggleFilter = { viewModel.toggleUncheckedFilter() }
                                            )
                                        }

                                        if (uiState.lines.isEmpty()) {
                                            item {
                                                EmptyState(
                                                    message = stringResource(R.string.no_lines_description),
                                                    icon = R.drawable.outline_inventory_2_24
                                                )
                                            }
                                        } else if (uiState.isSearchEmpty) {
                                            item {
                                                EmptyState(
                                                    message = stringResource(R.string.search_lines_empty),
                                                    icon = R.drawable.outline_inventory_2_24
                                                )
                                            }
                                        } else {
                                            items(
                                                items = uiState.visibleLines,
                                                key = { it.id }
                                            ) { line ->
                                                DocumentLineRow(
                                                    line = line,
                                                    productImage = uiState.productImages[line.productId],
                                                    onQuantityChange = { lineId, qty ->
                                                        if (guided != null) viewModel.guidedSetQuantity(lineId, qty)
                                                        else viewModel.updateLineQuantity(lineId, qty)
                                                    },
                                                    onToggleCompleted = { lineId, completed ->
                                                        if (guided != null) viewModel.guidedSwipe(lineId, completed)
                                                        else viewModel.setLineCompleted(lineId, completed)
                                                    },
                                                    onNoteChange = { lineId, note ->
                                                        viewModel.updateLineNote(lineId, note)
                                                    },
                                                    onTakePhoto = { lineId ->
                                                        capturingLineId = lineId
                                                    },
                                                    isSelected = uiState.selectedLineId == line.id,
                                                    // Line editing is allowed only during COLLECTING — during PACKING the
                                                    // product list is strictly read-only per the server-owned invariant.
                                                    canEdit = uiState.canEditLines,
                                                    allowsOverPlan = uiState.allowsOverPlan,
                                                    requiresPlan = uiState.requiresPlan,
                                                    scanOnly = uiState.scanOnly,
                                                    // Guided: the task owns the lines; only the step's
                                                    // line swipes (its main action) and takes +/−.
                                                    swipeEnabled = guided?.let { g ->
                                                        !g.isFinished && g.canAct && g.primaryAction != null &&
                                                            viewModel.isGuidedFocusLine(line.id)
                                                    } ?: uiState.canEditLines,
                                                    quantityEditable = guided?.let {
                                                        viewModel.isGuidedQuantityEditable(line.id)
                                                    } ?: uiState.canEditLines
                                                )
                                            }
                                        }

                                        item {
                                            Spacer(modifier = Modifier.height(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PinnedProgressBar(
    totalPlanned: Double,
    totalActual: Double,
    linesTotal: Int,
    linesCompleted: Int,
    requiresPlan: Boolean,
    isOverCollected: Boolean,
    filterActive: Boolean,
    onToggleFilter: () -> Unit,
    modifier: Modifier = Modifier
) {
    val progress = if (requiresPlan && totalPlanned > 0) {
        (totalActual / totalPlanned).toFloat().coerceIn(0f, 1f)
    } else 0f

    val isComplete = linesCompleted >= linesTotal
    // No backdrop of its own: it reads as part of the screen. Only the
    // unchecked filter tints it, so the narrowed list is never missed.
    val containerColor = if (filterActive) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        Color.Transparent
    }
    val onContainerColor = if (filterActive) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleFilter),
        color = containerColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (filterActive) {
                        Icon(
                            painter = painterResource(R.drawable.outline_filter_alt_24),
                            contentDescription = stringResource(R.string.filter_unchecked_active_cd),
                            tint = onContainerColor,
                            modifier = Modifier
                                .size(16.dp)
                                .padding(end = 4.dp)
                        )
                    }
                    Text(
                        text = stringResource(R.string.actual, totalActual),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isOverCollected) MaterialTheme.colorScheme.error
                        else onContainerColor
                    )
                }
                Text(
                    text = stringResource(R.string.lines_progress_fmt, linesCompleted, linesTotal),
                    style = MaterialTheme.typography.labelMedium,
                    color = onContainerColor
                )
            }

            if (requiresPlan) {
                Spacer(modifier = Modifier.height(4.dp))

                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CardShape),
                    color = when {
                        isOverCollected -> MaterialTheme.colorScheme.error
                        isComplete -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.primary
                    },
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DocumentHeaderCard(
    clientName: String,
    clientLanguage: String?,
    isGuided: Boolean,
    warehouseName: String,
    waybillForeign: Boolean,
    notes: String?,
    totalPlanned: Double,
    totalActual: Double,
    linesTotal: Int,
    linesCompleted: Int,
    requiresPlan: Boolean,
    isOverCollected: Boolean,
    filterActive: Boolean,
    onToggleFilter: () -> Unit,
    modifier: Modifier = Modifier
) {
    val progress = if (requiresPlan && totalPlanned > 0) {
        (totalActual / totalPlanned).toFloat().coerceIn(0f, 1f)
    } else 0f

    val isComplete = linesCompleted >= linesTotal

    PickElevatedCard(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        onClick = onToggleFilter,
        containerColor = when {
            filterActive -> MaterialTheme.colorScheme.tertiaryContainer
            isOverCollected -> MaterialTheme.colorScheme.errorContainer
            isComplete -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.surfaceVariant
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            // Client name
            if (clientName.isNotBlank()) {
                Text(
                    text = clientName,
                    style = MaterialTheme.typography.titleMedium,
                    color = when {
                        filterActive -> MaterialTheme.colorScheme.onTertiaryContainer
                        isOverCollected -> MaterialTheme.colorScheme.onErrorContainer
                        isComplete -> MaterialTheme.colorScheme.onSecondaryContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Spacer(modifier = Modifier.height(4.dp))
            }

            // Warehouse name + the client's preferred language, which tells the
            // worker which paperwork/labels the order needs.
            if (warehouseName.isNotBlank() || !clientLanguage.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (warehouseName.isNotBlank()) {
                        Text(
                            text = warehouseName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = when {
                                filterActive -> MaterialTheme.colorScheme.onTertiaryContainer
                                isOverCollected -> MaterialTheme.colorScheme.onErrorContainer
                                isComplete -> MaterialTheme.colorScheme.onSecondaryContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    if (isGuided) {
                        ClientLanguageChip(
                            language = stringResource(R.string.task_guided_badge),
                            containerColor = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                    if (!clientLanguage.isNullOrBlank()) {
                        ClientLanguageChip(
                            language = clientLanguage,
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            if (waybillForeign) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(R.drawable.outline_error_24),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.waybill_foreign_notice),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            // ERP-owned document note (read-only)
            if (!notes.isNullOrBlank()) {
                val noteColor = when {
                    filterActive -> MaterialTheme.colorScheme.onTertiaryContainer
                    isOverCollected -> MaterialTheme.colorScheme.onErrorContainer
                    isComplete -> MaterialTheme.colorScheme.onSecondaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(
                    text = stringResource(R.string.document_note_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = noteColor.copy(alpha = 0.7f)
                )
                Text(
                    text = notes,
                    style = MaterialTheme.typography.bodyMedium,
                    color = noteColor
                )
                Spacer(modifier = Modifier.height(12.dp))
            }

            // Progress bar
            if (requiresPlan) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(CardShape),
                    color = when {
                        isOverCollected -> MaterialTheme.colorScheme.error
                        isComplete -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.primary
                    },
                    trackColor = MaterialTheme.colorScheme.surface
                )

                Spacer(modifier = Modifier.height(12.dp))
            }

            // Stats row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    if (requiresPlan) {
                        Text(
                            text = stringResource(R.string.planned, totalPlanned),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isComplete) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                    }
                    Text(
                        text = stringResource(R.string.actual, totalActual),
                        style = MaterialTheme.typography.titleMedium,
                        color = when {
                            isOverCollected -> MaterialTheme.colorScheme.error
                            isComplete -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = stringResource(R.string.lines_progress_fmt, linesCompleted, linesTotal),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isComplete) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun GuidedStartBar(
    @StringRes labelRes: Int,
    onStartGuided: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        tonalElevation = 3.dp,
        shadowElevation = 8.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Button(
                onClick = onStartGuided,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(labelRes))
            }
        }
    }
}

@Composable
private fun TakeIntoWorkBar(
    isProcessing: Boolean,
    onTakeIntoWork: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        tonalElevation = 3.dp,
        shadowElevation = 8.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Button(
                onClick = onTakeIntoWork,
                enabled = !isProcessing,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isProcessing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(stringResource(R.string.take_into_work))
                }
            }
        }
    }
}

@Composable
private fun LockRefusedBar(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        tonalElevation = 3.dp,
        shadowElevation = 8.dp
    ) {
        Text(
            text = stringResource(R.string.document_already_taken),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        )
    }
}

@Composable
private fun SaveOnBackDialog(
    onSave: () -> Unit,
    onPause: () -> Unit,
    onRelease: () -> Unit,
    onDismiss: () -> Unit
) {
    // Three explicit ways out. A Yes/No here read "No" as "don't complete,
    // just leave" while it released the document back to the queue.
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.save_document_dialog_title))
        },
        text = {
            Text(stringResource(R.string.save_document_dialog_message))
        },
        confirmButton = {
            TextButton(onClick = onSave) {
                Text(stringResource(R.string.complete_document))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onRelease) {
                    Text(stringResource(R.string.release_document))
                }
                TextButton(onClick = onPause) {
                    Text(stringResource(R.string.pause_document))
                }
            }
        }
    )
}

@Composable
private fun PauseConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.pause_document_dialog_title))
        },
        text = {
            Text(stringResource(R.string.pause_document_dialog_message))
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.yes))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.no))
            }
        }
    )
}

@Composable
private fun UncheckedLinesDialog(
    count: Int,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.unchecked_lines_dialog_title))
        },
        text = {
            Text(stringResource(R.string.unchecked_lines_dialog_message_fmt, count))
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.ok))
            }
        }
    )
}

// ============================================
// Pack-stage: Boxes tab + parcel weight dialog + pack completion dialog
// ============================================

/**
 * Boxes tab content — a flat list of DocumentBox rows sorted parcels-first
 * (the underlying DAO query applies ORDER BY is_parcel DESC). Parcel rows
 * are visually accented to signal their status as delivery places. In PACKING
 * state swipe-to-delete calls BOX_REMOVE; otherwise rows are read-only.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BoxesTab(
    documentBoxes: List<DocumentBox>,
    boxNamesById: Map<String, String>,
    canRemove: Boolean,
    onRemove: (Int) -> Unit,
    labelPrint: LabelPrintState,
    onPrintLabel: (seat: Int?) -> Unit,
    modifier: Modifier = Modifier
) {
    val parcelCount = documentBoxes.count { it.isParcel }
    val packageCount = documentBoxes.size - parcelCount

    Column(modifier = modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainer
        ) {
            Row(
                modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(vertical = 4.dp)) {
                    Text(
                        text = stringResource(R.string.pack_summary_fmt, parcelCount, packageCount),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (!labelPrint.trackingNumber.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.label_waybill_fmt, labelPrint.trackingNumber),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (labelPrint.enabled) {
                    // Every seat at once — the per-box buttons print one seat.
                    OutlinedButton(
                        onClick = { onPrintLabel(null) },
                        enabled = labelPrint.inFlight == null
                    ) {
                        if (labelPrint.inFlight == 0) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(painter = painterResource(R.drawable.outline_print_24), contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.label_print_all))
                    }
                }
            }
        }

        if (documentBoxes.isEmpty()) {
            EmptyState(
                message = stringResource(R.string.scan_box_barcode),
                icon = R.drawable.outline_inventory_2_24
            )
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(items = documentBoxes, key = { "${it.documentId}_${it.boxNumber}" }) { box ->
                val name = boxNamesById[box.boxId]
                if (canRemove) {
                    // Swipe triggers the remove request but never confirms the
                    // dismissal locally — the card snaps back, and the row only
                    // disappears once the server-confirmed delete clears it from
                    // the DAO. The `submitted` guard is required because
                    // confirmValueChange is re-evaluated throughout the drag
                    // while we keep rejecting the target; without it a single
                    // swipe emits dozens of BOX_REMOVE messages.
                    var submitted by remember { mutableStateOf(false) }
                    LaunchedEffect(submitted) {
                        if (submitted) {
                            delay(1500L)
                            submitted = false
                        }
                    }
                    // confirmValueChange is deprecated without a drop-in replacement; the veto
                    // (always false, card snaps back) is the swipe-as-button behaviour we
                    // rely on. Move to SwipeToDismissBox(onDismiss) + reset() with a device test.
                    @Suppress("DEPRECATION")
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            if (value != SwipeToDismissBoxValue.Settled && !submitted) {
                                submitted = true
                                onRemove(box.boxNumber)
                            }
                            false
                        }
                    )
                    // The red "delete slot" surface is always rendered as
                    // background — SwipeToDismissBox only exposes it while the
                    // card is displaced, so it appears the moment the user
                    // starts dragging. targetValue cannot be used as a drag
                    // signal here because confirmValueChange=false keeps it
                    // pinned to Settled throughout the gesture.
                    // The row fades while the BOX_REMOVE is in flight so the
                    // pending state is visible after release.
                    val rowAlpha by animateFloatAsState(
                        targetValue = if (submitted) 0.4f else 1f,
                        label = "boxRowAlpha"
                    )
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                        SwipeToDismissBox(
                            state = dismissState,
                            backgroundContent = {
                                Surface(
                                    modifier = Modifier.fillMaxSize(),
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = CardShape
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 20.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.outline_delete_24),
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                        Icon(
                                            painter = painterResource(R.drawable.outline_delete_24),
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                }
                            }
                        ) {
                            Box(modifier = Modifier.alpha(rowAlpha)) {
                                DocumentBoxRow(box = box, name = name, labelPrint = labelPrint, onPrintLabel = onPrintLabel)
                            }
                        }
                    }
                } else {
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                        DocumentBoxRow(box = box, name = name, labelPrint = labelPrint, onPrintLabel = onPrintLabel)
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

/** What the boxes tab needs to offer carrier label printing (server-decided). */
private data class LabelPrintState(
    val enabled: Boolean,
    val trackingNumber: String?,
    // 0 = every seat printing, n = seat n printing, null = idle.
    val inFlight: Int?,
)

@Composable
private fun DocumentBoxRow(
    box: DocumentBox,
    name: String?,
    labelPrint: LabelPrintState,
    onPrintLabel: (seat: Int?) -> Unit,
    modifier: Modifier = Modifier
) {
    val accentColor = if (box.isParcel) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    PickElevatedCard(
        modifier = modifier,
        containerColor = if (box.isParcel) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = if (box.isParcel) 2.dp else 0.dp,
                    color = accentColor,
                    shape = CardShape
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (box.isParcel) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outline
                        }
                    ) {
                        Text(
                            text = stringResource(
                                if (box.isParcel) R.string.parcel_badge else R.string.package_badge
                            ).uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (box.isParcel) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = name ?: box.barcode,
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (box.seat > 0) {
                        stringResource(R.string.label_seat_fmt, box.seat) + " · " + box.status
                    } else {
                        box.status
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (box.isParcel) {
                Text(
                    text = stringResource(R.string.box_weight_fmt, box.weight),
                    style = MaterialTheme.typography.titleMedium
                )
            }
            if (labelPrint.enabled && box.seat > 0) {
                // This box's own label: each seat's marking has its own barcode.
                IconButton(
                    onClick = { onPrintLabel(box.seat) },
                    enabled = labelPrint.inFlight == null
                ) {
                    if (labelPrint.inFlight == box.seat) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.outline_print_24),
                            contentDescription = stringResource(R.string.label_print_seat, box.seat)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Parcel weight entry dialog. Modal — the screen blocks new scans while this
 * is open so the next parcel barcode cannot race ahead of the current one.
 * Grams only (integer), matches the server-side unit.
 */
@Composable
private fun ParcelWeightDialog(
    box: DomainBox,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val weight = input.toIntOrNull() ?: 0
    val canSubmit = weight > 0

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.parcel_weight_title)) },
        text = {
            Column {
                Text(
                    text = box.barcode,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { new -> input = new.filter { it.isDigit() } },
                    label = { Text(stringResource(R.string.parcel_weight_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { if (canSubmit) onConfirm(weight) }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { if (canSubmit) onConfirm(weight) }, enabled = canSubmit) {
                Text(stringResource(R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.no))
            }
        }
    )
}

/**
 * Pack-stage completion confirmation. Surfaces the parcel/package counts so
 * the worker sees what they're about to ship. The confirm button is disabled
 * when no parcel is present — the server rejects that case anyway (the
 * STAGE_COMPLETE guard requires ≥1 parcel), but gating locally saves a round
 * trip and avoids a confusing error toast.
 */
@Composable
private fun PackCompleteDialog(
    parcelCount: Int,
    packageCount: Int,
    canComplete: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.complete_pack_title)) },
        text = {
            Column {
                Text(stringResource(R.string.complete_pack_message, parcelCount, packageCount))
                if (!canComplete) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.pack_requires_parcel),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = canComplete) {
                Text(stringResource(R.string.yes))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.no))
            }
        }
    )
}

@Composable
private fun BarcodeAlertDialog(
    alertType: BarcodeAlertType,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        textContentColor = MaterialTheme.colorScheme.onErrorContainer,
        text = {
            Text(
                text = stringResource(alertType.resId),
                style = MaterialTheme.typography.bodyLarge
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.ok),
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    )
}
