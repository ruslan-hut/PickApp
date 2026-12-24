package ua.com.programmer.pick.data.repository

import com.google.gson.Gson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ua.com.programmer.pick.core.di.IoDispatcher
import ua.com.programmer.pick.core.util.AppLog
import ua.com.programmer.pick.core.util.Clock
import ua.com.programmer.pick.core.util.NetworkMonitor
import ua.com.programmer.pick.data.local.database.dao.CourierDao
import ua.com.programmer.pick.data.local.database.entity.CourierOperationEntity
import ua.com.programmer.pick.data.local.database.entity.CourierPickupEntity
import ua.com.programmer.pick.data.local.preferences.AppPreferences
import ua.com.programmer.pick.data.remote.api.DeviceApiException
import ua.com.programmer.pick.data.remote.api.DeviceRestClient
import ua.com.programmer.pick.data.remote.dto.DeviceDto
import ua.com.programmer.pick.data.remote.transport.SyncTransport
import ua.com.programmer.pick.data.remote.transport.UserAuthState
import ua.com.programmer.pick.domain.model.CourierEvent
import ua.com.programmer.pick.domain.model.CourierOperation
import ua.com.programmer.pick.domain.model.CourierOperationType
import ua.com.programmer.pick.domain.model.CourierParcel
import ua.com.programmer.pick.domain.model.CourierParcelStatus
import ua.com.programmer.pick.domain.model.CourierPickup
import ua.com.programmer.pick.domain.model.CourierPickupStatus
import ua.com.programmer.pick.domain.model.CourierResult
import ua.com.programmer.pick.domain.repository.CourierRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Every scan goes through the queue, online too, so a scan made with a
 * connection never overtakes one still waiting. A queued row is removed only
 * by a server answer. The server treats a repeated scan (`already_in_pickup`)
 * and a repeated hand-over as done, so a replay after a lost answer is safe.
 *
 * Calls the REST client directly, like shift marks: there is no demo data.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class CourierRepositoryImpl @Inject constructor(
    private val dao: CourierDao,
    private val client: DeviceRestClient,
    private val transport: SyncTransport,
    private val appPreferences: AppPreferences,
    private val networkMonitor: NetworkMonitor,
    private val gson: Gson,
    private val clock: Clock,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : CourierRepository {

    private companion object {
        const val TAG = "CourierRepository"
        const val RESULT_ALREADY = "already_in_pickup"
        const val CODE_FORBIDDEN_ROLE = "FORBIDDEN_ROLE"
        val VERDICT_STATUSES = setOf(400, 404, 409)
    }

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val enqueueMutex = Mutex()

    // One server call at a time: keeps the queue in order and a slow refresh
    // from overwriting the registry a scan has just changed.
    private val serverMutex = Mutex()

    private val _events = MutableSharedFlow<CourierEvent>(extraBufferCapacity = 32)
    override val events: SharedFlow<CourierEvent> = _events.asSharedFlow()

    override val pickups: Flow<List<CourierPickup>> = appPreferences.currentUserId.flatMapLatest { userId ->
        if (userId == null) {
            flowOf(emptyList())
        } else {
            dao.observePickups(userId).map { rows ->
                rows.mapNotNull(::decode).sortedByDescending { it.openedAt }
            }
        }
    }

    override val operations: Flow<List<CourierOperation>> = appPreferences.currentUserId.flatMapLatest { userId ->
        if (userId == null) flowOf(emptyList())
        else dao.observeOperations(userId).map { rows -> rows.map { it.toDomain() } }
    }

    override fun start() {
        networkMonitor.isOnline
            .filter { it }
            .onEach { scope.launch { sendPending() } }
            .launchIn(scope)
        transport.userAuthState
            .filter { it is UserAuthState.Authenticated }
            .onEach { scope.launch { sendPending() } }
            .launchIn(scope)
    }

    override suspend fun scan(code: String): Boolean = withContext(ioDispatcher) {
        val target = code.trim()
        val userId = currentUserId()
        if (target.isEmpty() || userId == null) return@withContext true

        val queued = enqueueMutex.withLock {
            val known = isPendingScan(userId, target) ||
                (!networkMonitor.isCurrentlyConnected() && isInCachedPickup(userId, target))
            if (!known) enqueue(userId, CourierOperationType.SCAN, target)
            !known
        }
        // In the repository's scope: leaving the screen must not cut a request.
        scope.launch { sendPending() }
        queued
    }

    override suspend fun handOver(pickupId: String): Unit = withContext(ioDispatcher) {
        val userId = currentUserId() ?: return@withContext
        enqueueMutex.withLock {
            val pending = dao.getPending(userId).any {
                it.type == CourierOperationType.HANDOVER.name && it.target == pickupId
            }
            if (!pending) enqueue(userId, CourierOperationType.HANDOVER, pickupId)
        }
        scope.launch { sendPending() }
    }

    override suspend fun sendPending(): Boolean = withContext(ioDispatcher) {
        serverMutex.withLock { drain() }
    }

    override suspend fun refresh(): Unit = withContext(ioDispatcher) {
        serverMutex.withLock {
            val userId = currentUserId() ?: return@withLock
            val open = client.courierPickup().getOrElse {
                AppLog.w(TAG, "open registry failed: ${it.message}")
                return@withLock
            }
            val closed = client.courierPickups(CourierPickupStatus.CLOSED.name).getOrElse {
                AppLog.w(TAG, "closed registries failed: ${it.message}")
                return@withLock
            }
            val active = listOfNotNull(open.pickup) + closed.pickups.orEmpty()
            dao.upsertPickups(active.map { it.toEntity(userId) })
            dao.deleteActivePickupsNotIn(userId, active.map { it.id })
        }
    }

    override suspend fun close(pickupId: String): CourierResult<CourierPickup> = withContext(ioDispatcher) {
        serverMutex.withLock {
            val userId = currentUserId() ?: return@withLock CourierResult.Unreachable
            if (dao.getPending(userId).any { it.type == CourierOperationType.SCAN.name }) {
                return@withLock CourierResult.UnsentScans
            }
            client.courierClose(pickupId).toCourierResult { store(userId, it) }
        }
    }

    override suspend fun undo(documentId: String): CourierResult<CourierPickup> = withContext(ioDispatcher) {
        serverMutex.withLock {
            val userId = currentUserId() ?: return@withLock CourierResult.Unreachable
            client.courierUndo(documentId).toCourierResult { store(userId, it) }
        }
    }

    override suspend fun registryPdf(pickupId: String): CourierResult<ByteArray> = withContext(ioDispatcher) {
        client.courierRegistryPdf(pickupId).toCourierResult { it }
    }

    override suspend fun dismissOperation(seq: Long) = withContext(ioDispatcher) { dao.deleteOperation(seq) }

    override suspend fun dismissPickup(pickupId: String) = withContext(ioDispatcher) { dao.deletePickup(pickupId) }

    // --- Queue ---

    private suspend fun drain(): Boolean {
        while (true) {
            // Asked every time: the worker may change while the queue is sent.
            val userId = currentUserId() ?: return true
            val operation = dao.getPending(userId).firstOrNull() ?: return true
            val error = when (operation.type) {
                CourierOperationType.HANDOVER.name -> sendHandover(operation)
                else -> sendScan(operation)
            } ?: continue
            if (!isVerdict(error)) {
                AppLog.i(TAG, "queue waits at seq=${operation.seq}: ${error.message}")
                return false
            }
            val message = error.message.orEmpty()
            AppLog.w(TAG, "seq=${operation.seq} ${operation.type} refused: $message")
            dao.markRejected(operation.seq, message)
            dao.deleteOlderRejected(userId, operation.type, operation.target, operation.seq)
            _events.tryEmit(CourierEvent.Refused(operation.toDomain(), message))
        }
    }

    /** Null when the server accepted the scan. */
    private suspend fun sendScan(operation: CourierOperationEntity): Throwable? {
        val result = client.courierScan(operation.target, operation.clientTs)
            .getOrElse { return it }
        store(operation.userId, result.pickup)
        settle(operation)
        val parcel = result.item.toDomain()
        _events.tryEmit(
            if (result.result == RESULT_ALREADY) CourierEvent.AlreadyInPickup(parcel.trackingNumber)
            else CourierEvent.Added(parcel)
        )
        return null
    }

    /** Null when the server accepted the hand-over. */
    private suspend fun sendHandover(operation: CourierOperationEntity): Throwable? {
        val result = client.courierHandover(operation.target, operation.clientTs)
            .getOrElse { return it }
        val pickup = result.pickup.toDomain()
        // The registry leaves the terminal, unless there is something to tell.
        if (pickup.skipped.isEmpty()) dao.deletePickup(operation.target)
        else store(operation.userId, result.pickup)
        settle(operation)
        _events.tryEmit(CourierEvent.HandedOver(pickup))
        return null
    }

    private suspend fun settle(operation: CourierOperationEntity) {
        dao.deleteOperation(operation.seq)
        dao.deleteOlderRejected(operation.userId, operation.type, operation.target, operation.seq)
    }

    /**
     * Only a refusal of the operation itself is final. An expired session, an
     * unlinked device, a 5xx or an answer without the server's envelope (a
     * proxy) say nothing about the parcel: the operation waits.
     */
    private fun isVerdict(error: Throwable): Boolean {
        val api = error as? DeviceApiException ?: return false
        val code = api.code ?: return false
        return api.httpStatus in VERDICT_STATUSES || code == CODE_FORBIDDEN_ROLE
    }

    private suspend fun enqueue(userId: String, type: CourierOperationType, target: String) {
        dao.insertOperation(
            CourierOperationEntity(userId = userId, type = type.name, target = target, clientTs = clock.now())
        )
    }

    private suspend fun isPendingScan(userId: String, code: String): Boolean =
        dao.getPending(userId).any { it.type == CourierOperationType.SCAN.name && sameWaybill(it.target, code) }

    private suspend fun isInCachedPickup(userId: String, code: String): Boolean =
        dao.getPickups(userId).mapNotNull(::decode)
            .filter { it.status == CourierPickupStatus.OPEN }
            .flatMap { it.parcels }
            .any { it.status == CourierParcelStatus.ACTIVE && sameWaybill(it.trackingNumber, code) }

    /** The server compares digits only; the code itself is sent as scanned. */
    private fun sameWaybill(a: String, b: String): Boolean {
        val digits = a.filter(Char::isDigit)
        return if (digits.isEmpty()) a == b else digits == b.filter(Char::isDigit)
    }

    /**
     * The session's worker wins over the preference: at sign-in the token is
     * already the new worker's while the preference still names the previous one.
     */
    private suspend fun currentUserId(): String? {
        if (appPreferences.getDemoModeSync()) return null
        (transport.userAuthState.value as? UserAuthState.Authenticated)?.let { return it.userId }
        return appPreferences.currentUserId.first()
    }

    // --- Mapping ---

    private suspend fun store(userId: String, pickup: DeviceDto.CourierPickup): CourierPickup {
        dao.upsertPickups(listOf(pickup.toEntity(userId)))
        return pickup.toDomain()
    }

    private inline fun <T, R> Result<T>.toCourierResult(onSuccess: (T) -> R): CourierResult<R> = fold(
        { CourierResult.Success(onSuccess(it)) },
        { error ->
            if (isVerdict(error)) CourierResult.Refused(error.message.orEmpty()) else CourierResult.Unreachable
        },
    )

    private fun DeviceDto.CourierPickup.toEntity(userId: String) =
        CourierPickupEntity(id = id, userId = userId, status = status, payload = gson.toJson(this))

    private fun decode(row: CourierPickupEntity): CourierPickup? = try {
        gson.fromJson(row.payload, DeviceDto.CourierPickup::class.java)?.toDomain()
    } catch (e: Exception) {
        AppLog.e(TAG, "cached registry ${row.id} is unreadable: ${e.message}", e)
        null
    }

    private fun DeviceDto.CourierPickup.toDomain() = CourierPickup(
        id = id,
        number = number,
        status = CourierPickupStatus.entries.firstOrNull { it.name == status } ?: CourierPickupStatus.UNKNOWN,
        openedAt = openedAt,
        shipments = shipments,
        seats = seats,
        weightKg = weightKg,
        parcels = items.orEmpty().map { it.toDomain() },
    )

    private fun DeviceDto.CourierPickupItem.toDomain() = CourierParcel(
        documentId = documentId,
        documentNumber = documentNumber,
        trackingNumber = trackingNumber,
        clientName = clientName?.takeIf { it.isNotBlank() },
        seats = seats,
        weightKg = weightKg,
        status = CourierParcelStatus.entries.firstOrNull { it.name == status } ?: CourierParcelStatus.UNKNOWN,
        scannedAt = scannedAt,
    )

    private fun CourierOperationEntity.toDomain() = CourierOperation(
        seq = seq,
        type = CourierOperationType.entries.firstOrNull { it.name == type } ?: CourierOperationType.SCAN,
        target = target,
        clientTs = clientTs,
        isRejected = status == CourierOperationEntity.STATUS_REJECTED,
        errorMessage = errorMessage,
    )
}
