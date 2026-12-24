package ua.com.programmer.pick.presentation.courier

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import ua.com.programmer.pick.R
import ua.com.programmer.pick.core.scanner.BarcodeFormat
import ua.com.programmer.pick.core.scanner.BarcodeService
import ua.com.programmer.pick.core.scanner.ScannedBarcode
import ua.com.programmer.pick.core.util.NoticeAlert
import ua.com.programmer.pick.domain.model.CourierEvent
import ua.com.programmer.pick.domain.model.CourierOperation
import ua.com.programmer.pick.domain.model.CourierOperationType
import ua.com.programmer.pick.domain.model.CourierPickup
import ua.com.programmer.pick.domain.model.CourierPickupStatus
import ua.com.programmer.pick.domain.repository.CourierRepository

@OptIn(ExperimentalCoroutinesApi::class)
class CourierViewModelTest {

    private val scans = MutableSharedFlow<ScannedBarcode>(extraBufferCapacity = 4)
    private val events = MutableSharedFlow<CourierEvent>(extraBufferCapacity = 4)
    private val pickups = MutableStateFlow<List<CourierPickup>>(emptyList())
    private val operations = MutableStateFlow<List<CourierOperation>>(emptyList())
    private val online = MutableStateFlow(true)
    private val alert = mockk<NoticeAlert>(relaxed = true)
    private lateinit var repository: CourierRepository
    private lateinit var viewModel: CourierViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        repository = mockk(relaxed = true) {
            every { this@mockk.events } returns this@CourierViewModelTest.events
            every { this@mockk.pickups } returns this@CourierViewModelTest.pickups
            every { this@mockk.operations } returns this@CourierViewModelTest.operations
            coEvery { scan(any()) } returns true
        }
        viewModel = CourierViewModel(
            repository = repository,
            barcodeService = mockk<BarcodeService>(relaxed = true) {
                every { scannedBarcodes } returns scans
                every { isCameraScannerAvailable } returns MutableStateFlow(false)
            },
            alert = alert,
            pdfStore = mockk(relaxed = true),
            networkMonitor = mockk { every { isOnline } returns online },
        )
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun barcode(value: String) =
        ScannedBarcode(rawValue = value, format = BarcodeFormat.CODE_128, gs1Data = null)

    private fun operation(rejected: Boolean = false) =
        CourierOperation(1, CourierOperationType.SCAN, "1001", 0, rejected, "відмова".takeIf { rejected })

    private fun open(shipments: Int) =
        CourierPickup("p1", "20261224-1", CourierPickupStatus.OPEN, 0, shipments, shipments, 1.0, emptyList())

    @Test
    fun `only the visible screen takes scans`() = runTest {
        scans.emit(barcode("1001"))
        coVerify(exactly = 0) { repository.scan(any()) }

        viewModel.setScreenActive(true)
        scans.emit(barcode("1002"))
        viewModel.setScreenActive(false)
        scans.emit(barcode("1003"))

        coVerify(exactly = 1) { repository.scan("1002") }
        coVerify(exactly = 1) { repository.scan(any()) }
    }

    @Test
    fun `a refusal is shown verbatim with a sound`() = runTest {
        events.emit(CourierEvent.Refused(operation(rejected = true), "ТТН 1001 не знайдено на складі"))

        val notice = viewModel.uiState.value.notice!!
        assertTrue(notice.isError)
        assertEquals("ТТН 1001 не знайдено на складі", notice.serverText)
        verify(exactly = 1) { alert.play() }
    }

    @Test
    fun `a scan already made says so`() = runTest {
        coEvery { repository.scan("1001") } returns false
        viewModel.setScreenActive(true)

        scans.emit(barcode("1001"))
        viewModel.setScreenActive(false)

        assertEquals(R.string.courier_already_scanned_fmt, viewModel.uiState.value.notice?.resId)
    }

    @Test
    fun `the registry closes only online, with parcels and nothing unsent`() = runTest {
        assertFalse(viewModel.uiState.value.canClose)
        pickups.value = listOf(open(shipments = 1))
        assertTrue(viewModel.uiState.value.canClose)

        operations.value = listOf(operation())
        assertFalse(viewModel.uiState.value.canClose)
        operations.value = listOf(operation(rejected = true))
        assertTrue(viewModel.uiState.value.canClose)

        online.value = false
        assertFalse(viewModel.uiState.value.canClose)
    }
}
