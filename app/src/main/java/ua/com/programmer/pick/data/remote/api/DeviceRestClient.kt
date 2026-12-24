package ua.com.programmer.pick.data.remote.api

import android.os.Build
import com.google.gson.Gson
import retrofit2.Response
import ua.com.programmer.pick.BuildConfig
import ua.com.programmer.pick.core.Constants
import ua.com.programmer.pick.core.util.AppLog
import ua.com.programmer.pick.data.local.preferences.AppPreferences
import ua.com.programmer.pick.data.remote.dto.ApiEnvelope
import ua.com.programmer.pick.data.remote.dto.ApiError
import ua.com.programmer.pick.data.remote.dto.DeviceDto
import ua.com.programmer.pick.data.session.SessionGuard
import ua.com.programmer.pick.domain.model.DeviceNotLinkedException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thrown for a non-2xx response or an error envelope. [code] carries the
 * backend error code so callers can branch on the document write-path codes
 * (LOCK_LOST / WRONG_STATE) that drive lock-loss recovery. [httpStatus] is null
 * when the answer was not an HTTP error.
 */
class DeviceApiException(
    val code: String?,
    message: String,
    val httpStatus: Int? = null,
) : Exception(message)

/**
 * Coroutine wrapper over [DeviceApi]: unwraps the [ApiEnvelope] to a [Result],
 * stores the JWT pair on login/refresh, and transparently refreshes once on a
 * 401 before retrying. This is the REST-operations core the RestTransport
 * delegates to; it holds no per-connection state and is independent of the
 * transport layer.
 */
@Singleton
class DeviceRestClient @Inject constructor(
    private val deviceApi: DeviceApi,
    private val appPreferences: AppPreferences,
    private val gson: Gson,
    private val sessionGuard: SessionGuard,
) {
    private companion object {
        const val TAG = "DeviceRestClient"
        const val HTTP_UNAUTHORIZED = 401
    }

    private val _authLost = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * The server refused to renew the session (401 on refresh: the worker was
     * deactivated, the refresh token expired, or the device now belongs to
     * another tenant). The transport drops its authenticated state, which sends
     * the worker back to login. A device-unlink verdict goes to [SessionGuard]
     * instead.
     */
    val authLost: SharedFlow<Unit> = _authLost.asSharedFlow()

    // --- Auth ---

    suspend fun login(login: String, password: String): Result<DeviceDto.LoginResponse> {
        val request = DeviceDto.LoginRequest(
            appToken = Constants.Network.APP_TOKEN,
            deviceId = appPreferences.getDeviceIdSync(),
            login = login,
            password = password,
            appVersion = BuildConfig.VERSION_NAME,
        )
        // No refresh-retry: there is no session yet.
        val result = envelopeCall(allowRefresh = false) { deviceApi.login(request) }
        result.getOrNull()?.let { appPreferences.setTokensSync(it.accessToken, it.refreshToken) }
        return result
    }

    /** Exchanges the stored refresh token for a fresh access/refresh pair. */
    suspend fun refresh(): Result<DeviceDto.RefreshResponse> {
        val token = appPreferences.getRefreshTokenSync()
            ?: return Result.failure(DeviceApiException(null, "no refresh token"))
        val result = envelopeCall(allowRefresh = false) { deviceApi.refresh(DeviceDto.RefreshRequest(token)) }
        result.getOrNull()?.let { appPreferences.setTokensSync(it.accessToken, it.refreshToken) }
        return result
    }

    // --- Device linking (no session yet, so never a refresh-retry) ---

    suspend fun pairing(): Result<DeviceDto.PairingResponse> {
        val request = DeviceDto.PairingRequest(
            appToken = Constants.Network.APP_TOKEN,
            deviceId = appPreferences.getDeviceIdSync(),
            appVersion = BuildConfig.VERSION_NAME,
            model = deviceModel(),
        )
        return envelopeCall(allowRefresh = false) { deviceApi.pairing(request) }
    }

    suspend fun enroll(token: String): Result<DeviceDto.EnrollResponse> {
        val request = DeviceDto.EnrollRequest(
            appToken = Constants.Network.APP_TOKEN,
            deviceId = appPreferences.getDeviceIdSync(),
            token = token,
            appVersion = BuildConfig.VERSION_NAME,
            model = deviceModel(),
        )
        return envelopeCall(allowRefresh = false) { deviceApi.enroll(request) }
    }

    /** "Zebra TC21" — shown to the tenant admin next to the linked device. */
    private fun deviceModel(): String =
        listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }.joinToString(" ")

    // --- Sync ---

    suspend fun sync(
        entityTypes: List<String>,
        appliedCursors: Map<String, String>? = null,
        full: Boolean = false,
        documentType: String? = null,
    ): Result<DeviceDto.SyncResponse> = envelopeCall {
        deviceApi.sync(DeviceDto.SyncRequest(entityTypes, appliedCursors, documentType), if (full) 1 else null)
    }

    suspend fun listDocuments(documentType: String? = null): Result<DeviceDto.SyncResponse> =
        envelopeCall { deviceApi.listDocuments(documentType) }

    suspend fun documentProducts(documentId: String): Result<DeviceDto.SyncResponse> =
        envelopeCall { deviceApi.documentProducts(documentId) }

    // --- Stage operations ---

    suspend fun stageLock(documentId: String, stage: String): Result<DeviceDto.StageLockResult> =
        envelopeCall { deviceApi.stageLock(documentId, DeviceDto.StageRequest(stage)) }

    suspend fun stageUnlock(documentId: String, stage: String): Result<DeviceDto.StageLockResult> =
        envelopeCall { deviceApi.stageUnlock(documentId, DeviceDto.StageRequest(stage)) }

    suspend fun stagePause(documentId: String, stage: String): Result<DeviceDto.StageLockResult> =
        envelopeCall { deviceApi.stagePause(documentId, DeviceDto.StageRequest(stage)) }

    suspend fun stageComplete(documentId: String, stage: String): Result<DeviceDto.StageCompleteResult> =
        envelopeCall { deviceApi.stageComplete(documentId, DeviceDto.StageRequest(stage)) }

    suspend fun updateDocument(
        documentId: String,
        lines: List<DeviceDto.DocumentLineUpdate>,
    ): Result<DeviceDto.DocumentUpdateResult> =
        envelopeCall { deviceApi.updateDocument(documentId, DeviceDto.UpdateRequest(lines)) }

    // --- Boxes ---

    suspend fun queueNew(after: String?): Result<DeviceDto.QueueNewResult> =
        envelopeCall { deviceApi.queueNew(after) }

    suspend fun parkReasons(): Result<DeviceDto.ParkReasonsResult> =
        envelopeCall { deviceApi.parkReasons() }

    suspend fun parkDocument(documentId: String, reasonId: String, note: String?): Result<DeviceDto.ParkResult> =
        envelopeCall { deviceApi.parkDocument(documentId, DeviceDto.ParkRequest(reasonId, note)) }

    suspend fun resumeDocument(documentId: String): Result<DeviceDto.ParkResult> =
        envelopeCall { deviceApi.resumeDocument(documentId) }

    suspend fun boxAdd(documentId: String, barcode: String, weight: Int): Result<DeviceDto.BoxAddResult> =
        envelopeCall { deviceApi.boxAdd(documentId, DeviceDto.BoxAddRequest(barcode, weight)) }

    suspend fun boxRemove(documentId: String, boxNumber: Int): Result<DeviceDto.BoxRemoveResult> =
        envelopeCall { deviceApi.boxRemove(documentId, boxNumber) }

    // --- Lookups / signed URLs ---

    suspend fun productLookup(barcode: String): Result<DeviceDto.ProductLookupResult> =
        envelopeCall { deviceApi.productLookup(barcode) }

    suspend fun boxLookup(barcode: String): Result<DeviceDto.BoxLookupResult> =
        envelopeCall { deviceApi.boxLookup(barcode) }

    suspend fun shipmentLabel(documentId: String): Result<DeviceDto.ShipmentLabelResult> =
        envelopeCall { deviceApi.shipmentLabel(documentId) }

    suspend fun shipmentTrack(documentId: String): Result<DeviceDto.ShipmentTrackResult> =
        envelopeCall { deviceApi.shipmentTrack(documentId) }

    suspend fun printers(): Result<DeviceDto.PrintersResult> =
        envelopeCall { deviceApi.printers() }

    /** Picks the terminal's label printer; an empty id clears the pick. */
    suspend fun selectPrinter(printerId: String): Result<DeviceDto.SelectPrinterResult> =
        envelopeCall { deviceApi.selectPrinter(DeviceDto.SelectPrinterRequest(printerId)) }

    suspend fun shipmentPrintJob(documentId: String, seats: List<Int>?): Result<DeviceDto.PrintJobResult> =
        envelopeCall { deviceApi.shipmentPrintJob(documentId, DeviceDto.PrintJobRequest(seats)) }

    suspend fun shipmentPrinted(documentId: String, report: DeviceDto.PrintedRequest): Result<Any> =
        envelopeCall { deviceApi.shipmentPrinted(documentId, report) }

    suspend fun linePhotoUploadUrl(documentId: String, lineNumber: Int): Result<DeviceDto.LinePhotoUploadUrlResult> =
        envelopeCall { deviceApi.linePhotoUploadUrl(documentId, lineNumber) }

    // --- Guided tasks ---

    suspend fun taskStart(type: String?, documentId: String?): Result<DeviceDto.TaskResponse> =
        envelopeCall { deviceApi.taskStart(DeviceDto.TaskStartRequest(type, documentId)) }

    suspend fun taskOpen(): Result<List<DeviceDto.TaskResponse>> =
        envelopeCall { deviceApi.taskOpen() }

    suspend fun taskGet(taskId: String): Result<DeviceDto.TaskResponse> =
        envelopeCall { deviceApi.taskGet(taskId) }

    suspend fun taskAction(
        taskId: String,
        request: DeviceDto.TaskActionRequest,
    ): Result<DeviceDto.TaskResponse> = envelopeCall { deviceApi.taskAction(taskId, request) }

    suspend fun taskCancel(taskId: String, operationId: String?): Result<DeviceDto.TaskResponse> =
        envelopeCall { deviceApi.taskCancel(taskId, DeviceDto.TaskCancelRequest(operationId)) }

    // --- Shift marks ---

    suspend fun shift(): Result<DeviceDto.ShiftStatusResponse> =
        envelopeCall { deviceApi.shift() }

    suspend fun shiftStart(request: DeviceDto.ShiftMarkRequest): Result<DeviceDto.ShiftMarkResponse> =
        envelopeCall { deviceApi.shiftStart(request) }

    suspend fun shiftEnd(request: DeviceDto.ShiftMarkRequest): Result<DeviceDto.ShiftMarkResponse> =
        envelopeCall { deviceApi.shiftEnd(request) }

    // --- Courier pickup ---

    suspend fun courierScan(trackingNumber: String, clientTs: Long): Result<DeviceDto.CourierScanResult> =
        envelopeCall { deviceApi.courierScan(DeviceDto.CourierScanRequest(trackingNumber, clientTs)) }

    suspend fun courierPickup(): Result<DeviceDto.CourierCurrentResult> =
        envelopeCall { deviceApi.courierPickup() }

    suspend fun courierUndo(documentId: String): Result<DeviceDto.CourierPickup> =
        envelopeCall { deviceApi.courierUndo(documentId) }

    suspend fun courierPickups(status: String): Result<DeviceDto.CourierPickupsResult> =
        envelopeCall { deviceApi.courierPickups(status) }

    suspend fun courierClose(pickupId: String): Result<DeviceDto.CourierPickup> =
        envelopeCall { deviceApi.courierClose(pickupId) }

    suspend fun courierHandover(pickupId: String, clientTs: Long): Result<DeviceDto.CourierHandoverResult> =
        envelopeCall { deviceApi.courierHandover(pickupId, DeviceDto.CourierHandoverRequest(clientTs)) }

    suspend fun courierRegistryPdf(pickupId: String): Result<ByteArray> = try {
        val response = refreshingCall { deviceApi.courierRegistryPdf(pickupId) }
        val body = response.body()
        when {
            !response.isSuccessful -> httpFailure(response, reportUnlinked = true)
            body == null -> Result.failure(DeviceApiException(null, "empty response body"))
            else -> Result.success(body.use { it.bytes() })
        }
    } catch (e: Exception) {
        AppLog.e(TAG, "registry pdf failed: ${e.message}", e)
        Result.failure(e)
    }

    // --- Diagnostics ---

    /** Fire-and-forget; the backend replies 204. */
    suspend fun errorReport(request: DeviceDto.ErrorReportRequest): Result<Unit> = try {
        val response = deviceApi.errorReport(request)
        if (response.isSuccessful) Result.success(Unit)
        else Result.failure(DeviceApiException(null, "HTTP ${response.code()}"))
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun debugEvents(request: DeviceDto.DebugEventBatchRequest): Result<DeviceDto.DebugEventBatchResult> =
        envelopeCall { deviceApi.debugEvents(request) }

    // --- Internal ---

    private fun reportIfUnlinked(code: String) {
        if (code in DeviceNotLinkedException.CODES) sessionGuard.reportUnlinked(code)
    }

    /**
     * A refresh the server answered with a verdict. Network failures (no
     * [DeviceApiException]) and a missing refresh token (no code) leave the
     * session alone — the next poll tries again.
     */
    private fun onRefreshRefused(error: Throwable?) {
        val code = (error as? DeviceApiException)?.code ?: return
        if (code in DeviceNotLinkedException.CODES) {
            sessionGuard.reportUnlinked(code)
        } else {
            AppLog.w(TAG, "refresh refused ($code): session lost")
            _authLost.tryEmit(Unit)
        }
    }

    /** Executes [block], refreshing the token once on a 401 and retrying. */
    private suspend fun <R> refreshingCall(block: suspend () -> Response<R>): Response<R> {
        val response = block()
        if (response.code() != HTTP_UNAUTHORIZED) return response
        val refreshed = refresh()
        if (refreshed.isSuccess) return block()
        onRefreshRefused(refreshed.exceptionOrNull())
        return response
    }

    private fun <T> httpFailure(response: Response<*>, reportUnlinked: Boolean): Result<T> {
        val err = parseError(response)
        // Only calls of a live session report: login and the linking
        // endpoints answer these codes by design and route on them.
        if (reportUnlinked) err?.code?.let(::reportIfUnlinked)
        return Result.failure(
            DeviceApiException(err?.code, err?.message ?: "HTTP ${response.code()}", response.code())
        )
    }

    /**
     * Unwraps the envelope of [block]'s answer: `status=ok` with non-null data →
     * success; an HTTP error or error envelope → failure carrying the code.
     * With [allowRefresh] an expired token is renewed once first.
     */
    private suspend fun <T> envelopeCall(
        allowRefresh: Boolean = true,
        block: suspend () -> Response<ApiEnvelope<T>>,
    ): Result<T> = try {
        val response = if (allowRefresh) refreshingCall(block) else block()
        if (!response.isSuccessful) {
            httpFailure(response, reportUnlinked = allowRefresh)
        } else {
            val body = response.body()
            when {
                body == null -> Result.failure(DeviceApiException(null, "empty response body"))
                !body.isOk || body.data == null ->
                    Result.failure(DeviceApiException(body.error?.code, body.error?.message ?: "request failed"))
                else -> Result.success(body.data)
            }
        }
    } catch (e: Exception) {
        AppLog.e(TAG, "request failed: ${e.message}", e)
        Result.failure(e)
    }

    /** Parses the `{status:error, error:{code,message}}` body of a non-2xx response. */
    private fun parseError(response: Response<*>): ApiError? = try {
        response.errorBody()?.string()?.let { gson.fromJson(it, ApiEnvelope::class.java).error }
    } catch (e: Exception) {
        null
    }
}
