package ua.com.programmer.pick.presentation.courier

import androidx.annotation.StringRes
import ua.com.programmer.pick.domain.model.CourierOperation
import ua.com.programmer.pick.domain.model.CourierOperationType
import ua.com.programmer.pick.domain.model.CourierParcel
import ua.com.programmer.pick.domain.model.CourierParcelStatus
import ua.com.programmer.pick.domain.model.CourierPickup
import ua.com.programmer.pick.domain.model.CourierPickupStatus

enum class CourierTab { CURRENT, CLOSED }

/** The last thing that happened, on top of the list until the next one. */
data class CourierNotice(
    val isError: Boolean,
    val isWarning: Boolean = false,
    /** Server-authored text, shown verbatim; otherwise [resId] with [arg]. */
    val serverText: String? = null,
    @param:StringRes val resId: Int = 0,
    val arg: String = "",
)

/** A closed registry with the state of its hand-over, if one was made. */
data class ClosedPickup(
    val pickup: CourierPickup,
    val isHandoverPending: Boolean,
    val refusal: CourierOperation?,
)

data class CourierUiState(
    val isOnline: Boolean = true,
    val tab: CourierTab = CourierTab.CURRENT,
    val pickups: List<CourierPickup> = emptyList(),
    val operations: List<CourierOperation> = emptyList(),
    /** An online call (close, undo, PDF) is running. */
    val isBusy: Boolean = false,
    val isCameraOpen: Boolean = false,
    val notice: CourierNotice? = null,
) {
    val current: CourierPickup? get() = pickups.firstOrNull { it.status == CourierPickupStatus.OPEN }

    /** Undone parcels are off the registry; the newest scan is on top. */
    val parcels: List<CourierParcel>
        get() = current?.parcels.orEmpty()
            .filter { it.status != CourierParcelStatus.UNDONE }
            .sortedByDescending { it.scannedAt }

    val pendingScans: List<CourierOperation>
        get() = operations.filter { it.type == CourierOperationType.SCAN && !it.isRejected }.asReversed()

    val rejectedScans: List<CourierOperation>
        get() = operations.filter { it.type == CourierOperationType.SCAN && it.isRejected }.asReversed()

    val hasCurrentWork: Boolean
        get() = parcels.isNotEmpty() || pendingScans.isNotEmpty() || rejectedScans.isNotEmpty()

    val closed: List<ClosedPickup>
        get() = pickups.filter { it.status == CourierPickupStatus.CLOSED }.map { pickup ->
            val handovers = operations.filter { it.type == CourierOperationType.HANDOVER && it.target == pickup.id }
            ClosedPickup(
                pickup = pickup,
                isHandoverPending = handovers.any { !it.isRejected },
                refusal = handovers.lastOrNull()?.takeIf { it.isRejected },
            )
        }

    /** Handed over, but some parcels were skipped. */
    val handedOver: List<CourierPickup> get() = pickups.filter { it.status == CourierPickupStatus.HANDED_OVER }

    val canClose: Boolean
        get() = isOnline && !isBusy && pendingScans.isEmpty() && (current?.shipments ?: 0) > 0
}
