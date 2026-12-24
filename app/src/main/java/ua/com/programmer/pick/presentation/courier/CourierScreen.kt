package ua.com.programmer.pick.presentation.courier

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import ua.com.programmer.pick.R
import ua.com.programmer.pick.core.scanner.CameraScannerManager
import ua.com.programmer.pick.domain.model.CourierOperation
import ua.com.programmer.pick.domain.model.CourierParcel
import ua.com.programmer.pick.domain.model.CourierParcelStatus
import ua.com.programmer.pick.domain.model.CourierPickup
import ua.com.programmer.pick.domain.model.TaskMessage
import ua.com.programmer.pick.presentation.common.ConfirmDialog
import ua.com.programmer.pick.presentation.common.DestructiveConfirmDialog
import ua.com.programmer.pick.presentation.common.EmptyState
import ua.com.programmer.pick.presentation.common.LoadingButton
import ua.com.programmer.pick.presentation.common.LoadingOutlinedButton
import ua.com.programmer.pick.presentation.common.OfflineBanner
import ua.com.programmer.pick.presentation.common.PickAppBar
import ua.com.programmer.pick.presentation.common.PickElevatedCard
import ua.com.programmer.pick.presentation.common.PickOutlinedCard
import ua.com.programmer.pick.presentation.task.TaskMessageBanner
import ua.com.programmer.pick.ui.theme.CardShape
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What waits for the courier's confirmation. */
private sealed interface CourierConfirm {
    data class Undo(val parcel: CourierParcel) : CourierConfirm
    data class Close(val pickup: CourierPickup) : CourierConfirm
    data class HandOver(val pickup: CourierPickup) : CourierConfirm
}

@Composable
fun CourierRoute(
    onNavigateBack: () -> Unit,
    viewModel: CourierViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    LifecycleResumeEffect(Unit) {
        viewModel.setScreenActive(true)
        onPauseOrDispose { viewModel.setScreenActive(false) }
    }
    LaunchedEffect(Unit) {
        viewModel.openPdf.collect { uri ->
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                viewModel.onNoPdfViewer()
            }
        }
    }

    CourierScreen(
        uiState = uiState,
        cameraScanner = viewModel.cameraScanner,
        onNavigateBack = onNavigateBack,
        onSelectTab = viewModel::selectTab,
        onCameraOpen = viewModel::setCameraOpen,
        onUndo = { viewModel.undo(it.documentId, it.trackingNumber) },
        onClosePickup = viewModel::closePickup,
        onHandOver = { viewModel.handOver(it.id) },
        onOpenRegistry = { viewModel.openRegistry(it.id) },
        onDismissOperation = { viewModel.dismissOperation(it.seq) },
        onDismissPickup = { viewModel.dismissPickup(it.id) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CourierScreen(
    uiState: CourierUiState,
    cameraScanner: CameraScannerManager?,
    onNavigateBack: () -> Unit,
    onSelectTab: (CourierTab) -> Unit,
    onCameraOpen: (Boolean) -> Unit,
    onUndo: (CourierParcel) -> Unit,
    onClosePickup: () -> Unit,
    onHandOver: (CourierPickup) -> Unit,
    onOpenRegistry: (CourierPickup) -> Unit,
    onDismissOperation: (CourierOperation) -> Unit,
    onDismissPickup: (CourierPickup) -> Unit,
) {
    var confirm by remember { mutableStateOf<CourierConfirm?>(null) }

    Scaffold(
        topBar = {
            PickAppBar(
                title = stringResource(R.string.courier_pickup),
                onNavigateBack = onNavigateBack,
                actions = {
                    if (cameraScanner != null) {
                        IconButton(onClick = { onCameraOpen(!uiState.isCameraOpen) }) {
                            Icon(
                                painter = painterResource(R.drawable.baseline_photo_camera_24),
                                contentDescription = stringResource(R.string.courier_scan_camera_cd),
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (uiState.tab == CourierTab.CURRENT && uiState.hasCurrentWork) {
                CloseBar(uiState, onClose = { uiState.current?.let { confirm = CourierConfirm.Close(it) } })
            }
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            OfflineBanner(isOffline = !uiState.isOnline)
            PrimaryTabRow(selectedTabIndex = uiState.tab.ordinal) {
                Tab(
                    selected = uiState.tab == CourierTab.CURRENT,
                    onClick = { onSelectTab(CourierTab.CURRENT) },
                    text = { Text(stringResource(R.string.courier_tab_current), maxLines = 1) },
                )
                Tab(
                    selected = uiState.tab == CourierTab.CLOSED,
                    onClick = { onSelectTab(CourierTab.CLOSED) },
                    text = {
                        val count = uiState.closed.size + uiState.handedOver.size
                        Text(stringResource(R.string.courier_tab_closed_fmt, count), maxLines = 1)
                    },
                )
            }
            uiState.notice?.let { NoticeBar(it) }
            if (uiState.isCameraOpen && cameraScanner != null) {
                CourierCameraPanel(
                    scanner = cameraScanner,
                    onPermissionDenied = { onCameraOpen(false) },
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .fillMaxWidth()
                        .height(220.dp)
                        .clip(CardShape),
                )
            }
            when (uiState.tab) {
                CourierTab.CURRENT -> CurrentTab(
                    uiState = uiState,
                    onUndo = { confirm = CourierConfirm.Undo(it) },
                    onDismissOperation = onDismissOperation,
                    modifier = Modifier.weight(1f),
                )
                CourierTab.CLOSED -> ClosedTab(
                    uiState = uiState,
                    onHandOver = { confirm = CourierConfirm.HandOver(it) },
                    onOpenRegistry = onOpenRegistry,
                    onDismissOperation = onDismissOperation,
                    onDismissPickup = onDismissPickup,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    when (val c = confirm) {
        is CourierConfirm.Undo -> DestructiveConfirmDialog(
            title = stringResource(R.string.courier_undo_title),
            message = stringResource(
                R.string.courier_undo_message_fmt, c.parcel.trackingNumber, c.parcel.documentNumber,
            ),
            confirmText = stringResource(R.string.courier_undo_confirm),
            dismissText = stringResource(R.string.no),
            onConfirm = {
                confirm = null
                onUndo(c.parcel)
            },
            onDismiss = { confirm = null },
        )
        is CourierConfirm.Close -> ConfirmDialog(
            title = stringResource(R.string.courier_close_title),
            message = stringResource(R.string.courier_close_message_fmt, c.pickup.number, c.pickup.shipments),
            confirmText = stringResource(R.string.courier_close),
            onConfirm = {
                confirm = null
                onClosePickup()
            },
            onDismiss = { confirm = null },
        )
        is CourierConfirm.HandOver -> ConfirmDialog(
            title = stringResource(R.string.courier_hand_over_title),
            message = stringResource(R.string.courier_hand_over_message_fmt, c.pickup.number, c.pickup.shipments),
            confirmText = stringResource(R.string.courier_hand_over),
            onConfirm = {
                confirm = null
                onHandOver(c.pickup)
            },
            onDismiss = { confirm = null },
        )
        null -> Unit
    }
}

/** Same banner as on the guided task screen. */
@Composable
private fun NoticeBar(notice: CourierNotice) {
    TaskMessageBanner(
        message = TaskMessage(
            level = when {
                notice.isError -> TaskMessage.LEVEL_ERROR
                notice.isWarning -> TaskMessage.LEVEL_WARNING
                else -> TaskMessage.LEVEL_INFO
            },
            text = notice.serverText ?: stringResource(notice.resId, notice.arg),
        ),
    )
}

@Composable
private fun CurrentTab(
    uiState: CourierUiState,
    onUndo: (CourierParcel) -> Unit,
    onDismissOperation: (CourierOperation) -> Unit,
    modifier: Modifier = Modifier,
) {
    val parcels = uiState.parcels
    val pending = uiState.pendingScans
    val rejected = uiState.rejectedScans
    Column(modifier = modifier.fillMaxWidth()) {
        if (!uiState.hasCurrentWork) {
            EmptyState(
                title = stringResource(R.string.courier_empty_title),
                message = stringResource(R.string.courier_empty_message),
                icon = R.drawable.baseline_qr_code_scanner_24,
            )
            return@Column
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            // Always there, even empty: the first item anchors the scroll, so a
            // new card shows up under it instead of above the visible area.
            item(key = "summary") {
                if (uiState.current != null || pending.isNotEmpty()) {
                    SummaryCard(uiState.current, pending.size)
                } else {
                    Spacer(Modifier.height(8.dp))
                }
            }
            operationItems(rejected, onDismissOperation)
            operationItems(pending, onDismissOperation)
            items(parcels, key = { "p" + it.documentId }) { parcel ->
                ParcelCard(
                    parcel = parcel,
                    canUndo = uiState.isOnline && !uiState.isBusy,
                    onUndo = { onUndo(parcel) }.takeIf { parcel.status == CourierParcelStatus.ACTIVE },
                )
            }
        }
    }
}

/** Docked like the document's action bar. */
@Composable
private fun CloseBar(uiState: CourierUiState, onClose: () -> Unit) {
    val reason = when {
        !uiState.isOnline -> R.string.courier_close_offline
        uiState.pendingScans.isNotEmpty() -> R.string.courier_close_unsent
        else -> null
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (reason != null) {
                Text(
                    text = stringResource(reason),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            LoadingButton(
                text = stringResource(R.string.courier_close),
                onClick = onClose,
                enabled = uiState.canClose,
                isLoading = uiState.isBusy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SummaryCard(pickup: CourierPickup?, pendingCount: Int) {
    PickElevatedCard(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (pickup != null) {
                Text(
                    text = stringResource(R.string.courier_registry_fmt, pickup.number),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(text = totals(pickup), style = MaterialTheme.typography.bodyMedium)
            }
            if (pendingCount > 0) {
                Text(
                    text = stringResource(R.string.courier_pending_count_fmt, pendingCount),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

private fun LazyListScope.operationItems(
    operations: List<CourierOperation>,
    onDismiss: (CourierOperation) -> Unit,
) {
    items(operations, key = { "o" + it.seq }) { operation ->
        StatusCard(
            title = operation.target,
            subtitle = formatTime(operation.clientTs),
            status = if (operation.isRejected) {
                operation.errorMessage.orEmpty()
            } else {
                stringResource(R.string.courier_waiting)
            },
            isError = operation.isRejected,
            onDismiss = { onDismiss(operation) }.takeIf { operation.isRejected },
        )
    }
}

@Composable
private fun ParcelCard(parcel: CourierParcel, canUndo: Boolean, onUndo: (() -> Unit)?) {
    PickOutlinedCard(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                ParcelText(parcel)
                if (parcel.status == CourierParcelStatus.SKIPPED) {
                    Text(
                        text = stringResource(R.string.courier_skipped),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (onUndo != null) {
                IconButton(onClick = onUndo, enabled = canUndo) {
                    Icon(
                        painter = painterResource(R.drawable.outline_delete_24),
                        contentDescription = stringResource(R.string.courier_undo_confirm),
                    )
                }
            }
        }
    }
}

@Composable
private fun ParcelText(parcel: CourierParcel) {
    Text(text = parcel.trackingNumber, style = MaterialTheme.typography.titleMedium)
    Text(
        text = listOfNotNull(parcel.documentNumber, parcel.clientName).joinToString(" · "),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Text(
        text = stringResource(R.string.courier_parcel_size_fmt, parcel.seats, formatWeight(parcel.weightKg)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A line about an operation: waiting to be sent, or refused by the server. */
@Composable
private fun StatusCard(
    title: String,
    subtitle: String,
    status: String,
    isError: Boolean,
    onDismiss: (() -> Unit)?,
) {
    val container = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface
    val content: Color =
        if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
    val accent = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
    PickOutlinedCard(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        borderColor = accent,
        containerColor = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(if (isError) R.drawable.outline_error_24 else R.drawable.outline_schedule_24),
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(text = "$subtitle · $status", style = MaterialTheme.typography.bodyMedium)
            }
            if (onDismiss != null) {
                IconButton(onClick = onDismiss) {
                    Icon(imageVector = Icons.Default.Close, contentDescription = stringResource(R.string.close))
                }
            }
        }
    }
}

@Composable
private fun ClosedTab(
    uiState: CourierUiState,
    onHandOver: (CourierPickup) -> Unit,
    onOpenRegistry: (CourierPickup) -> Unit,
    onDismissOperation: (CourierOperation) -> Unit,
    onDismissPickup: (CourierPickup) -> Unit,
    modifier: Modifier = Modifier,
) {
    val closed = uiState.closed
    val handedOver = uiState.handedOver
    if (closed.isEmpty() && handedOver.isEmpty()) {
        EmptyState(
            message = stringResource(R.string.courier_no_closed),
            modifier = modifier,
        )
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        items(handedOver, key = { "h" + it.id }) { pickup ->
            HandedOverCard(pickup, onDismiss = { onDismissPickup(pickup) })
        }
        items(closed, key = { "c" + it.pickup.id }) { item ->
            ClosedCard(
                item = item,
                isOnline = uiState.isOnline,
                isBusy = uiState.isBusy,
                onHandOver = { onHandOver(item.pickup) },
                onOpenRegistry = { onOpenRegistry(item.pickup) },
                onDismissOperation = onDismissOperation,
            )
        }
    }
}

@Composable
private fun ClosedCard(
    item: ClosedPickup,
    isOnline: Boolean,
    isBusy: Boolean,
    onHandOver: () -> Unit,
    onOpenRegistry: () -> Unit,
    onDismissOperation: (CourierOperation) -> Unit,
) {
    val pickup = item.pickup
    item.refusal?.let { refusal ->
        StatusCard(
            title = stringResource(R.string.courier_registry_fmt, pickup.number),
            subtitle = formatTime(refusal.clientTs),
            status = refusal.errorMessage.orEmpty(),
            isError = true,
            onDismiss = { onDismissOperation(refusal) },
        )
    }
    PickOutlinedCard(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        borderColor = if (item.isHandoverPending) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.courier_registry_fmt, pickup.number),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(text = totals(pickup), style = MaterialTheme.typography.bodyMedium)
            SkippedList(pickup)
            Spacer(Modifier.height(12.dp))
            if (item.isHandoverPending) {
                Text(
                    text = stringResource(R.string.courier_handover_waiting),
                    style = MaterialTheme.typography.titleSmall,
                )
            } else {
                LoadingButton(
                    text = stringResource(R.string.courier_hand_over),
                    onClick = onHandOver,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(8.dp))
            LoadingOutlinedButton(
                text = stringResource(R.string.courier_open_pdf),
                onClick = onOpenRegistry,
                enabled = isOnline && !isBusy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun HandedOverCard(pickup: CourierPickup, onDismiss: () -> Unit) {
    PickOutlinedCard(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        borderColor = MaterialTheme.colorScheme.error,
    ) {
        Row(modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.courier_handed_over_fmt, pickup.number),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(text = totals(pickup), style = MaterialTheme.typography.bodyMedium)
                SkippedList(pickup)
            }
            IconButton(onClick = onDismiss) {
                Icon(imageVector = Icons.Default.Close, contentDescription = stringResource(R.string.close))
            }
        }
    }
}

@Composable
private fun SkippedList(pickup: CourierPickup) {
    val skipped = pickup.skipped
    if (skipped.isEmpty()) return
    Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.courier_skipped_title_fmt, skipped.size),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.error,
        )
        skipped.forEach { parcel -> Column { ParcelText(parcel) } }
    }
}

@Composable
private fun totals(pickup: CourierPickup?): String = stringResource(
    R.string.courier_totals_fmt,
    pickup?.shipments ?: 0,
    pickup?.seats ?: 0,
    formatWeight(pickup?.weightKg ?: 0.0),
)

private fun formatWeight(kg: Double): String = DecimalFormat("0.##").format(kg)

private fun formatTime(ts: Long): String = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(ts))
