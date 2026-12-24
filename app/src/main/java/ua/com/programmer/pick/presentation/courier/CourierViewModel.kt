package ua.com.programmer.pick.presentation.courier

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ua.com.programmer.pick.R
import ua.com.programmer.pick.core.scanner.BarcodeService
import ua.com.programmer.pick.core.scanner.CameraScannerManager
import ua.com.programmer.pick.core.util.AppLog
import ua.com.programmer.pick.core.util.CourierPdfStore
import ua.com.programmer.pick.core.util.NetworkMonitor
import ua.com.programmer.pick.core.util.NoticeAlert
import ua.com.programmer.pick.domain.model.CourierEvent
import ua.com.programmer.pick.domain.model.CourierResult
import ua.com.programmer.pick.domain.repository.CourierRepository
import javax.inject.Inject

/**
 * Courier pickup: any scan goes to the server as it is — it alone knows a
 * waybill. Scans and hand-overs work offline through the repository's queue;
 * close, undo and the PDF need the network.
 */
@HiltViewModel
class CourierViewModel @Inject constructor(
    private val repository: CourierRepository,
    private val barcodeService: BarcodeService,
    private val alert: NoticeAlert,
    private val pdfStore: CourierPdfStore,
    networkMonitor: NetworkMonitor,
) : ViewModel() {

    companion object {
        /** Same cadence as the document list. */
        const val POLL_INTERVAL_MS = 8_000L
        private const val TAG = "CourierViewModel"
    }

    private val _uiState = MutableStateFlow(CourierUiState())
    val uiState: StateFlow<CourierUiState> = _uiState.asStateFlow()

    /** Null on a terminal without a camera. */
    val cameraScanner: CameraScannerManager? =
        barcodeService.getCameraScannerManager().takeIf { barcodeService.isCameraScannerAvailable.value }

    private val _openPdf = Channel<Uri>(Channel.CONFLATED)
    val openPdf: Flow<Uri> = _openPdf.receiveAsFlow()

    // Non-null while the screen is resumed. The scanner service is app-wide: a
    // scan on another screen must not land in the registry.
    private var pollJob: Job? = null

    init {
        networkMonitor.isOnline
            .onEach { online -> _uiState.update { it.copy(isOnline = online) } }
            .launchIn(viewModelScope)
        repository.pickups
            .onEach { pickups -> _uiState.update { it.copy(pickups = pickups) } }
            .launchIn(viewModelScope)
        repository.operations
            .onEach { operations -> _uiState.update { it.copy(operations = operations) } }
            .launchIn(viewModelScope)
        repository.events
            .onEach(::onEvent)
            .launchIn(viewModelScope)
        barcodeService.scannedBarcodes
            .onEach { if (pollJob != null) onScan(it.rawValue) }
            .launchIn(viewModelScope)
    }

    /**
     * Sends what waits and re-reads the registries while the screen is up: the
     * panel may undo a parcel, and "online" does not mean the server answers.
     */
    fun setScreenActive(active: Boolean) {
        pollJob?.cancel()
        pollJob = if (!active) null else viewModelScope.launch {
            while (true) {
                if (repository.sendPending()) repository.refresh()
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    // Not on pause: the camera permission dialog pauses the screen too.
    override fun onCleared() = setCameraOpen(false)

    private suspend fun onScan(code: String) {
        // One tap — one waybill: the camera would read the same label again.
        setCameraOpen(false)
        _uiState.update { it.copy(tab = CourierTab.CURRENT) }
        if (!repository.scan(code)) {
            showNotice(R.string.courier_already_scanned_fmt, code, isWarning = true)
        } else if (!_uiState.value.isOnline) {
            showNotice(R.string.courier_saved_offline_fmt, code, isWarning = true)
        }
    }

    private fun onEvent(event: CourierEvent) {
        when (event) {
            is CourierEvent.Added -> showNotice(R.string.courier_added_fmt, event.parcel.trackingNumber)
            is CourierEvent.AlreadyInPickup -> showNotice(R.string.courier_already_fmt, event.trackingNumber)
            is CourierEvent.HandedOver ->
                if (event.pickup.skipped.isEmpty()) {
                    showNotice(R.string.courier_handed_over_fmt, event.pickup.number)
                } else {
                    showNotice(R.string.courier_handed_over_skipped_fmt, event.pickup.number, isError = true)
                    alert.play()
                }
            is CourierEvent.Refused -> {
                refuse(event.message)
                alert.play()
            }
        }
    }

    fun selectTab(tab: CourierTab) = _uiState.update { it.copy(tab = tab) }

    fun setCameraOpen(open: Boolean) {
        if (_uiState.value.isCameraOpen == open) return
        if (!open) barcodeService.stopCameraScanner()
        _uiState.update { it.copy(isCameraOpen = open) }
    }

    fun closePickup() {
        val pickup = _uiState.value.current ?: return
        online({ repository.close(pickup.id) }) {
            _uiState.update { it.copy(tab = CourierTab.CLOSED) }
            showNotice(R.string.courier_closed_fmt, pickup.number)
        }
    }

    fun undo(documentId: String, trackingNumber: String) =
        online({ repository.undo(documentId) }) { showNotice(R.string.courier_undone_fmt, trackingNumber) }

    fun openRegistry(pickupId: String) = online({ repository.registryPdf(pickupId) }) { bytes ->
        runCatching { pdfStore.save(pickupId, bytes) }
            .onSuccess { _openPdf.trySend(it) }
            .onFailure {
                AppLog.e(TAG, "registry pdf not saved: ${it.message}", it)
                showNotice(R.string.courier_pdf_error, isError = true)
            }
    }

    fun onNoPdfViewer() = showNotice(R.string.courier_pdf_no_viewer, isError = true)

    fun handOver(pickupId: String) {
        viewModelScope.launch { repository.handOver(pickupId) }
    }

    fun dismissOperation(seq: Long) {
        viewModelScope.launch { repository.dismissOperation(seq) }
    }

    fun dismissPickup(pickupId: String) {
        viewModelScope.launch { repository.dismissPickup(pickupId) }
    }

    private fun <T> online(call: suspend () -> CourierResult<T>, onSuccess: (T) -> Unit) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(isBusy = true) }
        viewModelScope.launch {
            val result = try {
                call()
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
            when (result) {
                is CourierResult.Success -> onSuccess(result.data)
                is CourierResult.Refused -> refuse(result.message)
                CourierResult.Unreachable -> showNotice(R.string.courier_unreachable, isError = true)
                CourierResult.UnsentScans -> showNotice(R.string.courier_close_unsent, isError = true)
            }
        }
    }

    private fun refuse(message: String) =
        _uiState.update { it.copy(notice = CourierNotice(isError = true, serverText = message)) }

    private fun showNotice(resId: Int, arg: String = "", isError: Boolean = false, isWarning: Boolean = false) =
        _uiState.update {
            it.copy(notice = CourierNotice(isError = isError, isWarning = isWarning, resId = resId, arg = arg))
        }
}
