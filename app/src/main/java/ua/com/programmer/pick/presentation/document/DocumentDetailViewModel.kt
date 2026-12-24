package ua.com.programmer.pick.presentation.document

import androidx.annotation.StringRes
import ua.com.programmer.pick.R
import ua.com.programmer.pick.core.util.AppLog
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ua.com.programmer.pick.core.di.IoDispatcher
import ua.com.programmer.pick.core.scanner.BarcodeService
import ua.com.programmer.pick.core.scanner.ScannedBarcode
import ua.com.programmer.pick.data.local.database.dao.ProductImageDao
import ua.com.programmer.pick.core.util.ImageCompressor
import ua.com.programmer.pick.core.util.LinePhotoStore
import ua.com.programmer.pick.core.util.Result
import ua.com.programmer.pick.data.debug.DebugEventType
import kotlinx.coroutines.withContext
import ua.com.programmer.pick.data.debug.DebugJournal
import ua.com.programmer.pick.data.local.preferences.AppPreferences
import ua.com.programmer.pick.data.mapper.toDocumentBoxDomainList
import ua.com.programmer.pick.data.mapper.toDomain
import ua.com.programmer.pick.data.repository.DocumentTypeConfigProvider
import ua.com.programmer.pick.data.sync.DocumentMissingOnServerException
import ua.com.programmer.pick.data.sync.SyncOrchestrator
import ua.com.programmer.pick.data.local.database.dao.BoxDao
import ua.com.programmer.pick.data.local.database.dao.DocumentBoxDao
import ua.com.programmer.pick.domain.model.AvailableDocumentType
import ua.com.programmer.pick.data.remote.api.DeviceApiException
import ua.com.programmer.pick.domain.model.Box
import ua.com.programmer.pick.domain.model.Document
import ua.com.programmer.pick.domain.model.DocumentLine
import ua.com.programmer.pick.domain.model.LineBatch
import ua.com.programmer.pick.domain.model.DocumentState
import ua.com.programmer.pick.domain.model.ProductImage
import ua.com.programmer.pick.domain.model.ProductLookupHit
import ua.com.programmer.pick.domain.model.ScannedBatch
import ua.com.programmer.pick.domain.repository.DocumentRepository
import ua.com.programmer.pick.domain.repository.LabelPrintRepository
import ua.com.programmer.pick.domain.repository.ParkingRepository
import ua.com.programmer.pick.domain.repository.PrinterNotSelectedException
import ua.com.programmer.pick.domain.repository.PrinterUnreachableException
import ua.com.programmer.pick.domain.repository.LabelPrintRefusal
import ua.com.programmer.pick.domain.repository.LabelPrintRefusedException
import ua.com.programmer.pick.domain.repository.ProductRepository
import ua.com.programmer.pick.domain.repository.GuidedTaskRepository
import ua.com.programmer.pick.core.util.NetworkMonitor
import ua.com.programmer.pick.domain.model.TaskState
import ua.com.programmer.pick.domain.model.TaskStepLine
import ua.com.programmer.pick.presentation.task.GuidedTaskSession
import ua.com.programmer.pick.presentation.task.TaskUiEvent
import ua.com.programmer.pick.presentation.task.TaskUiState
import javax.inject.Inject

@HiltViewModel
class DocumentDetailViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val documentRepository: DocumentRepository,
    private val productImageDao: ProductImageDao,
    private val barcodeService: BarcodeService,
    private val productRepository: ProductRepository,
    private val syncOrchestrator: SyncOrchestrator,
    private val debugJournal: DebugJournal,
    private val boxDao: BoxDao,
    private val documentBoxDao: DocumentBoxDao,
    private val documentTypeConfigProvider: DocumentTypeConfigProvider,
    private val imageCompressor: ImageCompressor,
    private val linePhotoStore: LinePhotoStore,
    private val appPreferences: AppPreferences,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val guidedTaskRepository: GuidedTaskRepository,
    private val networkMonitor: NetworkMonitor,
    private val parkingRepository: ParkingRepository,
    private val labelPrintRepository: LabelPrintRepository,
) : ViewModel() {

    companion object {
        const val ERROR_LOADING_DOCUMENT = "ERROR_LOADING_DOCUMENT"
    }

    // Capability flags for the types this user may work with. Refreshed on every
    // login (via AppPreferences) so ERP updates propagate without relaunch.
    @Volatile
    private var documentTypeConfigs: Map<String, AvailableDocumentType> = emptyMap()

    private val _uiState = MutableStateFlow(DocumentDetailUiState())
    val uiState: StateFlow<DocumentDetailUiState> = _uiState.asStateFlow()

    private val _uiEvents = MutableSharedFlow<DocumentDetailUiEvent>()
    val uiEvents = _uiEvents.asSharedFlow()

    private var currentDocumentId: String? = null
    private var boxesSubscriptionJob: kotlinx.coroutines.Job? = null
    private var parkingFlagsJob: kotlinx.coroutines.Job? = null

    init {
        // Subscribe to barcode scans once when ViewModel is created
        subscribeToScans()
        subscribeToDocumentTypeConfigs()
        subscribeToOrchestratorEvents()
        subscribeToScanOnly()
        networkMonitor.isOnline
            .onEach { online -> _uiState.update { it.copy(isOnline = online) } }
            .launchIn(viewModelScope)
    }

    private fun subscribeToScanOnly() {
        appPreferences.scanOnly
            .onEach { enabled -> _uiState.update { it.copy(scanOnly = enabled) } }
            .launchIn(viewModelScope)
    }

    /**
     * Surface orchestrator-side one-shot events into the document detail
     * stream. Only events that match the currently-loaded document are
     * forwarded, so a LockLost for a different doc (rare but possible if
     * the user back-navigated mid-recovery) doesn't fire a stale banner.
     */
    private fun subscribeToOrchestratorEvents() {
        syncOrchestrator.docSyncEvents
            .onEach { event ->
                when (event) {
                    is SyncOrchestrator.DocSyncEvent.LockLost -> {
                        if (event.documentId == currentDocumentId) {
                            _uiState.update { it.copy(hasStageLock = false) }
                            _uiEvents.emit(
                                DocumentDetailUiEvent.LockLost(
                                    droppedLineCount = event.droppedLineCount,
                                    droppedActualSum = event.droppedActualSum,
                                )
                            )
                        }
                    }
                }
            }
            .launchIn(viewModelScope)
    }

    private fun subscribeToDocumentTypeConfigs() {
        documentTypeConfigProvider.configs
            .onEach { map ->
                documentTypeConfigs = map
                // Re-resolve for the currently loaded doc so flag changes
                // (ERP pushed new config, user logged in again) propagate
                // without requiring a screen reopen.
                val docType = _uiState.value.document?.type ?: return@onEach
                val cfg = documentTypeConfigs[docType]
                _uiState.update {
                    it.copy(
                        allowsOverPlan = cfg?.allowsOverPlanOrDefault() ?: false,
                        allowsExtraLines = cfg?.allowsExtraLinesOrDefault() ?: false,
                        requiresPlan = cfg?.requiresPlanOrDefault() ?: true,
                        isReceivingType = cfg?.isGuidedReceiving == true
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    private fun resolveTypeConfig(docType: String?): AvailableDocumentType? =
        docType?.let { documentTypeConfigs[it] }

    fun load(documentId: String) {
        // Re-entry from config change (screen rotation): the ViewModel survived
        // and already holds the loaded doc plus any hasStageLock claim. Bail
        // before clearing state so the device doesn't drop a server-held lock.
        if (currentDocumentId == documentId && _uiState.value.document != null) {
            return
        }

        // Every document open starts in the "unlocked" state — the worker
        // must retake the document via STAGE_LOCK before the UI enters edit
        // mode. Lock claims are never persisted across document open/close
        // (see feedback memory "Document lock state is never client-persisted").
        syncOrchestrator.clearStageLockClaim(documentId)

        // Reset state completely when loading a different document.
        if (currentDocumentId != documentId) {
            // The device-wide flags are collected once, in init.
            _uiState.update {
                DocumentDetailUiState(isLoading = true, scanOnly = it.scanOnly, isOnline = it.isOnline)
            }
        } else {
            _uiState.update { it.copy(isLoading = true, hasStageLock = false) }
        }

        currentDocumentId = documentId

        viewModelScope.launch {
            try {
                // Request products for this document from server (async, updates local DB)
                syncOrchestrator.requestDocumentProducts(documentId)

                val doc = documentRepository.getDocumentById(documentId)
                // Recover a dropped photo_path from the on-disk cache: a
                // complete-set sync can delete+recreate a line row (losing the
                // device-local column) while the file survives, so a saved photo
                // stays viewable in preview mode.
                val lines = documentRepository.getLinesByDocumentId(documentId).first().let { raw ->
                    withContext(ioDispatcher) {
                        raw.map { line ->
                            if (line.photoPath == null) {
                                linePhotoStore.findFor(line.id)?.let { line.copy(photoPath = it) } ?: line
                            } else line
                        }
                    }
                }

                // Load product images from local DB
                val productIds = lines.map { it.productId }
                val imagesMap = loadProductImages(productIds)

                val cfg = resolveTypeConfig(doc?.type)
                _uiState.update {
                    it.copy(
                        document = doc,
                        lines = lines,
                        productImages = imagesMap,
                        isLoading = false,
                        isProcessingAction = false,
                        isSaving = false,
                        errorMessage = null,
                        selectedLineId = null,
                        allowsOverPlan = cfg?.allowsOverPlanOrDefault() ?: false,
                        allowsExtraLines = cfg?.allowsExtraLinesOrDefault() ?: false,
                        requiresPlan = cfg?.requiresPlanOrDefault() ?: true,
                        isReceivingType = cfg?.isGuidedReceiving == true
                    )
                }

                // Reload images after sync completes (products may arrive after initial load)
                reloadImagesAfterSync(productIds)

                // A guided task this worker left open on the document: back
                // straight into guided mode.
                resumeOpenGuidedTask()

                // Resubscribe to the document_boxes flow. The DAO query sorts
                // parcels first (ORDER BY is_parcel DESC) so the UI can render
                // the list directly without a client-side sort pass.
                observeParkingFlags(documentId)

                boxesSubscriptionJob?.cancel()
                boxesSubscriptionJob = documentBoxDao.getBoxesByDocumentId(documentId)
                    .onEach { entities ->
                        val domain = entities.toDocumentBoxDomainList()
                        val newIds = domain.map { it.boxId }
                            .filter { it !in _uiState.value.boxNamesById }
                            .toSet()
                        val added = if (newIds.isEmpty()) emptyMap()
                        else newIds.mapNotNull { id ->
                            boxDao.getBoxById(id)?.name?.let { id to it }
                        }.toMap()
                        _uiState.update { state ->
                            state.copy(
                                documentBoxes = domain,
                                boxNamesById = if (added.isEmpty()) state.boxNamesById
                                else state.boxNamesById + added
                            )
                        }
                    }
                    .launchIn(viewModelScope)

            } catch (_: Exception) {
                _uiState.update { it.copy(errorMessage = ERROR_LOADING_DOCUMENT, isLoading = false) }
            }
        }
    }

    private suspend fun loadProductImages(productIds: List<String>): Map<String, ProductImage> {
        val images = productImageDao.getByProductIds(productIds)
        return images.associate { entity ->
            entity.productId to ProductImage(
                id = entity.id,
                productId = entity.productId,
                url = entity.url,
                base64 = entity.base64
            )
        }
    }

    private fun reloadImagesAfterSync(productIds: List<String>) {
        viewModelScope.launch {
            // Wait briefly for sync data to arrive and be applied
            kotlinx.coroutines.delay(2000)
            val imagesMap = loadProductImages(productIds)
            if (imagesMap.isNotEmpty()) {
                _uiState.update { it.copy(productImages = imagesMap) }
            }
        }
    }

    private fun subscribeToScans() {
        AppLog.d("DocumentDetailViewModel", "subscribeToScans")
        barcodeService.scannedBarcodes
            .onEach { scanned ->
                // In guided mode every scan belongs to the task: the server
                // resolves it and answers with the next step.
                val session = guidedSession
                if (session != null && session.uiState.value.task?.isFinished == false) {
                    session.onScan(scanned.rawValue)
                } else {
                    handleScannedBarcode(scanned)
                }
            }
            .launchIn(viewModelScope)
    }

    private suspend fun handleScannedBarcode(scanned: ScannedBarcode) {
        val doc = _uiState.value.document ?: return
        val docId = doc.id

        // Not in an in-process state → can't edit. Per the server-driven rule
        // the app never sees another worker's in-process doc, so this branch
        // means the doc is still in its stage start (LOADED / PACK) and needs
        // to be taken into work first.
        if (!_uiState.value.canEdit) {
            AppLog.w(
                "DocumentDetailViewModel",
                "scan-rejected: docId=$docId docState=${doc.state} isInProcess=${DocumentState.isInProcess(doc.state)}"
            )
            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.CANNOT_EDIT_DOCUMENT))
            return
        }

        // Block scans while the parcel-weight dialog is open — the worker must
        // finish entering the previous parcel's weight before starting the next
        // scan. This protects against a rapid-fire scanner double-read.
        if (_uiState.value.isAwaitingWeight) {
            AppLog.d("DocumentDetailViewModel", "scan suppressed: parcel weight dialog open")
            return
        }

        // Determine identifier to search for
        val identifier = scanned.productId ?: scanned.productCode ?: scanned.gs1Data?.getProductBarcode() ?: scanned.rawValue

        // Pack stage: try box catalog first, then fall back to product flow.
        // During PACKING the products list is read-only, so a product barcode
        // here only surfaces a "not in document" alert instead of incrementing
        // any line.
        if (_uiState.value.isPackStage) {
            if (handleBoxScanAttempt(identifier)) return
            // Box not found → try product lookup for user feedback only.
            val productLine = _uiState.value.lines.firstOrNull { it.productCode == identifier || it.productId == identifier }
            if (productLine != null) {
                _uiState.update { it.copy(selectedLineId = productLine.id, scanFocusSeq = it.scanFocusSeq + 1) }
                _uiEvents.emit(DocumentDetailUiEvent.ShowBarcodeAlert(BarcodeAlertType.PRODUCT_ALREADY_COMPLETED))
            } else {
                _uiEvents.emit(DocumentDetailUiEvent.ShowBarcodeAlert(BarcodeAlertType.BOX_NOT_FOUND))
            }
            return
        }

        // Per-line ERP scan codes come first. On an e-excise document the same
        // product repeats on every line, so a product lookup could not tell the
        // lines apart — only the stamp code can. A code shared by several lines
        // is a group package: all of them close at once.
        if (completeLinesByScanCode(docId, listOf(scanned.rawValue, identifier))) return

        // No line matched. On a document whose lines carry their own codes the
        // product catalogue is not an acceptable fallback — every line may share
        // one product, so a product hit would close an arbitrary stamp.
        if (documentRepository.hasLineBarcodes(docId)) {
            _uiEvents.emit(DocumentDetailUiEvent.ShowBarcodeAlert(BarcodeAlertType.PRODUCT_NOT_IN_DOCUMENT))
            return
        }

        if (_uiState.value.allowsExtraLines) {
            // The document type permits scanning products that aren't in the
            // pre-loaded line set — the client creates a new line on the fly.
            // Historically hardcoded to INVENTORY; now driven by the ERP-set
            // `allows_extra_lines` flag so receipts or counts can opt in.

            // Resolve product info
                // A batch label is not in the local catalogue: the server
                // resolves it to the product and the batch the unit goes to.
                var extraBatch: ScannedBatch? = null
                val productId = scanned.productId ?: run {
                    // Try to lookup product by barcode if not already resolved
                    try {
                        productRepository.getProductByBarcode(identifier)?.id
                    } catch (_: Exception) {
                        null
                    }
                } ?: resolveScannedProduct(scanned)?.let { hit ->
                    extraBatch = hit.batch
                    hit.productId
                }

                if (productId == null) {
                    _uiEvents.emit(DocumentDetailUiEvent.ShowBarcodeAlert(BarcodeAlertType.PRODUCT_NOT_FOUND))
                    return
                }

                // Check if product already exists in document lines
                val existingLine = _uiState.value.lines.find { it.productId == productId }

                if (existingLine != null) {
                    // Increment existing line quantity
                    val newQty = existingLine.actualQuantity + 1.0
                    applyLineQtyOptimistically(existingLine.id, newQty, selectLineId = true)

                    // Persist change — and revert the optimistic update if the DB
                    // rejects it. Without this the UI drifts silently above what
                    // the server ever sees.
                    val result = documentRepository.incrementLineQuantity(existingLine.id, 1.0, extraBatch?.id)
                    when (result) {
                        is Result.Success -> {
                            maybeAutoMarkCompleted(existingLine.id, newQty)
                            notifyDocumentLinesChanged()
                        }
                        is Result.Error -> {
                            applyLineQtyOptimistically(existingLine.id, existingLine.actualQuantity)
                            logLineEditFailure(existingLine.id, result, "inventory scan", newQty)
                            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_SAVING))
                        }
                        else -> Unit
                    }
                } else {
                    // Add new line for this product
                    val product = if (scanned.isKnownProduct && scanned.productId != null) {
                        // Use info from scanned barcode
                        null
                    } else {
                        // Lookup full product info
                        try {
                            productRepository.getProductByBarcode(identifier)
                        } catch (_: Exception) {
                            null
                        }
                    }

                    val newLine = DocumentLine(
                        id = java.util.UUID.randomUUID().toString(),
                        documentId = docId,
                        lineNumber = (_uiState.value.lines.maxOfOrNull { it.lineNumber } ?: 0) + 1,
                        productId = productId,
                        productCode = product?.code ?: scanned.productCode ?: identifier,
                        productName = product?.name ?: scanned.productName ?: scanned.productCode ?: identifier,
                        unit = product?.unit ?: "pcs",
                        plannedQuantity = 0.0,
                        actualQuantity = 1.0,
                        batchNumber = null,
                        batches = extraBatch?.let { listOf(LineBatch(it.id, 1.0)) },
                        expirationDate = null,
                        locationId = null,
                        locationPath = null,
                        notes = null,
                        isCompleted = false,
                        isDirty = true
                    )

                    _uiState.update { current ->
                        val updated = current.lines + newLine
                        val newTotalActual = updated.sumOf { it.actualQuantity }
                        val updatedDocument = current.document?.copy(totalActual = newTotalActual)
                        current.copy(document = updatedDocument, lines = updated, selectedLineId = newLine.id, scanFocusSeq = current.scanFocusSeq + 1)
                    }

                    try {
                        documentRepository.saveLine(newLine)
                        debugJournal.log(
                            eventType = DebugEventType.LINE_CREATE,
                            message = "new line from barcode scan",
                            documentId = docId,
                            payload = mapOf("line_id" to newLine.id, "qty" to newLine.actualQuantity, "barcode" to identifier)
                        )
                        notifyDocumentLinesChanged()
                    } catch (_: Exception) {
                        _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_SAVING))
                    }
                }
        } else {
                // Default: line must already exist in the document; search by
                // productId first, then by productCode.
                var line: DocumentLine? = null
                // Set when the code was a batch label: the unit is credited to
                // that batch too, so the ERP learns the batch was scanned.
                var scannedBatch: ScannedBatch? = null
                if (scanned.productId != null) {
                    try {
                        line = documentRepository.getLineByProductId(docId, scanned.productId)
                    } catch (_: Exception) {
                    }
                }

                if (line == null) {
                    try {
                        line = documentRepository.getLineByProductCode(docId, identifier)
                    } catch (_: Exception) {
                    }
                }

                // The scan never resolved to a catalogue product AND no line
                // matched the raw code. Most often the product's barcode rows
                // simply haven't synced yet (incomplete/late product sync — the
                // classic "restart fixes scanning" symptom). Resolve the barcode
                // on demand and retry before deciding the item isn't here.
                if (line == null && scanned.productId == null) {
                    val hit = resolveScannedProduct(scanned)
                    if (hit == null) {
                        // Barcode is genuinely unknown to the ERP — a catalogue
                        // gap, not a "wrong document" situation. Say so instead
                        // of the misleading "not in this document".
                        _uiEvents.emit(DocumentDetailUiEvent.ShowBarcodeAlert(BarcodeAlertType.PRODUCT_NOT_FOUND))
                        return
                    }
                    scannedBatch = hit.batch
                    try {
                        line = documentRepository.getLineByProductId(docId, hit.productId)
                    } catch (_: Exception) {
                    }
                }

                AppLog.d("DocumentDetailViewModel", "handleScannedBarcode: line=$line")

                if (line != null) {
                    val allowOver = _uiState.value.allowsOverPlan
                    // Block further scans once a line has reached its plan — unless the
                    // document type legitimately allows over-plan (e.g. INCOMING_RECEIPT
                    // over-delivery), in which case +1 keeps accumulating.
                    if (!allowOver && line.plannedQuantity > 0 && line.actualQuantity >= line.plannedQuantity) {
                        _uiState.update { current -> current.copy(selectedLineId = line.id, scanFocusSeq = current.scanFocusSeq + 1) }
                        _uiEvents.emit(DocumentDetailUiEvent.ShowBarcodeAlert(BarcodeAlertType.PRODUCT_ALREADY_COMPLETED))
                        return
                    }

                    // Cap at planned quantity (when applicable); over-plan docs are uncapped.
                    val newQty = if (line.plannedQuantity > 0 && !allowOver) {
                        (line.actualQuantity + 1.0).coerceAtMost(line.plannedQuantity)
                    } else {
                        line.actualQuantity + 1.0
                    }

                    // Update UI immediately (optimistic).
                    applyLineQtyOptimistically(line.id, newQty, selectLineId = true)

                    // Persist change — revert the optimistic update if the DB
                    // rejects it (stale line id after resync, or real IO error).
                    val delta = newQty - line.actualQuantity
                    val result = documentRepository.incrementLineQuantity(line.id, delta, scannedBatch?.id)
                    when (result) {
                        is Result.Success -> {
                            debugJournal.log(
                                eventType = DebugEventType.LINE_EDIT,
                                message = if (scannedBatch != null) "line increment from batch label scan" else "line increment from barcode scan",
                                documentId = docId,
                                payload = buildMap {
                                    put("line_id", line.id)
                                    put("delta", delta)
                                    put("new_qty", newQty)
                                    put("barcode", identifier)
                                    scannedBatch?.let { put("batch_id", it.id) }
                                }
                            )
                            maybeAutoMarkCompleted(line.id, newQty)
                            notifyDocumentLinesChanged()
                        }
                        is Result.Error -> {
                            applyLineQtyOptimistically(line.id, line.actualQuantity)
                            logLineEditFailure(line.id, result, "barcode scan", newQty, extra = mapOf("barcode" to identifier))
                            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_SAVING))
                        }
                        else -> Unit
                    }
                } else {
                    AppLog.d("DocumentDetailViewModel", "handleScannedBarcode: line not found")
                    _uiEvents.emit(DocumentDetailUiEvent.ShowBarcodeAlert(BarcodeAlertType.PRODUCT_NOT_IN_DOCUMENT))
                }
        }
    }

    /**
     * Resolve a scanned barcode that missed the local product catalogue. Tries
     * the local cache once more (a concurrent sync may have filled it), then
     * asks the server via an on-demand PRODUCT_LOOKUP. Returns the local
     * product row — plus the batch when the code was a batch label — or null
     * if the barcode is unknown to the ERP. The barcode key mirrors BarcodeService.enrichWithProductInfo
     * (GS1 product code when present, otherwise the raw scan).
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun resolveScannedProduct(scanned: ScannedBarcode): ProductLookupHit? {
        val searchBarcode = scanned.gs1Data?.getProductBarcode() ?: scanned.rawValue
        if (searchBarcode.isBlank()) return null

        // A product sync may have landed since the scan was first enriched.
        runCatching { productRepository.getProductByBarcode(searchBarcode) }
            .getOrNull()?.let { return ProductLookupHit(it.id) }

        // Ask the server. A batch label resolves to its product plus the
        // batch; it is not a product barcode, so the cache is not re-read.
        return syncOrchestrator.lookupProduct(searchBarcode)
    }

    fun updateLineQuantity(lineId: String, newQuantity: Double) {
        if (!_uiState.value.canEdit) {
            viewModelScope.launch {
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.CANNOT_EDIT_DOCUMENT))
            }
            return
        }
        // Scan-only devices count by scanning; the only manual change is a reset.
        if (_uiState.value.scanOnly && newQuantity != 0.0) return

        // Snapshot the prior value so we can roll back the optimistic UI
        // update if the persist step fails. Without this, a failed save
        // leaves the UI showing a higher "Fact" total than the DB/server.
        val priorQty = _uiState.value.lines.find { it.id == lineId }?.actualQuantity

        viewModelScope.launch {
            _uiState.update { current ->
                val updated = current.lines.map { if (it.id == lineId) it.copy(actualQuantity = newQuantity) else it }
                val newTotalActual = updated.sumOf { it.actualQuantity }
                val updatedDocument = current.document?.copy(totalActual = newTotalActual)
                // Clear selection when manually editing quantity
                current.copy(document = updatedDocument, lines = updated, isSaving = true, selectedLineId = null)
            }

            val result = documentRepository.updateLine(lineId, newQuantity, null)
            when (result) {
                is Result.Success -> {
                    debugJournal.log(
                        eventType = DebugEventType.LINE_EDIT,
                        message = "manual quantity edit",
                        documentId = currentDocumentId,
                        payload = mapOf("line_id" to lineId, "new_qty" to newQuantity)
                    )
                    _uiState.update { it.copy(isSaving = false) }
                    maybeAutoMarkCompleted(lineId, newQuantity)
                    notifyDocumentLinesChanged()
                }
                is Result.Error -> {
                    if (priorQty != null) {
                        applyLineQtyOptimistically(lineId, priorQty)
                    }
                    _uiState.update { it.copy(isSaving = false) }
                    logLineEditFailure(lineId, result, "manual edit", newQuantity)
                    _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_SAVING))
                }
                else -> _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun updateLineNote(lineId: String, text: String) {
        if (!_uiState.value.canEditLines) {
            viewModelScope.launch {
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.CANNOT_EDIT_DOCUMENT))
            }
            return
        }

        val priorNote = _uiState.value.lines.find { it.id == lineId }?.notes
        if (priorNote == text) return

        viewModelScope.launch {
            _uiState.update { current ->
                val updated = current.lines.map { if (it.id == lineId) it.copy(notes = text) else it }
                current.copy(lines = updated, isSaving = true)
            }

            when (val result = documentRepository.updateLineNote(lineId, text)) {
                is Result.Success -> {
                    debugJournal.log(
                        eventType = DebugEventType.LINE_EDIT,
                        message = "line note edit",
                        documentId = currentDocumentId,
                        payload = mapOf("line_id" to lineId)
                    )
                    _uiState.update { it.copy(isSaving = false) }
                    notifyDocumentLinesChanged()
                }
                is Result.Error -> {
                    _uiState.update { current ->
                        val reverted = current.lines.map { if (it.id == lineId) it.copy(notes = priorNote) else it }
                        current.copy(lines = reverted, isSaving = false)
                    }
                    logLineEditFailure(lineId, result, "note edit")
                    _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_SAVING))
                }
                else -> _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    /** Camera bind/capture failed in the overlay — surface a toast. */
    fun notifyPhotoCaptureFailed() {
        viewModelScope.launch {
            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_PHOTO_CAPTURE))
        }
    }

    /**
     * Persist a freshly captured line photo: compress the JPEG, cache it under
     * filesDir, mark the line pending upload, then attempt an immediate upload
     * (it falls back to the reconnect drain when offline).
     */
    fun onPhotoCaptured(lineId: String, jpeg: ByteArray, rotationDegrees: Int) {
        if (!_uiState.value.canEditLines) return

        viewModelScope.launch {
            val captured = withContext(ioDispatcher) {
                val compressed = imageCompressor.compress(jpeg, rotationDegrees)
                    ?: return@withContext null
                linePhotoStore.write(lineId, compressed) to compressed.size
            }
            if (captured == null) {
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_PHOTO_CAPTURE))
                return@launch
            }
            val (path, byteCount) = captured

            val result = documentRepository.updateLinePhoto(lineId, path)
            if (result is Result.Error) {
                withContext(ioDispatcher) { linePhotoStore.delete(path) }
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_PHOTO_CAPTURE))
                return@launch
            }

            // Drop any earlier capture for this line (incl. orphans left when a
            // sync had nulled photo_path) so exactly the new file remains.
            withContext(ioDispatcher) { linePhotoStore.deleteOthers(lineId, path) }

            // Optimistic: show the new thumbnail + pending state immediately.
            _uiState.update { current ->
                val updated = current.lines.map {
                    if (it.id == lineId) it.copy(photoPath = path, photoPending = true) else it
                }
                current.copy(lines = updated)
            }

            debugJournal.log(
                eventType = DebugEventType.LINE_EDIT,
                message = "line photo captured",
                documentId = currentDocumentId,
                payload = mapOf("line_id" to lineId, "bytes" to byteCount)
            )

            // Best-effort upload now; on failure it stays pending for reconnect.
            if (syncOrchestrator.uploadLinePhoto(lineId)) {
                _uiState.update { current ->
                    val updated = current.lines.map {
                        if (it.id == lineId) it.copy(hasPhoto = true, photoPending = false) else it
                    }
                    current.copy(lines = updated)
                }
            }
        }
    }

    /**
     * Flip `is_completed` to true when the actual quantity meets or exceeds plan.
     * For docs where `allows_over_plan` is off, the input caps elsewhere prevent
     * `actual > plan` anyway, so `>=` collapses to exact-match there. For docs
     * that allow over-delivery, the line auto-marks the moment the plan is
     * reached and additional scans keep accumulating without toggling the mark
     * back. We never auto-unset; clearing requires an explicit swipe-left.
     * Planned=0 lines (e.g. inventory) auto-mark on any positive quantity.
     */
    /**
     * Resolve the scan against the document's per-line barcodes and close every
     * line that carries it. Returns false when no line matches any candidate
     * code, leaving the caller to fall back to the product-catalogue path.
     *
     * Unlike a product scan this does not increment: a line stands for one
     * stamped unit, so it jumps straight to its planned quantity and is marked
     * done. Re-scanning an already-closed code is therefore idempotent.
     */
    private suspend fun completeLinesByScanCode(docId: String, codes: List<String>): Boolean {
        val match = codes
            .filter { it.isNotBlank() }
            .distinct()
            .firstNotNullOfOrNull { code ->
                val lines = try {
                    documentRepository.getLinesByBarcode(docId, code)
                } catch (_: Exception) {
                    emptyList()
                }
                if (lines.isEmpty()) null else code to lines
            } ?: return false

        val (code, lines) = match
        val pending = lines.filter { !it.isCompleted }
        if (pending.isEmpty()) {
            _uiState.update { it.copy(selectedLineId = lines.first().id, scanFocusSeq = it.scanFocusSeq + 1) }
            _uiEvents.emit(DocumentDetailUiEvent.ShowBarcodeAlert(BarcodeAlertType.PRODUCT_ALREADY_COMPLETED))
            return true
        }

        var failed = 0
        for (line in pending) {
            val qty = if (line.plannedQuantity > 0) line.plannedQuantity else 1.0
            applyLineQtyOptimistically(line.id, qty)
            when (val result = documentRepository.updateLine(line.id, qty, null)) {
                is Result.Error -> {
                    failed++
                    applyLineQtyOptimistically(line.id, line.actualQuantity)
                    logLineEditFailure(line.id, result, "line barcode scan", qty, extra = mapOf("barcode" to code))
                }
                else -> setLineCompleted(line.id, true)
            }
        }

        _uiState.update { it.copy(selectedLineId = pending.first().id, scanFocusSeq = it.scanFocusSeq + 1) }
        debugJournal.log(
            eventType = DebugEventType.LINE_EDIT,
            message = "closed ${pending.size - failed} line(s) from line-barcode scan",
            documentId = docId,
            payload = mapOf("barcode" to code, "matched" to lines.size, "failed" to failed)
        )
        if (failed > 0) {
            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_SAVING))
        }
        notifyDocumentLinesChanged()
        return true
    }

    private fun maybeAutoMarkCompleted(lineId: String, newQuantity: Double) {
        val line = _uiState.value.lines.find { it.id == lineId } ?: return
        if (line.isCompleted) return
        if (newQuantity <= 0.0) return
        if (line.plannedQuantity > 0 && newQuantity < line.plannedQuantity) return
        setLineCompleted(lineId, true)
    }

    /**
     * Toggle `is_completed` for a single line. Called by the swipe gesture and
     * by the auto-mark path. Updates the in-memory state optimistically; on a
     * DB write failure the UI is reverted so it doesn't diverge from storage.
     *
     * Refuses to mark an over-collected line as done — the user must correct
     * the quantity first. Unmarking (isCompleted=false) is always allowed.
     */
    fun setLineCompleted(lineId: String, isCompleted: Boolean) {
        val line = _uiState.value.lines.find { it.id == lineId } ?: return
        val prior = line.isCompleted
        if (prior == isCompleted) return

        if (isCompleted
            && !_uiState.value.allowsOverPlan
            && line.plannedQuantity > 0
            && line.actualQuantity > line.plannedQuantity
        ) {
            viewModelScope.launch {
                _uiEvents.emit(DocumentDetailUiEvent.ShowBarcodeAlert(BarcodeAlertType.LINE_OVERCOLLECTED))
            }
            return
        }

        _uiState.update { current ->
            val updated = current.lines.map {
                if (it.id == lineId) it.copy(isCompleted = isCompleted) else it
            }
            current.copy(lines = updated)
        }

        viewModelScope.launch {
            when (val result = documentRepository.updateLineCompleted(lineId, isCompleted)) {
                is Result.Error -> {
                    _uiState.update { current ->
                        val reverted = current.lines.map {
                            if (it.id == lineId) it.copy(isCompleted = prior) else it
                        }
                        current.copy(lines = reverted)
                    }
                    AppLog.w(
                        "DocumentDetailViewModel",
                        "setLineCompleted failed: line=$lineId target=$isCompleted reason=${result.message}"
                    )
                    _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_SAVING))
                }
                is Result.Success -> notifyDocumentLinesChanged()
                else -> Unit
            }
        }
    }

    /**
     * Toggle the "show only unchecked lines" filter. Turning the filter on
     * with no unchecked lines left is a no-op that surfaces a toast — the
     * worker would otherwise see an empty list with no explanation. Turning
     * it off is always allowed.
     */
    fun toggleUncheckedFilter() {
        val state = _uiState.value
        if (!state.showOnlyUnchecked && state.uncheckedCount == 0) {
            viewModelScope.launch {
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.NO_UNCHECKED_LINES))
            }
            return
        }
        _uiState.update { it.copy(showOnlyUnchecked = !it.showOnlyUnchecked) }
    }

    /** Set the in-document search text. Blank shows every line again. */
    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    /** Clear the unchecked-lines warning after the blocking dialog is dismissed. */
    fun dismissUncheckedWarning() {
        _uiState.update { it.copy(firstUncheckedLineId = null, uncheckedLineCount = 0) }
    }

    /**
     * Apply a line quantity change to the in-memory UI state, recomputing the
     * document's `totalActual` from the resulting line set. Used both for the
     * initial optimistic update and for the revert on save failure.
     */
    private fun applyLineQtyOptimistically(
        lineId: String,
        newQty: Double,
        selectLineId: Boolean = false
    ) {
        _uiState.update { current ->
            val updated = current.lines.map {
                if (it.id == lineId) it.copy(actualQuantity = newQty) else it
            }
            val newTotalActual = updated.sumOf { it.actualQuantity }
            val updatedDocument = current.document?.copy(totalActual = newTotalActual)
            current.copy(
                document = updatedDocument,
                lines = updated,
                selectedLineId = if (selectLineId) lineId else current.selectedLineId,
                scanFocusSeq = if (selectLineId) current.scanFocusSeq + 1 else current.scanFocusSeq
            )
        }
    }

    private suspend fun logLineEditFailure(
        lineId: String,
        error: Result.Error,
        source: String,
        attemptedQty: Double? = null,
        extra: Map<String, Any?> = emptyMap()
    ) {
        val payload = buildMap<String, Any?> {
            put("line_id", lineId)
            attemptedQty?.let { put("attempted_qty", it) }
            put("source", source)
            put("reason", error.message ?: error.exception.message ?: "unknown")
            putAll(extra)
        }
        debugJournal.log(
            eventType = DebugEventType.LINE_EDIT_FAILED,
            message = "line edit not persisted; UI reverted",
            documentId = currentDocumentId,
            severity = DebugJournal.SEVERITY_ERROR,
            payload = payload
        )
        AppLog.w(
            "DocumentDetailViewModel",
            "line edit failed: line=$lineId qty=$attemptedQty source=$source reason=${error.message ?: error.exception.message}"
        )
    }

    // --- Guided mode (collect_mode: "guided") ---
    //
    // A guided document is worked in place: the task's step panel replaces the
    // document's own bottom bar, scans go to the task, and the line list
    // follows the server's line_updates. No lock is claimed here —
    // `POST /device/tasks {document_id}` takes the Collect lock on the server
    // with the same semantics, and the device must not hold a classic claim on
    // top of it (D3).

    private var guidedSession: GuidedTaskSession? = null
    private var guidedJobs: List<Job> = emptyList()

    private val _guidedState = MutableStateFlow<TaskUiState?>(null)
    /** The running guided task's screen state; null when not in guided mode. */
    val guidedState: StateFlow<TaskUiState?> = _guidedState.asStateFlow()

    /** "Start / continue" on a guided document: the step panel takes over. */
    fun startGuidedTask() {
        val document = _uiState.value.document ?: return
        openGuidedSession(documentId = document.externalId?.takeIf { it.isNotBlank() } ?: document.id)
    }

    /**
     * Re-attaches a task this worker left open on the document (back, app
     * restart): the document opens straight in guided mode, no extra tap.
     */
    private fun resumeOpenGuidedTask() {
        val document = _uiState.value.document ?: return
        if (!document.isGuidedCollect || guidedSession != null) return
        val externalId = document.externalId?.takeIf { it.isNotBlank() } ?: document.id
        val open = guidedTaskRepository.openTasks.value.firstOrNull { it.documentId == externalId } ?: return
        openGuidedSession(taskId = open.id, documentId = externalId)
    }

    private fun openGuidedSession(taskId: String? = null, documentId: String) {
        if (guidedSession != null) return
        val session = GuidedTaskSession(
            scope = viewModelScope,
            guidedTaskRepository = guidedTaskRepository,
            documentRepository = documentRepository,
            syncOrchestrator = syncOrchestrator,
            debugJournal = debugJournal,
            isOnline = networkMonitor.isOnline,
            hostDocumentId = documentId,
        )
        guidedSession = session
        guidedJobs = listOf(
            session.uiState.onEach { state ->
                _guidedState.value = state
                focusGuidedLine(state.step?.line)
            }.launchIn(viewModelScope),
            session.events.onEach { handleGuidedEvent(it) }.launchIn(viewModelScope),
            session.linesChanged.onEach { reloadLinesFromCache() }.launchIn(viewModelScope),
        )
        if (taskId != null) session.open(taskId = taskId) else session.open(documentId = documentId)
    }

    private suspend fun handleGuidedEvent(event: TaskUiEvent) {
        when (event) {
            is TaskUiEvent.ShowToast -> _uiEvents.emit(DocumentDetailUiEvent.GuidedToast(event.messageType, event.serverText))
            is TaskUiEvent.VibrateError -> _uiEvents.emit(DocumentDetailUiEvent.GuidedVibrate)
            // The task closed (done, cancelled/paused, or refused to open).
            is TaskUiEvent.NavigateToDocuments, is TaskUiEvent.NavigateHome -> {
                val done = _guidedState.value?.task?.state == TaskState.DONE
                val leave = done || leaveAfterGuidedPause
                leaveAfterGuidedPause = false
                // Closing the session cancels its collectors — this handler runs
                // in one of them — so the rest goes on its own coroutine, or the
                // navigation below would be cancelled half way.
                viewModelScope.launch {
                    closeGuidedSession()
                    if (leave) {
                        // Done: the stage is complete on the server — back to the
                        // list, as after a classic complete. Or the worker left
                        // via Back and confirmed the pause.
                        _uiEvents.emit(DocumentDetailUiEvent.NavigateBack)
                    } else {
                        // Paused: the classic bar reads the refreshed state.
                        runCatching { syncOrchestrator.requestDeltaSyncIfStale(0) }
                        reloadLinesFromCache()
                    }
                }
            }
        }
    }

    private fun closeGuidedSession() {
        guidedJobs.forEach { it.cancel() }
        guidedJobs = emptyList()
        guidedSession = null
        _guidedState.value = null
    }

    /** The document line a step points at: by line_key, else by line_number. */
    private fun documentLineFor(line: TaskStepLine): DocumentLine? {
        val lines = _uiState.value.lines
        return line.lineKey?.let { key -> lines.firstOrNull { it.lineKey == key } }
            ?: lines.firstOrNull { it.lineNumber == line.lineNumber }
    }

    /** Unit of the current step's document line, for the panel's target line. */
    fun guidedTargetUnit(): String? =
        _guidedState.value?.step?.line?.let { documentLineFor(it) }?.unit

    /** Marks and scrolls to the line the current step is about. */
    private fun focusGuidedLine(line: TaskStepLine?) {
        line ?: return
        val target = documentLineFor(line) ?: return
        if (_uiState.value.selectedLineId != target.id) {
            _uiState.update { it.copy(selectedLineId = target.id) }
        }
    }

    /**
     * Re-reads the document and its lines from Room after the task wrote
     * line_updates (or the stage moved), keeping device-local photo paths.
     */
    private fun reloadLinesFromCache() {
        val documentId = currentDocumentId ?: return
        viewModelScope.launch {
            val doc = runCatching { documentRepository.getDocumentById(documentId) }.getOrNull()
            val fresh = runCatching { documentRepository.getLinesByDocumentId(documentId).first() }.getOrNull() ?: return@launch
            _uiState.update { state ->
                val photos = state.lines.associate { it.id to it.photoPath }
                state.copy(
                    document = doc ?: state.document,
                    lines = fresh.map { l -> if (l.photoPath == null) l.copy(photoPath = photos[l.id]) else l },
                )
            }
            focusGuidedLine(_guidedState.value?.step?.line)
        }
    }

    /** Set when the worker leaves via back: pause, then go back to the list. */
    private var leaveAfterGuidedPause = false

    /** The line the current step is about — the only one that swipes / takes +/−. */
    fun isGuidedFocusLine(lineId: String): Boolean =
        _guidedState.value?.step?.line != null && _uiState.value.selectedLineId == lineId

    /**
     * Swipe right on the step's line is the step's main action ("line
     * complete", "no more batches") — the same gesture that completes a line
     * on the classic screen. A left swipe means nothing here.
     */
    fun guidedSwipe(lineId: String, completed: Boolean) {
        if (!completed || !isGuidedFocusLine(lineId)) return
        val primary = _guidedState.value?.primaryAction ?: return
        guidedSession?.onAction(primary.code)
    }

    /**
     * +/− and a typed quantity: the line's new count. On a step that takes any
     * line the server takes this one first (the current one keeps its count);
     * otherwise only the step's own line counts.
     */
    fun guidedSetQuantity(lineId: String, quantity: Double) {
        val session = guidedSession ?: return
        if (_guidedState.value?.step?.adjustable == true) {
            val line = _uiState.value.lines.firstOrNull { it.id == lineId } ?: return
            session.setQuantity(quantity.toLong(), lineKey = line.lineKey, lineNumber = line.lineNumber.takeIf { line.lineKey == null })
            return
        }
        if (!isGuidedFocusLine(lineId)) return
        session.setQuantity(quantity.toLong())
    }

    /** +/− and typed quantity are live on this line in guided mode. */
    fun isGuidedQuantityEditable(lineId: String): Boolean {
        val g = _guidedState.value ?: return false
        if (g.isFinished || !g.canAct) return false
        val line = _uiState.value.lines.firstOrNull { it.id == lineId } ?: return false
        if (line.isCompleted) return false
        return g.step?.adjustable == true || (g.step?.line?.adjustable == true && isGuidedFocusLine(lineId))
    }

    /** Back in guided mode: pause the work (server `cancel`) and leave. */
    fun guidedPauseAndLeave() {
        val session = guidedSession
        if (session == null || session.uiState.value.task?.isFinished != false) {
            viewModelScope.launch { _uiEvents.emit(DocumentDetailUiEvent.NavigateBack) }
            return
        }
        leaveAfterGuidedPause = true
        session.onAction(GuidedTaskSession.ACTION_CANCEL)
    }

    // Step panel inputs, forwarded to the session.
    fun guidedAction(code: String) { guidedSession?.onAction(code) }
    fun guidedConfirmQuantity(value: String) {
        val session = guidedSession ?: return
        session.onQtyInputChange(value)
        session.confirmQuantity()
    }
    fun guidedManualCell(value: String) { guidedSession?.submitManualCell(value) }
    fun guidedPickBatch(value: String) { guidedSession?.pickBatch(value) }
    fun guidedRetry() { guidedSession?.retryPending() }
    fun guidedDismissMessage() { guidedSession?.dismissMessage() }
    suspend fun guidedHeartbeat() { guidedSession?.heartbeat() }

    override fun onCleared() {
        // Leaving the screen keeps the task open on the server (only `cancel`
        // closes it); it reappears when the document is opened again.
        guidedSession?.leave()
        super.onCleared()
    }

    fun takeIntoWork() {
        // Guard against re-entry from rapid double-clicks: if a lock request
        // is already in flight, ignore this invocation.
        if (_uiState.value.isProcessingAction) return

        val documentId = currentDocumentId ?: return
        val currentState = _uiState.value.document?.state ?: return

        val stage = DocumentState.stageOf(currentState)
        if (stage == null || (!DocumentState.isStageStart(currentState) && !DocumentState.isInProcess(currentState))) {
            viewModelScope.launch {
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.DOCUMENT_ALREADY_TAKEN))
            }
            return
        }

        _uiState.update { it.copy(isProcessingAction = true) }

        viewModelScope.launch {
            try {
                val lockResult = syncOrchestrator.lockForStage(documentId, stage)

                when (lockResult) {
                    is Result.Success -> {
                        // Server is the source of truth: `success=true` means
                        // the lock is ours (or idempotent re-lock we already
                        // held). No local "is this mine?" logic. On success
                        // the repository has already advanced the local state
                        // to stage.InProcess, so a plain reload is enough.
                        val data = lockResult.data
                        val updatedDoc = documentRepository.getDocumentById(documentId)
                        AppLog.i(
                            "DocumentDetailViewModel",
                            "lock-result: docId=$documentId success=${data.success} lockedBy=${data.lockedBy} reloadedState=${updatedDoc?.state}"
                        )
                        _uiState.update {
                            it.copy(
                                document = updatedDoc,
                                isProcessingAction = false,
                                hasStageLock = data.success,
                                lockRefused = !data.success
                            )
                        }

                        if (data.success) {
                            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.DOCUMENT_TAKEN_INTO_WORK))
                        } else {
                            // Server rejected the lock — most commonly because
                            // another worker holds it (ForceReleaseLock / race)
                            // or the doc state has advanced since our last sync.
                            val toast = if (isTakenByOtherError(data.error)) {
                                ToastMessage.DOCUMENT_TAKEN_BY_OTHER
                            } else {
                                ToastMessage.ERROR_TAKE_INTO_WORK
                            }
                            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(toast))
                        }
                    }
                    is Result.Error -> {
                        _uiState.update { it.copy(isProcessingAction = false) }
                        val errorMsg = lockResult.message ?: ""
                        if (errorMsg.contains("locked", ignoreCase = true) || errorMsg.contains("taken", ignoreCase = true)) {
                            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.DOCUMENT_TAKEN_BY_OTHER))
                        } else {
                            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_TAKE_INTO_WORK))
                        }
                    }
                    else -> _uiState.update { it.copy(isProcessingAction = false) }
                }
            } catch (e: Exception) {
                AppLog.e("DocumentDetailViewModel", "takeIntoWork failed", e)
                _uiState.update { it.copy(isProcessingAction = false) }
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_TAKE_INTO_WORK))
            }
        }
    }

    /**
     * Complete the current stage via server. Server transitions the document state.
     */
    fun completeDocument() {
        val documentId = currentDocumentId ?: return
        val currentState = _uiState.value.document?.state ?: return
        val stage = DocumentState.stageOf(currentState) ?: return

        if (!DocumentState.isInProcess(currentState)) return

        // Collector must acknowledge every line before finishing. Other stages
        // (PACKING, DELIVERING, etc.) have their own completion rules and are
        // not affected by is_completed.
        if (currentState == DocumentState.COLLECTING) {
            val lines = _uiState.value.lines
            val unchecked = lines.filter { !it.isCompleted }
            if (unchecked.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        firstUncheckedLineId = unchecked.first().id,
                        uncheckedLineCount = unchecked.size
                    )
                }
                return
            }
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isProcessingAction = true) }

            try {
                when (val result = syncOrchestrator.completeStage(documentId, stage)) {
                    is Result.Success -> {
                        _uiState.update { it.copy(isProcessingAction = false, hasStageLock = false) }
                        // A requires_review document that finished Collect with a
                        // planned/actual mismatch is parked in REVIEW, not completed.
                        val toast = if (result.data.state.equals("REVIEW", ignoreCase = true)) {
                            ToastMessage.DOCUMENT_SENT_FOR_REVIEW
                        } else {
                            ToastMessage.DOCUMENT_COMPLETED
                        }
                        _uiEvents.emit(DocumentDetailUiEvent.ShowToast(toast))
                        _uiEvents.emit(DocumentDetailUiEvent.NavigateBack)
                    }
                    is Result.Error -> {
                        val msg = result.message ?: result.exception.message
                        val lostLock = msg != null && (
                            msg.contains("FORBIDDEN", ignoreCase = true) ||
                                msg.contains("must be locked", ignoreCase = true)
                            )
                        _uiState.update {
                            it.copy(
                                isProcessingAction = false,
                                hasStageLock = if (lostLock) false else it.hasStageLock
                            )
                        }
                        if (result.exception is DocumentMissingOnServerException) {
                            // Server purged the document (e.g. ERP issued GONE while we
                            // were offline). Orchestrator already wiped local copy and
                            // pending ops; navigate the user back so they don't keep
                            // re-pressing complete on a phantom doc.
                            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.DOCUMENT_GONE_ON_SERVER))
                            _uiEvents.emit(DocumentDetailUiEvent.NavigateBack)
                        } else {
                            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_COMPLETE_DOCUMENT))
                        }
                    }
                    else -> _uiState.update { it.copy(isProcessingAction = false) }
                }
            } catch (e: Exception) {
                AppLog.e("DocumentDetailViewModel", "completeDocument failed", e)
                _uiState.update { it.copy(isProcessingAction = false) }
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.ERROR_COMPLETE_DOCUMENT))
            }
        }
    }

    /** Alias for completeDocument — used by save/complete button. */
    fun saveAndComplete() = completeDocument()

    /**
     * Pause work on the document: release the session lock while the server
     * keeps the document at the current in-process state (COLLECTING /
     * PACKING). The document stays in the worker's queue and the time spent
     * paused is excluded from the worker's effective work duration. Resume is
     * an ordinary stage lock on the same document. Emits a toast and
     * navigates back on success.
     */
    fun pauseDocument() {
        if (_uiState.value.isProcessingAction) return

        val documentId = currentDocumentId ?: return
        val currentState = _uiState.value.document?.state ?: return
        val stage = DocumentState.stageOf(currentState) ?: return
        if (!DocumentState.isInProcess(currentState)) return

        _uiState.update { it.copy(isProcessingAction = true) }

        viewModelScope.launch {
            try {
                when (syncOrchestrator.pauseStage(documentId, stage)) {
                    is Result.Success -> {
                        _uiState.update { it.copy(isProcessingAction = false, hasStageLock = false) }
                        _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.DOCUMENT_PAUSED))
                        _uiEvents.emit(DocumentDetailUiEvent.NavigateBack)
                    }
                    is Result.Error -> {
                        _uiState.update { it.copy(isProcessingAction = false) }
                        _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.CANNOT_RELEASE_DOCUMENT))
                    }
                    else -> _uiState.update { it.copy(isProcessingAction = false) }
                }
            } catch (e: Exception) {
                AppLog.e("DocumentDetailViewModel", "pauseDocument failed", e)
                _uiState.update { it.copy(isProcessingAction = false) }
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.CANNOT_RELEASE_DOCUMENT))
            }
        }
    }

    // --- Carrier label printing (packing stage, by button) ---

    // The print waiting for a printer pick (0 = every seat, n = seat n).
    private var printAfterPick: Int? = null

    /**
     * Prints the waybill marking: [seat] (1-based, the box's carrier seat) or
     * every seat when null. Offered only when the server says so
     * (Document.canPrintLabel); online-only, nothing is queued.
     */
    fun printLabel(seat: Int?) {
        val doc = _uiState.value.document ?: return
        if (_uiState.value.labelPrintInFlight != null) return
        val key = seat ?: 0
        _uiState.update { it.copy(labelPrintInFlight = key) }
        viewModelScope.launch {
            val result = labelPrintRepository.printLabel(doc.externalId ?: doc.id, seat?.let { listOf(it) })
            _uiState.update { it.copy(labelPrintInFlight = null) }
            result.fold(
                onSuccess = { out ->
                    val seats = if (seat == null) "1–${out.seatCount}" else seat.toString()
                    _uiEvents.emit(DocumentDetailUiEvent.ShowText(R.string.label_printed_fmt, listOf(seats, out.printer.name)))
                },
                onFailure = { e ->
                    when (e) {
                        is PrinterNotSelectedException -> {
                            printAfterPick = key
                            _uiState.update { it.copy(printerPickerOpen = true) }
                        }
                        is PrinterUnreachableException ->
                            _uiEvents.emit(DocumentDetailUiEvent.ShowText(R.string.label_printer_unreachable_fmt, listOf(e.printer.name, e.printer.address)))
                        is LabelPrintRefusedException ->
                            _uiEvents.emit(DocumentDetailUiEvent.ShowText(e.reason.messageRes()))
                        else ->
                            _uiEvents.emit(DocumentDetailUiEvent.ShowText(R.string.label_print_failed_fmt, listOf(e.message.orEmpty())))
                    }
                },
            )
        }
    }

    /** The picker closed: with a printer picked, the waiting print goes out. */
    fun onPrinterPickerClosed(picked: Boolean) {
        _uiState.update { it.copy(printerPickerOpen = false) }
        val pending = printAfterPick
        printAfterPick = null
        if (picked && pending != null) printLabel(pending.takeIf { it > 0 })
    }

    // --- Parking (PACK ⇄ PARKED, between Collect and Pack) ---

    /**
     * The screen reads the document once on open, but the park / resume
     * actions are server-decided and can land a moment later (the list refresh
     * that follows a pause writes can_park after the worker already tapped the
     * document). Follow just those server-owned fields from the cache; the
     * rest of the header stays the snapshot the edit session works on.
     */
    private fun observeParkingFlags(documentId: String) {
        parkingFlagsJob?.cancel()
        parkingFlagsJob = documentRepository.observeDocument(documentId)
            .onEach { fresh ->
                val refused = _uiState.value.lockRefused
                if (fresh == null) {
                    // The refresh after a refused lock dropped the document:
                    // it is no longer this worker's to take.
                    if (refused) _uiEvents.emit(DocumentDetailUiEvent.NavigateBack)
                    return@onEach
                }
                if (refused) {
                    val current = _uiState.value.document
                    if (current != null && current.id == fresh.id &&
                        (current.state != fresh.state || current.version != fresh.version)
                    ) {
                        // The server sent a new state: show it, and let the
                        // worker try again only on that basis.
                        _uiState.update { it.copy(document = fresh, lockRefused = false) }
                        reloadLinesFromCache()
                        return@onEach
                    }
                }
                _uiState.update { state ->
                    val current = state.document ?: return@update state
                    if (current.id != fresh.id || current.state != fresh.state) return@update state
                    if (current.canPark != fresh.canPark || current.canResume != fresh.canResume) {
                        debugJournal.log(
                            eventType = DebugEventType.PARK_FLAGS_CHANGED,
                            message = "can_park=${fresh.canPark} can_resume=${fresh.canResume}",
                            documentId = documentId,
                            payload = mapOf(
                                "state" to fresh.state.name,
                                "can_park_before" to current.canPark,
                                "can_park" to fresh.canPark,
                                "can_resume" to fresh.canResume,
                                "has_stage_lock" to state.hasStageLock,
                                "can_take_into_work" to state.canTakeIntoWork,
                            )
                        )
                    }
                    state.copy(
                        document = current.copy(
                            canPark = fresh.canPark,
                            canResume = fresh.canResume,
                            parkingReason = fresh.parkingReason,
                            parkingNote = fresh.parkingNote,
                            parkedAt = fresh.parkedAt,
                            // Same for the label printing verdict: it follows
                            // the server's next poll after "Take into work".
                            trackingNumber = fresh.trackingNumber,
                            canPrintLabel = fresh.canPrintLabel,
                            waybillForeign = fresh.waybillForeign,
                        )
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    /** Opens the reason picker; the catalog is fetched fresh each time. */
    fun openParkDialog() {
        if (_uiState.value.isProcessingAction || _uiState.value.parkingInFlight) return
        _uiState.update { it.copy(parkDialog = ParkDialogState(isLoading = true), parkingInFlight = true) }
        viewModelScope.launch {
            parkingRepository.reasons().fold(
                onSuccess = { reasons ->
                    _uiState.update { it.copy(parkDialog = it.parkDialog?.copy(isLoading = false, reasons = reasons)) }
                },
                onFailure = { e ->
                    AppLog.w("DocumentDetailViewModel", "park reasons failed: ${e.message}")
                    _uiState.update { it.copy(parkDialog = it.parkDialog?.copy(isLoading = false, loadFailed = true)) }
                },
            )
        }
    }

    fun dismissParkDialog() {
        if (_uiState.value.isProcessingAction) return
        _uiState.update { it.copy(parkDialog = null, parkingInFlight = false) }
    }

    /**
     * Sets the collected document aside (PACK → PARKED). The worker's queue
     * moves on to the next document; this one waits in "Parked" until the
     * worker resumes it.
     */
    fun parkDocument(reasonId: String, note: String) {
        val document = _uiState.value.document ?: return
        debugJournal.log(
            eventType = DebugEventType.PARK_SENT,
            message = "park sent",
            documentId = document.id,
            payload = mapOf(
                "state" to document.state.name, "reason_id" to reasonId,
                "has_note" to note.isNotBlank(), "can_park" to document.canPark,
            )
        )
        runParkingAction(
            call = { parkingRepository.park(document.remoteId(), reasonId, note) },
            done = ToastMessage.DOCUMENT_PARKED,
            documentId = document.id,
        )
    }

    /**
     * Brings a parked document back to where it was parked (PACK, or a paused
     * PACKING). When the server says the worker is free, it is taken straight
     * into work through the regular [takeIntoWork] lock (a refused lock leaves
     * the "Take into work" button); otherwise the document waits its turn in
     * the queue and the worker goes back to the list.
     */
    fun resumeParkedDocument() {
        val document = _uiState.value.document ?: return
        if (_uiState.value.isProcessingAction) return
        _uiState.update { it.copy(isProcessingAction = true, parkingInFlight = true) }
        debugJournal.log(
            eventType = DebugEventType.RESUME_SENT,
            message = "resume sent",
            documentId = document.id,
            payload = mapOf("state" to document.state.name, "can_resume" to document.canResume)
        )
        viewModelScope.launch {
            parkingRepository.resume(document.remoteId()).fold(
                onSuccess = { outcome ->
                    debugJournal.log(
                        eventType = DebugEventType.RESUME_RESULT,
                        message = "success=true state=${outcome.state} ready=${outcome.readyToWork}",
                        documentId = document.id,
                        payload = mapOf("success" to true, "state" to outcome.state,
                            "version" to outcome.version, "ready_to_work" to outcome.readyToWork)
                    )
                    val state = DocumentState.fromString(outcome.state)
                    documentRepository.applyResumedDocument(document.id, state, outcome.version)
                    if (outcome.readyToWork) {
                        _uiState.update {
                            it.copy(
                                document = document.copy(
                                    state = state, version = outcome.version,
                                    canPark = false, canResume = false,
                                    parkingReason = null, parkingNote = null, parkedAt = null,
                                ),
                                isProcessingAction = false,
                                parkingInFlight = false,
                            )
                        }
                        // Its own toast (taken into work, or why not) follows.
                        takeIntoWork()
                    } else {
                        _uiState.update { it.copy(isProcessingAction = false) }
                        _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.DOCUMENT_RESUMED_QUEUED))
                        _uiEvents.emit(DocumentDetailUiEvent.NavigateBack)
                    }
                },
                onFailure = { e -> onParkingFailure(e, document.id, DebugEventType.RESUME_RESULT) },
            )
        }
    }

    private fun runParkingAction(call: suspend () -> kotlin.Result<Unit>, done: ToastMessage, documentId: String? = null) {
        if (_uiState.value.isProcessingAction) return
        _uiState.update { it.copy(isProcessingAction = true, parkingInFlight = true) }
        viewModelScope.launch {
            call().fold(
                onSuccess = {
                    debugJournal.log(
                        eventType = DebugEventType.PARK_RESULT,
                        message = "success=true",
                        documentId = documentId,
                        payload = mapOf("success" to true)
                    )
                    // parkingInFlight stays set: the bar stays hidden until we leave.
                    _uiState.update { it.copy(isProcessingAction = false, parkDialog = null) }
                    // The list screen refreshes on resume and brings the new state in.
                    _uiEvents.emit(DocumentDetailUiEvent.ShowToast(done))
                    _uiEvents.emit(DocumentDetailUiEvent.NavigateBack)
                },
                onFailure = { e -> onParkingFailure(e, documentId, DebugEventType.PARK_RESULT) },
            )
        }
    }

    /** Refused: close the dialog and give the buttons back. */
    private suspend fun onParkingFailure(e: Throwable, documentId: String? = null, eventType: String = DebugEventType.PARK_RESULT) {
        AppLog.w("DocumentDetailViewModel", "parking action failed: ${e.message}")
        debugJournal.log(
            eventType = eventType,
            message = "success=false",
            documentId = documentId,
            severity = ua.com.programmer.pick.data.debug.DebugJournal.SEVERITY_WARN,
            payload = mapOf("success" to false, "code" to (e as? DeviceApiException)?.code, "error" to e.message)
        )
        _uiState.update { it.copy(isProcessingAction = false, parkDialog = null, parkingInFlight = false) }
        val code = (e as? DeviceApiException)?.code
        _uiEvents.emit(DocumentDetailUiEvent.ShowToast(
            if (code == "WORKER_BUSY") ToastMessage.RESUME_WORKER_BUSY else ToastMessage.ERROR_PARKING
        ))
    }

    private fun Document.remoteId(): String = externalId?.takeIf { it.isNotBlank() } ?: id

    /**
     * Ask the server to release (unlock) the document so the user can navigate back.
     */
    fun tryReleaseDocument() {
        val documentId = currentDocumentId ?: return
        val currentState = _uiState.value.document?.state ?: return
        val stage = DocumentState.stageOf(currentState) ?: return

        viewModelScope.launch {
            _uiState.update { it.copy(isProcessingAction = true) }
            try {
                when (syncOrchestrator.unlockFromStage(documentId, stage)) {
                    is Result.Success -> {
                        _uiState.update { it.copy(isProcessingAction = false, hasStageLock = false) }
                        _uiEvents.emit(DocumentDetailUiEvent.NavigateBack)
                    }
                    is Result.Error -> {
                        _uiState.update { it.copy(isProcessingAction = false) }
                        _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.CANNOT_RELEASE_DOCUMENT))
                    }
                    else -> _uiState.update { it.copy(isProcessingAction = false) }
                }
            } catch (e: Exception) {
                AppLog.e("DocumentDetailViewModel", "tryReleaseDocument failed", e)
                _uiState.update { it.copy(isProcessingAction = false) }
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.CANNOT_RELEASE_DOCUMENT))
            }
        }
    }

    /**
     * Schedule document sync via SyncOrchestrator (application scope).
     * Debounce and actual send happen in SyncOrchestrator, so the sync
     * survives ViewModel destruction (e.g., user navigates back quickly).
     */
    private fun notifyDocumentLinesChanged() {
        val docId = currentDocumentId ?: return
        syncOrchestrator.scheduleDocumentSync(docId)
    }

    // ============================================
    // Pack-stage box operations
    // ============================================

    /**
     * Switch the visible content area between Products and Boxes.
     * Purely presentation — no server traffic.
     */
    fun setActiveTab(tab: DocumentDetailTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    /**
     * Resolve a scanned barcode against the box catalog.
     * Returns true if the barcode was recognised as a box (result: parcel
     * weight dialog opened OR package added immediately). Returns false when
     * the barcode is not a box — caller falls back to the product flow.
     */
    private suspend fun handleBoxScanAttempt(barcode: String): Boolean {
        val docId = currentDocumentId
        // 1. Local cache first (every sync pulls boxes; usually hits).
        var box: Box? = boxDao.getBoxByBarcode(barcode)?.toDomain()
        if (box == null) {
            debugJournal.log(
                eventType = DebugEventType.BOX_LOOKUP,
                message = "local cache miss; querying server",
                documentId = docId,
                payload = mapOf("barcode" to barcode, "length" to barcode.length)
            )
            // 2. Server fallback — the catalog may have grown since the last sync.
            val result = try {
                syncOrchestrator.sendBoxLookup(barcode)
            } catch (e: Exception) {
                AppLog.w("DocumentDetailViewModel", "box lookup failed: ${e.message}")
                debugJournal.log(
                    eventType = DebugEventType.BOX_LOOKUP,
                    message = "server lookup error: ${e.message}",
                    documentId = docId,
                    severity = DebugJournal.SEVERITY_WARN,
                    payload = mapOf("barcode" to barcode)
                )
                null
            }
            if (result == null) {
                debugJournal.log(
                    eventType = DebugEventType.BOX_LOOKUP,
                    message = "server lookup: no response (offline or timeout)",
                    documentId = docId,
                    severity = DebugJournal.SEVERITY_WARN,
                    payload = mapOf("barcode" to barcode)
                )
                return false
            }
            if (!result.success) {
                debugJournal.log(
                    eventType = DebugEventType.BOX_LOOKUP,
                    message = "server reported not found: ${result.error}",
                    documentId = docId,
                    severity = DebugJournal.SEVERITY_WARN,
                    payload = mapOf("barcode" to barcode, "error" to (result.error ?: ""))
                )
                return false
            }
            box = boxDao.getBoxByBarcode(barcode)?.toDomain()
            if (box == null) {
                debugJournal.log(
                    eventType = DebugEventType.BOX_LOOKUP,
                    message = "server returned success but local cache still misses after insert",
                    documentId = docId,
                    severity = DebugJournal.SEVERITY_WARN,
                    payload = mapOf("barcode" to barcode)
                )
                return false
            }
            debugJournal.log(
                eventType = DebugEventType.BOX_LOOKUP,
                message = "server resolved box and cached locally",
                documentId = docId,
                payload = mapOf("barcode" to barcode, "is_parcel" to box.isParcel, "id" to box.id)
            )
        }

        if (box.isParcel) {
            // Open the modal weight dialog — no BOX_ADD is sent until the worker
            // confirms. New scans are suspended via isAwaitingWeight.
            _uiState.update { it.copy(pendingWeightBox = box) }
        } else {
            // Packages carry no weight — add immediately.
            submitBoxAdd(box, weightGrams = 0)
        }
        return true
    }

    /** Confirm the parcel weight dialog and send BOX_ADD. Called from the UI. */
    fun confirmParcelWeight(weightGrams: Int) {
        val box = _uiState.value.pendingWeightBox ?: return
        if (weightGrams <= 0) return
        _uiState.update { it.copy(pendingWeightBox = null) }
        viewModelScope.launch { submitBoxAdd(box, weightGrams) }
    }

    /** Cancel the parcel weight dialog — no BOX_ADD is sent. */
    fun cancelParcelWeight() {
        _uiState.update { it.copy(pendingWeightBox = null) }
    }

    private suspend fun submitBoxAdd(box: Box, weightGrams: Int) {
        val docId = currentDocumentId ?: return
        val result = try {
            syncOrchestrator.sendBoxAdd(docId, box.barcode, weightGrams)
        } catch (e: Exception) {
            AppLog.e("DocumentDetailViewModel", "sendBoxAdd failed", e)
            debugJournal.log(
                eventType = DebugEventType.BOX_ADD,
                message = "box add failed: ${e.message}",
                documentId = docId,
                payload = mapOf("barcode" to box.barcode, "is_parcel" to box.isParcel, "weight" to weightGrams)
            )
            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.BOX_ADD_FAILED))
            return
        }
        if (result?.success != true) {
            AppLog.w("DocumentDetailViewModel", "BOX_ADD rejected: ${result?.error}")
            debugJournal.log(
                eventType = DebugEventType.BOX_ADD,
                message = "box add rejected: ${result?.error}",
                documentId = docId,
                payload = mapOf("barcode" to box.barcode, "is_parcel" to box.isParcel, "weight" to weightGrams)
            )
            // If the server says the document is no longer locked by this
            // user, drop the session claim so the UI flips back to "Take into
            // work" instead of silently failing every subsequent scan.
            val err = result?.error
            if (err != null && (err.contains("FORBIDDEN", ignoreCase = true) ||
                    err.contains("must be locked", ignoreCase = true))) {
                _uiState.update { it.copy(hasStageLock = false) }
            }
            _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.BOX_ADD_FAILED))
            return
        }
        // Success path: SyncOrchestrator has already upserted the DocumentBox
        // locally, so the documentBoxes flow will push the new row into the UI.
        debugJournal.log(
            eventType = DebugEventType.BOX_ADD,
            message = "box added during pack",
            documentId = docId,
            payload = mapOf("barcode" to box.barcode, "is_parcel" to box.isParcel, "weight" to weightGrams)
        )
    }

    /** Swipe-to-delete handler: remove a previously-added box during PACKING. */
    fun removeBox(boxNumber: Int) {
        if (!_uiState.value.isPackStage) return
        val docId = currentDocumentId ?: return
        viewModelScope.launch {
            val result = try {
                syncOrchestrator.sendBoxRemove(docId, boxNumber)
            } catch (e: Exception) {
                AppLog.e("DocumentDetailViewModel", "sendBoxRemove failed", e)
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.BOX_REMOVE_FAILED))
                return@launch
            }
            if (result?.success != true) {
                AppLog.w("DocumentDetailViewModel", "BOX_REMOVE rejected: ${result?.error}")
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.BOX_REMOVE_FAILED))
            }
        }
    }

    /**
     * Pack-stage completion guard: the server rejects a STAGE_COMPLETE(pack)
     * without at least one parcel. Surface this to the UI before dispatching
     * so the worker gets an immediate error instead of a WS round-trip.
     */
    fun completePackStage() {
        if (!_uiState.value.canCompletePack) {
            viewModelScope.launch {
                _uiEvents.emit(DocumentDetailUiEvent.ShowToast(ToastMessage.PACK_REQUIRES_PARCEL))
            }
            return
        }
        completeDocument()
    }
}

/** "already locked" / "assigned to another worker": someone else has the document. */
internal fun isTakenByOtherError(error: String?): Boolean =
    error != null && (
        error.contains("locked", ignoreCase = true) ||
            error.contains("another worker", ignoreCase = true)
    )

/** The worker-facing text of a refused label print. */
@StringRes
private fun LabelPrintRefusal.messageRes(): Int = when (this) {
    LabelPrintRefusal.CARRIER_UNAVAILABLE -> R.string.label_print_carrier_unavailable
    LabelPrintRefusal.CARRIER_NOT_CONFIGURED -> R.string.label_print_carrier_not_configured
    LabelPrintRefusal.WAYBILL_REJECTED -> R.string.label_print_waybill_rejected
    LabelPrintRefusal.NO_SHIPMENT -> R.string.label_print_no_shipment
    LabelPrintRefusal.SEAT_NOT_FOUND -> R.string.label_print_seat_not_found
    LabelPrintRefusal.PRINTER_SETUP_INVALID -> R.string.label_print_printer_setup_invalid
    LabelPrintRefusal.LABEL_RENDER_FAILED -> R.string.label_print_render_failed
    LabelPrintRefusal.SERVER_UNREACHABLE -> R.string.label_print_server_unreachable
}
