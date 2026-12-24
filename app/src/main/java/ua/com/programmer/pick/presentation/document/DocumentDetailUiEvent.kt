package ua.com.programmer.pick.presentation.document

import androidx.annotation.StringRes
import ua.com.programmer.pick.R

sealed class DocumentDetailUiEvent {
    data class ShowToast(val messageType: ToastMessage) : DocumentDetailUiEvent()
    data class ShowBarcodeAlert(val alertType: BarcodeAlertType) : DocumentDetailUiEvent()
    data object NavigateBack : DocumentDetailUiEvent()
    /**
     * The document is worked as a guided task: hand it to the task screen,
     * which asks the server to start (or resume) it. [documentExternalId] is
     * the ERP id the task endpoint expects.
     */
    data class NavigateToTask(val documentExternalId: String) : DocumentDetailUiEvent()
    /** A guided-task notice (refusal, lock holder); [serverText] wins when set. */
    data class GuidedToast(
        val messageType: ua.com.programmer.pick.presentation.task.TaskToastMessage,
        val serverText: String? = null,
    ) : DocumentDetailUiEvent()
    /** Buzz: a guided action was refused. */
    data object GuidedVibrate : DocumentDetailUiEvent()
    /**
     * M5″ recovery exhausted the silent re-lock budget; the worker's dirty
     * edits were dropped on this device. The screen should show a banner /
     * dialog explaining what happened and (typically) navigate the worker
     * back to the document list. `droppedLineCount` and `droppedActualSum`
     * are surfaced in the message so the worker can see the magnitude of
     * what was lost.
     */
    data class LockLost(val droppedLineCount: Int, val droppedActualSum: Double) : DocumentDetailUiEvent()

    /** A formatted notice (label printing outcomes carry the printer and seats). */
    data class ShowText(@StringRes val resId: Int, val args: List<Any> = emptyList()) : DocumentDetailUiEvent()
}

enum class ToastMessage(@StringRes val resId: Int) {
    ERROR_SAVING(R.string.error_saving),
    DOCUMENT_TAKEN_INTO_WORK(R.string.document_taken_into_work),
    DOCUMENT_PACKAGED(R.string.document_packaged),
    DOCUMENT_COMPLETED(R.string.document_completed),
    DOCUMENT_SENT_FOR_REVIEW(R.string.document_sent_for_review),
    DOCUMENT_RELEASED(R.string.document_released),
    DOCUMENT_PAUSED(R.string.document_paused),
    ERROR_TAKE_INTO_WORK(R.string.error_take_into_work),
    ERROR_PACKAGE_DOCUMENT(R.string.error_package_document),
    ERROR_COMPLETE_DOCUMENT(R.string.error_complete_document),
    DOCUMENT_GONE_ON_SERVER(R.string.document_gone_on_server),
    ERROR_RELEASE_DOCUMENT(R.string.error_release_document),
    DOCUMENT_ALREADY_TAKEN(R.string.document_already_taken),
    DOCUMENT_TAKEN_BY_OTHER(R.string.document_taken_by_other),
    CANNOT_EDIT_DOCUMENT(R.string.cannot_edit_document),
    CANNOT_RELEASE_DOCUMENT(R.string.cannot_release_document),
    BOX_ADD_FAILED(R.string.error_add_box),
    BOX_REMOVE_FAILED(R.string.error_remove_box),
    PACK_REQUIRES_PARCEL(R.string.pack_requires_parcel),
    NO_UNCHECKED_LINES(R.string.no_unchecked_lines),
    ERROR_PHOTO_CAPTURE(R.string.error_photo_capture),
    DOCUMENT_PARKED(R.string.document_parked),
    DOCUMENT_RESUMED_QUEUED(R.string.document_resumed_queued),
    ERROR_PARKING(R.string.error_parking),
    RESUME_WORKER_BUSY(R.string.resume_worker_busy)
}

enum class BarcodeAlertType(@StringRes val resId: Int) {
    /** Scanned barcode is not in the catalogue at all. */
    PRODUCT_NOT_FOUND(R.string.product_not_found),
    /** Pack stage: the code is neither a box nor a product of the document. */
    BOX_NOT_FOUND(R.string.box_not_found),
    /** Scanned barcode does not match any line in the document. */
    PRODUCT_NOT_IN_DOCUMENT(R.string.product_not_in_document),
    /** Scanned product is already fully collected. */
    PRODUCT_ALREADY_COMPLETED(R.string.product_already_completed),
    /** Swipe-right refused because actual quantity exceeds plan. */
    LINE_OVERCOLLECTED(R.string.line_overcollected_warning)
}
