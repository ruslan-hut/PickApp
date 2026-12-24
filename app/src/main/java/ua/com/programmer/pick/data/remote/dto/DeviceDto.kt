package ua.com.programmer.pick.data.remote.dto

import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName

/**
 * Wire DTOs for the device REST transport (the backend's `/device` surface, the
 * REST replacement for the sync protocol). Field shapes mirror the Go
 * `ws/protocol` payload structs the backend reuses, so a value parsed here is
 * byte-for-byte what the legacy wire path delivered — only the framing differs.
 *
 * Every endpoint wraps its result in [ApiEnvelope]: `{"status":"ok","data":…}`
 * on success, `{"status":"error","error":{code,message}}` on failure.
 */

/** Standard backend response envelope. */
data class ApiEnvelope<T>(
    @SerializedName("status") val status: String,
    @SerializedName("data") val data: T? = null,
    @SerializedName("error") val error: ApiError? = null,
) {
    val isOk: Boolean get() = status == "ok"
}

data class ApiError(
    @SerializedName("code") val code: String,
    @SerializedName("message") val message: String,
)

/** Namespaces the device request/response bodies. */
object DeviceDto {

    // --- Auth ---

    data class LoginRequest(
        @SerializedName("app_token") val appToken: String,
        @SerializedName("device_id") val deviceId: String,
        @SerializedName("login") val login: String,
        @SerializedName("password") val password: String,
        @SerializedName("app_version") val appVersion: String,
    )

    // --- Device linking (public, before any login) ---

    /** Poll body while the device is not linked to a tenant yet. */
    data class PairingRequest(
        @SerializedName("app_token") val appToken: String,
        @SerializedName("device_id") val deviceId: String,
        @SerializedName("app_version") val appVersion: String,
        @SerializedName("model") val model: String,
    )

    /**
     * `status` is PENDING (show [code]), APPROVED (linked, go to login) or
     * REJECTED (blocked by the global admin). [expiresInSec] is relative, so a
     * wrong device clock still counts down correctly.
     */
    data class PairingResponse(
        @SerializedName("status") val status: String,
        @SerializedName("code") val code: String? = null,
        @SerializedName("expires_in_sec") val expiresInSec: Int? = null,
        @SerializedName("tenant_name") val tenantName: String? = null,
    )

    data class EnrollRequest(
        @SerializedName("app_token") val appToken: String,
        @SerializedName("device_id") val deviceId: String,
        @SerializedName("token") val token: String,
        @SerializedName("app_version") val appVersion: String,
        @SerializedName("model") val model: String,
    )

    data class EnrollResponse(
        @SerializedName("status") val status: String,
        @SerializedName("tenant_name") val tenantName: String? = null,
        @SerializedName("device_name") val deviceName: String? = null,
    )

    data class LoginResponse(
        @SerializedName("access_token") val accessToken: String,
        @SerializedName("refresh_token") val refreshToken: String,
        @SerializedName("expires_at") val expiresAt: Long,
        @SerializedName("user_id") val userId: String,
        @SerializedName("user_external_id") val userExternalId: String,
        @SerializedName("user_name") val userName: String,
        @SerializedName("role") val role: String,
        @SerializedName("offline_hash") val offlineHash: String,
        @SerializedName("tenant_id") val tenantId: String,
        @SerializedName("available_document_types") val availableDocumentTypes: List<AvailableDocumentType>? = null,
        @SerializedName("debug_journal_enabled") val debugJournalEnabled: Boolean = false,
        /** Tenant device option: quantities are counted by scanning only. */
        @SerializedName("scan_only") val scanOnly: Boolean = false,
        @SerializedName("held_stage_locks") val heldStageLocks: List<String>? = null,
        @SerializedName("open_tasks") val openTasks: List<OpenTask>? = null,
    )

    data class AvailableDocumentType(
        @SerializedName("code") val code: String,
        @SerializedName("description") val description: String,
        @SerializedName("allows_over_plan") val allowsOverPlan: Boolean? = null,
        @SerializedName("allows_extra_lines") val allowsExtraLines: Boolean? = null,
        @SerializedName("requires_plan") val requiresPlan: Boolean? = null,
        /** "guided" marks a WMS task type; absent = classic document type. */
        @SerializedName("mode") val mode: String? = null,
        /** "collect" / "receive": the guided WMS flow of a classic type; sent only
         *  when the worker's warehouse has the module on. */
        @SerializedName("wms_flow") val wmsFlow: String? = null,
    )

    data class RefreshRequest(
        @SerializedName("refresh_token") val refreshToken: String,
    )

    data class RefreshResponse(
        @SerializedName("access_token") val accessToken: String,
        @SerializedName("refresh_token") val refreshToken: String,
        @SerializedName("expires_at") val expiresAt: Long,
    )

    // --- Sync ---

    data class SyncRequest(
        @SerializedName("entity_types") val entityTypes: List<String>,
        @SerializedName("applied_cursors") val appliedCursors: Map<String, String>? = null,
        // The type selected on the home screen. The server returns no documents
        // without it, so the delta never carries a queue head of another type.
        @SerializedName("document_type") val documentType: String? = null,
    )

    data class SyncResponse(
        @SerializedName("entities") val entities: List<SyncEntity>? = null,
        @SerializedName("next_cursors") val nextCursors: Map<String, String>? = null,
        @SerializedName("has_more") val hasMore: Boolean = false,
        /** Device "scan only" option repeated on every sync; null = unknown, keep last value. */
        @SerializedName("scan_only") val scanOnly: Boolean? = null,
    )

    /** One entity batch. `data` is the raw entity-row array (same shape the legacy wire
     *  SYNC_DATA frame carried); the existing per-entity mappers parse it. */
    data class SyncEntity(
        @SerializedName("entity_type") val entityType: String,
        @SerializedName("data") val data: JsonElement? = null,
        @SerializedName("deleted_ids") val deletedIds: List<String>? = null,
        @SerializedName("full_set") val fullSet: Boolean = false,
        /** Complete set of ids of this entity type still in scope; null = no purge info. */
        @SerializedName("visible_ids") val visibleIds: List<String>? = null,
    )

    // --- Stage operations ---

    data class StageRequest(
        @SerializedName("stage") val stage: String,
    )

    // --- New-document notice (GET /device/queue/new) ---

    data class QueueNewDocument(
        @SerializedName("id") val id: String,
        @SerializedName("number") val number: String,
        @SerializedName("sales_channel") val salesChannel: String? = null,
    )

    data class QueueNewResult(
        @SerializedName("enabled") val enabled: Boolean = false,
        @SerializedName("cursor") val cursor: String? = null,
        @SerializedName("documents") val documents: List<QueueNewDocument> = emptyList(),
    )

    // --- Parking ---

    data class ParkReasonDto(
        @SerializedName("id") val id: String,
        @SerializedName("name") val name: String,
    )

    data class ParkReasonsResult(
        @SerializedName("reasons") val reasons: List<ParkReasonDto> = emptyList(),
    )

    data class ParkRequest(
        @SerializedName("reason_id") val reasonId: String,
        @SerializedName("note") val note: String? = null,
    )

    data class ParkResult(
        @SerializedName("document_id") val documentId: String,
        @SerializedName("success") val success: Boolean,
        @SerializedName("state") val state: String,
        @SerializedName("version") val version: Long = 0,
        // Resume only: nothing else is in progress, the worker may take it now.
        @SerializedName("ready_to_work") val readyToWork: Boolean = false,
    )

    data class StageLockResult(
        @SerializedName("document_id") val documentId: String,
        @SerializedName("stage") val stage: String,
        @SerializedName("success") val success: Boolean,
        @SerializedName("locked_by") val lockedBy: String? = null,
        @SerializedName("error") val error: String? = null,
        // Pause response only: the post-pause document snapshot. `state`
        // present means `can_park` is authoritative (absent = not offered).
        @SerializedName("state") val state: String? = null,
        @SerializedName("version") val version: Long? = null,
        @SerializedName("can_park") val canPark: Boolean? = null,
    )

    data class StageCompleteResult(
        @SerializedName("document_id") val documentId: String,
        @SerializedName("stage") val stage: String,
        @SerializedName("success") val success: Boolean,
        @SerializedName("state") val state: String? = null,
        @SerializedName("completed_at") val completedAt: String? = null,
        @SerializedName("version") val version: Long = 0,
        @SerializedName("error") val error: String? = null,
    )

    // --- Document line write ---

    data class UpdateRequest(
        @SerializedName("lines") val lines: List<DocumentLineUpdate>,
    )

    data class DocumentLineUpdate(
        @SerializedName("line_number") val lineNumber: Int,
        /** Product external_id; lets the server keep a line added on the terminal (allows_extra_lines). */
        @SerializedName("product_id") val productId: String? = null,
        @SerializedName("actual_quantity") val actualQuantity: Double,
        @SerializedName("batch_number") val batchNumber: String? = null,
        /** Full-state batch-label breakdown; null = omitted, the server keeps its own. */
        @SerializedName("batches") val batches: List<LineBatchDto>? = null,
        @SerializedName("is_completed") val isCompleted: Boolean,
        @SerializedName("notes") val notes: String? = null,
    )

    data class DocumentUpdateResult(
        @SerializedName("success") val success: Boolean,
        @SerializedName("document_id") val documentId: String,
        @SerializedName("version") val version: Long = 0,
        @SerializedName("error_code") val errorCode: String? = null,
    )

    // --- Boxes ---

    data class BoxAddRequest(
        @SerializedName("barcode") val barcode: String,
        @SerializedName("weight") val weight: Int,
    )

    data class BoxAddResult(
        @SerializedName("success") val success: Boolean,
        @SerializedName("box") val box: JsonElement? = null,
        @SerializedName("error") val error: String? = null,
    )

    data class BoxRemoveResult(
        @SerializedName("success") val success: Boolean,
        @SerializedName("box_number") val boxNumber: Int,
        @SerializedName("error") val error: String? = null,
    )

    data class BoxLookupResult(
        @SerializedName("success") val success: Boolean,
        @SerializedName("box") val box: JsonElement? = null,
        @SerializedName("error") val error: String? = null,
    )

    // --- Lookups / signed URLs ---

    data class ProductLookupResult(
        @SerializedName("success") val success: Boolean,
        @SerializedName("product") val product: JsonElement? = null,
        /** Set when the code was a batch label: the scan is credited to this batch. */
        @SerializedName("batch") val batch: LookupBatch? = null,
        @SerializedName("error") val error: String? = null,
    )

    data class LookupBatch(
        @SerializedName("id") val id: String,
        @SerializedName("number") val number: String? = null,
        @SerializedName("expiry_date") val expiryDate: Long? = null,
    )

    data class ShipmentLabelResult(
        @SerializedName("success") val success: Boolean,
        @SerializedName("document_id") val documentId: String,
        @SerializedName("download_url") val downloadUrl: String? = null,
        @SerializedName("expires_at") val expiresAt: Long = 0,
        @SerializedName("error") val error: String? = null,
    )

    data class ShipmentTrackResult(
        @SerializedName("success") val success: Boolean,
        @SerializedName("document_id") val documentId: String,
        @SerializedName("status") val status: String? = null,
        @SerializedName("status_detail") val statusDetail: String? = null,
        @SerializedName("error") val error: String? = null,
    )

    // --- Label printing (server-rendered printer jobs) ---

    data class PrinterDto(
        @SerializedName("id") val id: String,
        @SerializedName("name") val name: String,
        @SerializedName("host") val host: String,
        @SerializedName("port") val port: Int,
        @SerializedName("label_width_mm") val labelWidthMm: Double = 0.0,
        @SerializedName("label_height_mm") val labelHeightMm: Double = 0.0,
    )

    data class PrintersResult(
        @SerializedName("printers") val printers: List<PrinterDto> = emptyList(),
        @SerializedName("selected_id") val selectedId: String? = null,
    )

    data class SelectPrinterRequest(
        @SerializedName("printer_id") val printerId: String,
    )

    data class SelectPrinterResult(
        @SerializedName("printer") val printer: PrinterDto? = null,
    )

    data class PrintJobRequest(
        @SerializedName("seats") val seats: List<Int>? = null,
    )

    /** [data] is base64 of the bytes to write, as-is, to printer.host:printer.port. */
    data class PrintJobResult(
        @SerializedName("document_id") val documentId: String,
        @SerializedName("tracking_number") val trackingNumber: String? = null,
        @SerializedName("language") val language: String? = null,
        @SerializedName("seat_count") val seatCount: Int = 0,
        @SerializedName("seats") val seats: List<Int> = emptyList(),
        @SerializedName("data") val data: String,
        @SerializedName("printer") val printer: PrinterDto,
    )

    data class PrintedRequest(
        @SerializedName("seats") val seats: List<Int>? = null,
        @SerializedName("ok") val ok: Boolean,
        @SerializedName("error") val error: String? = null,
        @SerializedName("printer_id") val printerId: String? = null,
    )

    data class LinePhotoUploadUrlResult(
        @SerializedName("success") val success: Boolean,
        @SerializedName("document_id") val documentId: String,
        @SerializedName("line_number") val lineNumber: Int,
        @SerializedName("upload_url") val uploadUrl: String? = null,
        @SerializedName("expires_at") val expiresAt: Long = 0,
        @SerializedName("error") val error: String? = null,
    )

    // --- Guided tasks (WMS addressing module) ---
    //
    // The terminal is a renderer: the server owns the step machine and every
    // text the worker reads. Every task endpoint answers the same
    // [TaskResponse]; the app shows `step` verbatim and posts one action back.
    // Absent on a server without the module — every field is nullable with a
    // default so an older backend still parses.

    data class TaskStartRequest(
        @SerializedName("type") val type: String? = null,
        @SerializedName("document_id") val documentId: String? = null,
    )

    data class TaskActionRequest(
        /** Fresh UUID per action, reused verbatim on retry (idempotency). */
        @SerializedName("operation_id") val operationId: String,
        /** Id of the step the device is showing; a stale one is ignored server-side. */
        @SerializedName("step_id") val stepId: String,
        /** scan | confirm | empty | skip | manual_cell | no_stock | cancel | done. */
        @SerializedName("action") val action: String,
        @SerializedName("value") val value: String? = null,
        @SerializedName("quantity") val quantity: Long? = null,
        /** set_quantity on a step with `adjustable`: which document line. */
        @SerializedName("line_key") val lineKey: String? = null,
        @SerializedName("line_number") val lineNumber: Int? = null,
    )

    data class TaskCancelRequest(
        @SerializedName("operation_id") val operationId: String? = null,
    )

    // --- Shift marks (timesheet module) ---

    data class Shift(
        @SerializedName("id") val id: String,
        @SerializedName("status") val status: String,
        @SerializedName("warehouse_id") val warehouseId: String? = null,
        @SerializedName("started_at") val startedAt: String? = null,
        @SerializedName("start_source") val startSource: String? = null,
        @SerializedName("ended_at") val endedAt: String? = null,
        @SerializedName("end_source") val endSource: String? = null,
    )

    data class ShiftStatusResponse(
        @SerializedName("enabled") val enabled: Boolean = false,
        @SerializedName("shift") val shift: Shift? = null,
        @SerializedName("started_text") val startedText: String? = null,
        @SerializedName("collecting_document") val collectingDocument: String? = null,
    )

    /** Exactly one of [qr] / [adminCode]. */
    data class ShiftMarkRequest(
        @SerializedName("qr") val qr: String? = null,
        @SerializedName("admin_code") val adminCode: String? = null,
        @SerializedName("operation_id") val operationId: String,
    )

    data class ShiftMarkResponse(
        @SerializedName("shift") val shift: Shift? = null,
        @SerializedName("message") val message: String? = null,
    )

    data class TaskResponse(
        @SerializedName("task") val task: Task? = null,
        @SerializedName("step") val step: TaskStep? = null,
        @SerializedName("message") val message: TaskMessage? = null,
        @SerializedName("replayed") val replayed: Boolean = false,
        @SerializedName("line_updates") val lineUpdates: List<TaskLineUpdate>? = null,
    )

    data class Task(
        @SerializedName("id") val id: String,
        @SerializedName("type") val type: String,
        @SerializedName("warehouse_id") val warehouseId: String? = null,
        @SerializedName("document_id") val documentId: String? = null,
        /** OPEN | DONE | CANCELLED. */
        @SerializedName("state") val state: String,
        @SerializedName("step_id") val stepId: String? = null,
        @SerializedName("metric_category") val metricCategory: String? = null,
        @SerializedName("started_at") val startedAt: Long = 0,
        @SerializedName("updated_at") val updatedAt: Long = 0,
    )

    data class TaskStep(
        @SerializedName("id") val id: String,
        @SerializedName("title") val title: String? = null,
        /** cell | product | batch | qty | document | none. */
        @SerializedName("expect") val expect: String? = null,
        @SerializedName("rows") val rows: List<TaskRow>? = null,
        @SerializedName("actions") val actions: List<TaskAction>? = null,
        @SerializedName("hint") val hint: String? = null,
        @SerializedName("lock_info") val lockInfo: String? = null,
        /** set_quantity is taken for any open line of the document. */
        @SerializedName("adjustable") val adjustable: Boolean = false,
        /** The document line a document-bound step is about. */
        @SerializedName("line") val line: TaskStepLine? = null,
        /** The step's destination as data: cell and quantity. */
        @SerializedName("target") val target: TaskStepTarget? = null,
        /** Re-request the task this often (seconds) while idle on the step. */
        @SerializedName("refresh_sec") val refreshSec: Int = 0,
    )

    data class TaskStepTarget(
        @SerializedName("cell") val cell: String? = null,
        @SerializedName("qty") val qty: Long? = null,
    )

    data class TaskStepLine(
        @SerializedName("line_key") val lineKey: String? = null,
        @SerializedName("line_number") val lineNumber: Int = 0,
        /** The step takes `set_quantity` for this line (+/− and typed quantity). */
        @SerializedName("adjustable") val adjustable: Boolean = false,
    )

    data class TaskRow(
        @SerializedName("text") val text: String? = null,
        @SerializedName("planned") val planned: Long? = null,
        @SerializedName("actual") val actual: Long? = null,
        @SerializedName("highlight") val highlight: Boolean = false,
        /** Set on a selectable row (a batch external_id): sent back as `pick_batch`. */
        @SerializedName("value") val value: String? = null,
    )

    data class TaskAction(
        @SerializedName("code") val code: String,
        @SerializedName("label") val label: String? = null,
        /** primary | danger, when set. */
        @SerializedName("style") val style: String? = null,
    )

    data class TaskMessage(
        /** info | warning | error. */
        @SerializedName("level") val level: String? = null,
        @SerializedName("text") val text: String? = null,
    )

    /** A document line the last action changed; applied to the cached document
     *  without a sync round-trip. `line_key` addresses the line when present. */
    data class TaskLineUpdate(
        @SerializedName("line_key") val lineKey: String? = null,
        @SerializedName("line_number") val lineNumber: Int = 0,
        @SerializedName("actual_quantity") val actualQuantity: Double = 0.0,
        @SerializedName("is_completed") val isCompleted: Boolean = false,
    )

    /** Login-response summary of an unfinished task (continue / cancel). */
    data class OpenTask(
        @SerializedName("id") val id: String,
        @SerializedName("type") val type: String,
        @SerializedName("document_id") val documentId: String? = null,
        @SerializedName("step_title") val stepTitle: String? = null,
        @SerializedName("started_at") val startedAt: Long = 0,
    )

    // --- Courier pickup (docs/device-api.md "Courier pickup") ---

    data class CourierScanRequest(
        @SerializedName("tracking_number") val trackingNumber: String,
        @SerializedName("client_ts") val clientTs: Long,
    )

    data class CourierHandoverRequest(
        @SerializedName("client_ts") val clientTs: Long,
    )

    data class CourierPickupItem(
        @SerializedName("document_id") val documentId: String = "",
        @SerializedName("document_number") val documentNumber: String = "",
        @SerializedName("tracking_number") val trackingNumber: String = "",
        @SerializedName("client_name") val clientName: String? = null,
        @SerializedName("seats") val seats: Int = 0,
        @SerializedName("weight_kg") val weightKg: Double = 0.0,
        /** ACTIVE | UNDONE | HANDED_OVER | SKIPPED. */
        @SerializedName("status") val status: String = "",
        @SerializedName("scanned_at") val scannedAt: Long = 0,
    )

    data class CourierPickup(
        @SerializedName("id") val id: String = "",
        @SerializedName("number") val number: String = "",
        /** OPEN | CLOSED | HANDED_OVER. */
        @SerializedName("status") val status: String = "",
        @SerializedName("opened_at") val openedAt: Long = 0,
        @SerializedName("closed_at") val closedAt: Long? = null,
        @SerializedName("handed_over_at") val handedOverAt: Long? = null,
        @SerializedName("shipments") val shipments: Int = 0,
        @SerializedName("seats") val seats: Int = 0,
        @SerializedName("weight_kg") val weightKg: Double = 0.0,
        @SerializedName("items") val items: List<CourierPickupItem>? = null,
    )

    data class CourierScanResult(
        /** added | already_in_pickup. */
        @SerializedName("result") val result: String = "",
        @SerializedName("item") val item: CourierPickupItem = CourierPickupItem(),
        @SerializedName("pickup") val pickup: CourierPickup = CourierPickup(),
    )

    data class CourierCurrentResult(
        @SerializedName("pickup") val pickup: CourierPickup? = null,
    )

    data class CourierPickupsResult(
        @SerializedName("pickups") val pickups: List<CourierPickup>? = null,
    )

    data class CourierHandoverResult(
        @SerializedName("pickup") val pickup: CourierPickup = CourierPickup(),
        @SerializedName("skipped") val skipped: List<CourierPickupItem>? = null,
    )

    // --- Diagnostics ---

    data class ErrorReportRequest(
        @SerializedName("error_type") val errorType: String,
        @SerializedName("message") val message: String,
        @SerializedName("stack_trace") val stackTrace: String? = null,
        @SerializedName("metadata") val metadata: Map<String, String>? = null,
    )

    data class DebugEventBatchRequest(
        @SerializedName("tenant_id") val tenantId: String,
        @SerializedName("device_id") val deviceId: String,
        @SerializedName("events") val events: List<DebugEvent>,
    )

    data class DebugEvent(
        @SerializedName("id") val id: String,
        @SerializedName("user_id") val userId: String? = null,
        @SerializedName("document_id") val documentId: String? = null,
        @SerializedName("stage") val stage: String? = null,
        @SerializedName("event_type") val eventType: String,
        @SerializedName("severity") val severity: String,
        @SerializedName("message") val message: String,
        @SerializedName("payload_json") val payloadJson: String? = null,
        @SerializedName("created_at") val createdAt: Long,
    )

    data class DebugEventBatchResult(
        @SerializedName("success") val success: Boolean,
        @SerializedName("accepted_ids") val acceptedIds: List<String>? = null,
        @SerializedName("error") val error: String? = null,
    )
}
