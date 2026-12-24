package ua.com.programmer.pick.data.remote.api

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.PUT
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import ua.com.programmer.pick.data.remote.dto.ApiEnvelope
import ua.com.programmer.pick.data.remote.dto.DeviceDto

/**
 * Retrofit binding for the backend device REST transport (the `/device`
 * endpoints): the device-initiated REST surface; every response is an
 * [ApiEnvelope]. Authorization is the device access JWT (added by
 * AuthInterceptor) except for the public login/refresh endpoints. Document
 * `{id}` accepts an ERP external_id (or ObjectID hex) per the canonical-ID rule.
 */
interface DeviceApi {

    // --- Auth (public) ---

    @POST("device/login")
    suspend fun login(@Body request: DeviceDto.LoginRequest): Response<ApiEnvelope<DeviceDto.LoginResponse>>

    @POST("device/refresh")
    suspend fun refresh(@Body request: DeviceDto.RefreshRequest): Response<ApiEnvelope<DeviceDto.RefreshResponse>>

    // --- Device linking (public; gated by the app token) ---

    /** Unlinked-device poll: the pairing code to show, or APPROVED once claimed. */
    @POST("device/pairing")
    suspend fun pairing(@Body request: DeviceDto.PairingRequest): Response<ApiEnvelope<DeviceDto.PairingResponse>>

    /** Links the device through a scanned tenant enrollment QR token. */
    @POST("device/enroll")
    suspend fun enroll(@Body request: DeviceDto.EnrollRequest): Response<ApiEnvelope<DeviceDto.EnrollResponse>>

    // --- Sync ---

    /** Delta pull. `full=1` resets cursors first; the device loops while has_more. */
    @POST("device/sync")
    suspend fun sync(
        @Body request: DeviceDto.SyncRequest,
        @Query("full") full: Int? = null,
    ): Response<ApiEnvelope<DeviceDto.SyncResponse>>

    /** Role-filtered authoritative document set (DOCUMENT_LIST_REFRESH equivalent). */
    @GET("device/documents")
    suspend fun listDocuments(
        @Query("document_type") documentType: String? = null,
    ): Response<ApiEnvelope<DeviceDto.SyncResponse>>

    /**
     * New-document notice poll: documents that entered the worker's queue after
     * [after] (the previous answer's cursor; null on a session's first poll).
     */
    @GET("device/queue/new")
    suspend fun queueNew(@Query("after") after: String?): Response<ApiEnvelope<DeviceDto.QueueNewResult>>

    @GET("device/documents/{id}/products")
    suspend fun documentProducts(@Path("id") documentId: String): Response<ApiEnvelope<DeviceDto.SyncResponse>>

    // --- Stage operations ---

    @POST("device/documents/{id}/lock")
    suspend fun stageLock(
        @Path("id") documentId: String,
        @Body request: DeviceDto.StageRequest,
    ): Response<ApiEnvelope<DeviceDto.StageLockResult>>

    @POST("device/documents/{id}/unlock")
    suspend fun stageUnlock(
        @Path("id") documentId: String,
        @Body request: DeviceDto.StageRequest,
    ): Response<ApiEnvelope<DeviceDto.StageLockResult>>

    @POST("device/documents/{id}/pause")
    suspend fun stagePause(
        @Path("id") documentId: String,
        @Body request: DeviceDto.StageRequest,
    ): Response<ApiEnvelope<DeviceDto.StageLockResult>>

    @POST("device/documents/{id}/complete")
    suspend fun stageComplete(
        @Path("id") documentId: String,
        @Body request: DeviceDto.StageRequest,
    ): Response<ApiEnvelope<DeviceDto.StageCompleteResult>>

    @PATCH("device/documents/{id}")
    suspend fun updateDocument(
        @Path("id") documentId: String,
        @Body request: DeviceDto.UpdateRequest,
    ): Response<ApiEnvelope<DeviceDto.DocumentUpdateResult>>

    // --- Parking (PACK ⇄ PARKED, between Collect and Pack) ---

    @GET("device/park-reasons")
    suspend fun parkReasons(): Response<ApiEnvelope<DeviceDto.ParkReasonsResult>>

    @POST("device/documents/{id}/park")
    suspend fun parkDocument(
        @Path("id") documentId: String,
        @Body request: DeviceDto.ParkRequest,
    ): Response<ApiEnvelope<DeviceDto.ParkResult>>

    @POST("device/documents/{id}/resume")
    suspend fun resumeDocument(@Path("id") documentId: String): Response<ApiEnvelope<DeviceDto.ParkResult>>

    // --- Boxes ---

    @POST("device/documents/{id}/boxes")
    suspend fun boxAdd(
        @Path("id") documentId: String,
        @Body request: DeviceDto.BoxAddRequest,
    ): Response<ApiEnvelope<DeviceDto.BoxAddResult>>

    @DELETE("device/documents/{id}/boxes/{boxNumber}")
    suspend fun boxRemove(
        @Path("id") documentId: String,
        @Path("boxNumber") boxNumber: Int,
    ): Response<ApiEnvelope<DeviceDto.BoxRemoveResult>>

    // --- Lookups / signed URLs ---

    @GET("device/products/lookup")
    suspend fun productLookup(@Query("barcode") barcode: String): Response<ApiEnvelope<DeviceDto.ProductLookupResult>>

    @GET("device/boxes/lookup")
    suspend fun boxLookup(@Query("barcode") barcode: String): Response<ApiEnvelope<DeviceDto.BoxLookupResult>>

    @GET("device/documents/{id}/shipment/label")
    suspend fun shipmentLabel(@Path("id") documentId: String): Response<ApiEnvelope<DeviceDto.ShipmentLabelResult>>

    @POST("device/documents/{id}/shipment/track")
    suspend fun shipmentTrack(@Path("id") documentId: String): Response<ApiEnvelope<DeviceDto.ShipmentTrackResult>>

    // --- Label printing ---

    @GET("device/printers")
    suspend fun printers(): Response<ApiEnvelope<DeviceDto.PrintersResult>>

    @PUT("device/printer")
    suspend fun selectPrinter(@Body request: DeviceDto.SelectPrinterRequest): Response<ApiEnvelope<DeviceDto.SelectPrinterResult>>

    @POST("device/documents/{id}/shipment/print-job")
    suspend fun shipmentPrintJob(
        @Path("id") documentId: String,
        @Body request: DeviceDto.PrintJobRequest,
    ): Response<ApiEnvelope<DeviceDto.PrintJobResult>>

    @POST("device/documents/{id}/shipment/printed")
    suspend fun shipmentPrinted(
        @Path("id") documentId: String,
        @Body request: DeviceDto.PrintedRequest,
    ): Response<ApiEnvelope<Any>>

    @POST("device/documents/{id}/lines/{lineNumber}/photo-url")
    suspend fun linePhotoUploadUrl(
        @Path("id") documentId: String,
        @Path("lineNumber") lineNumber: Int,
    ): Response<ApiEnvelope<DeviceDto.LinePhotoUploadUrlResult>>

    // --- Guided tasks (WMS addressing module) ---

    @POST("device/tasks")
    suspend fun taskStart(@Body request: DeviceDto.TaskStartRequest): Response<ApiEnvelope<DeviceDto.TaskResponse>>

    @GET("device/tasks/open")
    suspend fun taskOpen(): Response<ApiEnvelope<List<DeviceDto.TaskResponse>>>

    @GET("device/tasks/{id}")
    suspend fun taskGet(@Path("id") taskId: String): Response<ApiEnvelope<DeviceDto.TaskResponse>>

    @POST("device/tasks/{id}/actions")
    suspend fun taskAction(
        @Path("id") taskId: String,
        @Body request: DeviceDto.TaskActionRequest,
    ): Response<ApiEnvelope<DeviceDto.TaskResponse>>

    @POST("device/tasks/{id}/cancel")
    suspend fun taskCancel(
        @Path("id") taskId: String,
        @Body request: DeviceDto.TaskCancelRequest,
    ): Response<ApiEnvelope<DeviceDto.TaskResponse>>

    // --- Shift marks (timesheet module) ---

    @GET("device/shift")
    suspend fun shift(): Response<ApiEnvelope<DeviceDto.ShiftStatusResponse>>

    @POST("device/shift/start")
    suspend fun shiftStart(@Body request: DeviceDto.ShiftMarkRequest): Response<ApiEnvelope<DeviceDto.ShiftMarkResponse>>

    @POST("device/shift/end")
    suspend fun shiftEnd(@Body request: DeviceDto.ShiftMarkRequest): Response<ApiEnvelope<DeviceDto.ShiftMarkResponse>>

    // --- Courier pickup ---

    @POST("device/courier/scan")
    suspend fun courierScan(@Body request: DeviceDto.CourierScanRequest): Response<ApiEnvelope<DeviceDto.CourierScanResult>>

    @GET("device/courier/pickup")
    suspend fun courierPickup(): Response<ApiEnvelope<DeviceDto.CourierCurrentResult>>

    @DELETE("device/courier/pickup/items/{documentId}")
    suspend fun courierUndo(@Path("documentId") documentId: String): Response<ApiEnvelope<DeviceDto.CourierPickup>>

    @GET("device/courier/pickups")
    suspend fun courierPickups(@Query("status") status: String): Response<ApiEnvelope<DeviceDto.CourierPickupsResult>>

    @POST("device/courier/pickups/{id}/close")
    suspend fun courierClose(@Path("id") pickupId: String): Response<ApiEnvelope<DeviceDto.CourierPickup>>

    @POST("device/courier/pickups/{id}/handover")
    suspend fun courierHandover(
        @Path("id") pickupId: String,
        @Body request: DeviceDto.CourierHandoverRequest,
    ): Response<ApiEnvelope<DeviceDto.CourierHandoverResult>>

    /** The one non-envelope answer: raw PDF bytes. */
    @GET("device/courier/pickups/{id}/registry.pdf")
    suspend fun courierRegistryPdf(@Path("id") pickupId: String): Response<ResponseBody>

    // --- Diagnostics ---

    @POST("device/error-report")
    suspend fun errorReport(@Body request: DeviceDto.ErrorReportRequest): Response<Unit>

    @POST("device/debug-events")
    suspend fun debugEvents(@Body request: DeviceDto.DebugEventBatchRequest): Response<ApiEnvelope<DeviceDto.DebugEventBatchResult>>
}
