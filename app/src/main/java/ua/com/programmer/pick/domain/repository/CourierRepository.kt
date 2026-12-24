package ua.com.programmer.pick.domain.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import ua.com.programmer.pick.domain.model.CourierEvent
import ua.com.programmer.pick.domain.model.CourierOperation
import ua.com.programmer.pick.domain.model.CourierPickup
import ua.com.programmer.pick.domain.model.CourierResult

/**
 * Courier pickup by waybill (TTN). Scans and hand-overs are queued on the
 * device and sent in order; everything else needs the network.
 */
interface CourierRepository {
    /** Registries of the signed-in courier as last seen on the server, newest first. */
    val pickups: Flow<List<CourierPickup>>

    /** Operations the server has not accepted, in the order they were made. */
    val operations: Flow<List<CourierOperation>>

    /** Server answers to queued operations, as they arrive. */
    val events: SharedFlow<CourierEvent>

    /** Starts sending the queue whenever the network or the session comes back. */
    fun start()

    /** Queues a scan. False when the code is known to be in the registry or the queue already. */
    suspend fun scan(code: String): Boolean

    /** Queues the hand-over of a closed registry. */
    suspend fun handOver(pickupId: String)

    /** Sends the queue in order. False when something is still waiting. */
    suspend fun sendPending(): Boolean

    /** Re-reads the open and the closed registries; keeps the cache when the server is unreachable. */
    suspend fun refresh()

    suspend fun close(pickupId: String): CourierResult<CourierPickup>

    suspend fun undo(documentId: String): CourierResult<CourierPickup>

    suspend fun registryPdf(pickupId: String): CourierResult<ByteArray>

    /** Removes a refused operation from the list. */
    suspend fun dismissOperation(seq: Long)

    /** Removes a handed-over registry shown for its skipped parcels. */
    suspend fun dismissPickup(pickupId: String)
}
