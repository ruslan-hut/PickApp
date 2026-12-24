package ua.com.programmer.pick.domain.model

/** Server `docs/device-api.md` § "Courier pickup". */
enum class CourierParcelStatus { ACTIVE, UNDONE, HANDED_OVER, SKIPPED, UNKNOWN }

enum class CourierPickupStatus { OPEN, CLOSED, HANDED_OVER, UNKNOWN }

/** One scanned shipment of a pickup registry. */
data class CourierParcel(
    val documentId: String,
    val documentNumber: String,
    val trackingNumber: String,
    val clientName: String?,
    val seats: Int,
    val weightKg: Double,
    val status: CourierParcelStatus,
    val scannedAt: Long,
)

/** A pickup registry; the totals are the server's. */
data class CourierPickup(
    val id: String,
    val number: String,
    val status: CourierPickupStatus,
    val openedAt: Long,
    val shipments: Int,
    val seats: Int,
    val weightKg: Double,
    val parcels: List<CourierParcel>,
) {
    val skipped: List<CourierParcel> get() = parcels.filter { it.status == CourierParcelStatus.SKIPPED }
}

enum class CourierOperationType { SCAN, HANDOVER }

/** A scan or hand-over the server has not accepted: waiting to be sent, or refused. */
data class CourierOperation(
    val seq: Long,
    val type: CourierOperationType,
    /** SCAN: the scanned code; HANDOVER: the pickup id. */
    val target: String,
    val clientTs: Long,
    val isRejected: Boolean,
    /** The server's refusal, shown verbatim. */
    val errorMessage: String?,
)

/** What the server answered to a queued operation. */
sealed interface CourierEvent {
    data class Added(val parcel: CourierParcel) : CourierEvent
    data class AlreadyInPickup(val trackingNumber: String) : CourierEvent
    data class HandedOver(val pickup: CourierPickup) : CourierEvent
    data class Refused(val operation: CourierOperation, val message: String) : CourierEvent
}

/** Answer of an online-only call (close, undo, PDF). */
sealed interface CourierResult<out T> {
    data class Success<T>(val data: T) : CourierResult<T>

    /** The server's refusal, shown verbatim. */
    data class Refused(val message: String) : CourierResult<Nothing>
    data object Unreachable : CourierResult<Nothing>

    /** The registry cannot close while scans wait to be sent. */
    data object UnsentScans : CourierResult<Nothing>
}
