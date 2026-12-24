package ua.com.programmer.pick.data.repository

import com.google.gson.Gson
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import ua.com.programmer.pick.core.util.Clock
import ua.com.programmer.pick.data.local.database.entity.CourierPickupEntity
import ua.com.programmer.pick.data.remote.api.DeviceApiException
import ua.com.programmer.pick.data.remote.api.DeviceRestClient
import ua.com.programmer.pick.data.remote.dto.DeviceDto
import ua.com.programmer.pick.data.remote.transport.UserAuthState
import ua.com.programmer.pick.domain.model.CourierEvent
import ua.com.programmer.pick.domain.model.CourierPickupStatus
import ua.com.programmer.pick.domain.model.CourierResult
import java.io.IOException

/**
 * The queue's promises: nothing is lost to the network or a restart, order is
 * kept, a server refusal is final, and a replay the server has already applied
 * counts as done.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CourierRepositoryImplTest {

    private val dispatcher = UnconfinedTestDispatcher(TestCoroutineScheduler())
    private val dao = FakeCourierDao()

    private lateinit var client: DeviceRestClient
    private lateinit var online: MutableStateFlow<Boolean>
    private lateinit var authState: MutableStateFlow<UserAuthState>
    private var userId: String? = "courier-1"
    private var now = 1_000L

    /** What the fake server answers to a scan, and the codes it received. */
    private var onScan: (String) -> Result<DeviceDto.CourierScanResult> = { accepted(it) }
    private val sent = mutableListOf<Pair<String, Long>>()

    @Before
    fun setUp() {
        online = MutableStateFlow(true)
        authState = MutableStateFlow(UserAuthState.NotAuthenticated)
        client = mockk {
            coEvery { courierScan(any(), any()) } coAnswers {
                sent += firstArg<String>() to secondArg<Long>()
                onScan(firstArg())
            }
        }
    }

    private fun repository() = CourierRepositoryImpl(
        dao = dao,
        client = client,
        transport = mockk(relaxed = true) { every { userAuthState } returns authState },
        appPreferences = mockk {
            every { getDemoModeSync() } returns false
            every { currentUserId } answers { flowOf(userId) }
        },
        networkMonitor = mockk {
            every { isOnline } returns online
            every { isCurrentlyConnected() } answers { online.value }
        },
        gson = Gson(),
        clock = Clock { now },
        ioDispatcher = dispatcher,
    )

    private fun item(code: String, status: String = "ACTIVE") = DeviceDto.CourierPickupItem(
        documentId = "doc-$code", documentNumber = "РН-$code", trackingNumber = code, seats = 1, status = status,
    )

    private fun pickup(id: String, status: String, vararg items: DeviceDto.CourierPickupItem) =
        DeviceDto.CourierPickup(
            id = id, number = "20261224-1", status = status, shipments = items.size, items = items.toList(),
        )

    private fun accepted(code: String, result: String = "added") = Result.success(
        DeviceDto.CourierScanResult(result, item(code), pickup("p1", "OPEN", item(code)))
    )

    private val noNetwork = Result.failure<Nothing>(IOException("timeout"))

    private fun refusal(code: String?, status: Int?, message: String = "відмова") =
        Result.failure<Nothing>(DeviceApiException(code, message, status))

    private suspend fun pendingCodes() = dao.getAllPending().map { it.target }

    /** Collects the events of [repository] until the test ends. */
    private fun TestScope.eventsOf(repository: CourierRepositoryImpl): List<CourierEvent> {
        val events = mutableListOf<CourierEvent>()
        backgroundScope.launch(dispatcher) { repository.events.collect { events += it } }
        return events
    }

    @Test
    fun `an accepted scan leaves the queue and updates the registry`() = runTest(dispatcher) {
        val repository = repository()
        val events = eventsOf(repository)

        assertTrue(repository.scan(" 20450000000001 "))

        assertEquals(listOf("20450000000001" to 1_000L), sent)
        assertTrue(dao.operations.value.isEmpty())
        assertEquals("20450000000001", (events.single() as CourierEvent.Added).parcel.trackingNumber)
        assertEquals(listOf("20450000000001"), repository.pickups.first().single().parcels.map { it.trackingNumber })
    }

    @Test
    fun `the code is sent as scanned`() = runTest(dispatcher) {
        repository().scan("20450000000001/002")

        assertEquals("20450000000001/002", sent.single().first)
    }

    @Test
    fun `a network failure never drops a scan, however many attempts it takes`() = runTest(dispatcher) {
        onScan = { noNetwork }
        val repository = repository()
        repository.scan("1001")

        repeat(50) { assertFalse(repository.sendPending()) }

        assertEquals(listOf("1001"), pendingCodes())
        assertFalse(repository.operations.first().single().isRejected)

        onScan = { accepted(it) }
        assertTrue(repository.sendPending())
        assertTrue(dao.operations.value.isEmpty())
    }

    @Test
    fun `an expired session, an unlinked device, a 5xx and a proxy page are not refusals`() = runTest(dispatcher) {
        val repository = repository()
        listOf(
            refusal("UNAUTHORIZED", 401),
            refusal("DEVICE_NOT_APPROVED", 403),
            refusal("USER_INACTIVE", 403),
            refusal("INTERNAL_ERROR", 500),
            refusal(null, 404),
            refusal(null, 502),
        ).forEach { answer ->
            onScan = { answer }
            repository.scan("1001")
            assertFalse(repository.sendPending())
            assertEquals(listOf("1001"), pendingCodes())
        }
    }

    @Test
    fun `scans made offline go out in order with their own time once the network is back`() = runTest(dispatcher) {
        online.value = false
        onScan = { noNetwork }
        val repository = repository()
        repository.start()
        listOf("1003", "1001", "1002").forEach {
            now += 1_000
            repository.scan(it)
        }
        sent.clear()
        onScan = { accepted(it) }

        online.value = true

        assertEquals(listOf("1003" to 2_000L, "1001" to 3_000L, "1002" to 4_000L), sent)
        assertTrue(dao.operations.value.isEmpty())
    }

    @Test
    fun `a failure in the middle stops the pass so nothing overtakes`() = runTest(dispatcher) {
        onScan = { noNetwork }
        val repository = repository()
        listOf("1001", "1002", "1003").forEach { repository.scan(it) }
        sent.clear()
        onScan = { if (it == "1002") noNetwork else accepted(it) }

        assertFalse(repository.sendPending())

        assertEquals(listOf("1001", "1002"), sent.map { it.first })
        assertEquals(listOf("1002", "1003"), pendingCodes())
    }

    @Test
    fun `the queue survives a restart`() = runTest(dispatcher) {
        online.value = false
        onScan = { noNetwork }
        repository().run {
            scan("1001")
            now = 5_000L
            scan("1002")
        }
        sent.clear()
        onScan = { accepted(it) }

        val restarted = repository()
        assertEquals(listOf("1001", "1002"), restarted.operations.first().map { it.target })
        restarted.start()
        online.value = true

        assertEquals(listOf("1001" to 1_000L, "1002" to 5_000L), sent)
        assertTrue(dao.operations.value.isEmpty())
    }

    @Test
    fun `a server refusal is final, stays in the list and does not block the rest`() = runTest(dispatcher) {
        onScan = { noNetwork }
        val repository = repository()
        val events = eventsOf(repository)
        repository.scan("1001")
        repository.scan("1002")
        sent.clear()
        onScan = { if (it == "1001") refusal("TTN_NOT_FOUND", 404, "ТТН 1001 не знайдено") else accepted(it) }

        assertTrue(repository.sendPending())
        assertTrue(repository.sendPending())

        assertEquals(listOf("1001", "1002"), sent.map { it.first })
        val left = repository.operations.first().single()
        assertTrue(left.isRejected)
        assertEquals("ТТН 1001 не знайдено", left.errorMessage)
        assertEquals("ТТН 1001 не знайдено", (events.first() as CourierEvent.Refused).message)

        repository.dismissOperation(left.seq)
        assertTrue(repository.operations.first().isEmpty())
    }

    @Test
    fun `a rescan after a refusal replaces it`() = runTest(dispatcher) {
        val repository = repository()
        onScan = { refusal("TTN_NOT_READY", 409) }
        repository.scan("1001")
        onScan = { accepted(it) }

        repository.scan("1001")

        assertTrue(dao.operations.value.isEmpty())
    }

    @Test
    fun `a replay the server already applied counts as done`() = runTest(dispatcher) {
        // The first answer was lost on the way back.
        onScan = { noNetwork }
        val repository = repository()
        val events = eventsOf(repository)
        repository.scan("1001")
        onScan = { accepted(it, "already_in_pickup") }

        assertTrue(repository.sendPending())

        assertTrue(dao.operations.value.isEmpty())
        assertEquals(CourierEvent.AlreadyInPickup("1001"), events.single())
        assertEquals(1, repository.pickups.first().single().parcels.size)
    }

    @Test
    fun `the same waybill is not queued twice`() = runTest(dispatcher) {
        val repository = repository()
        repository.scan("2045 0001")
        online.value = false
        onScan = { noNetwork }

        assertFalse("already in the cached registry", repository.scan("20450001"))
        assertTrue(repository.scan("20450002"))
        assertFalse("already waiting", repository.scan("2045-0002"))

        assertEquals(listOf("20450002"), pendingCodes())
    }

    @Test
    fun `the registry does not close while a scan waits`() = runTest(dispatcher) {
        onScan = { noNetwork }
        coEvery { client.courierClose("p1") } returns Result.success(pickup("p1", "CLOSED", item("1001")))
        val repository = repository()
        repository.scan("1001")

        assertEquals(CourierResult.UnsentScans, repository.close("p1"))
        coVerify(exactly = 0) { client.courierClose(any()) }

        onScan = { accepted(it) }
        repository.sendPending()
        assertTrue(repository.close("p1") is CourierResult.Success)
        assertEquals(CourierPickupStatus.CLOSED, repository.pickups.first().single().status)
    }

    @Test
    fun `an offline hand-over survives a restart and reports the skipped parcels`() = runTest(dispatcher) {
        dao.upsertPickups(
            listOf(pickup("p1", "CLOSED", item("1"), item("2"))).map {
                CourierPickupEntity(
                    it.id, "courier-1", it.status, Gson().toJson(it),
                )
            }
        )
        coEvery { client.courierHandover("p1", 1_000L) } returns noNetwork
        repository().run {
            handOver("p1")
            handOver("p1")
        }
        assertEquals(listOf("p1"), pendingCodes())
        now = 9_000L
        coEvery { client.courierHandover("p1", 1_000L) } returns Result.success(
            DeviceDto.CourierHandoverResult(
                pickup = pickup("p1", "HANDED_OVER", item("1", "HANDED_OVER"), item("2", "SKIPPED")),
                skipped = listOf(item("2", "SKIPPED")),
            )
        )

        val restarted = repository()
        assertTrue(restarted.sendPending())

        val left = restarted.pickups.first().single()
        assertEquals(CourierPickupStatus.HANDED_OVER, left.status)
        assertEquals(listOf("2"), left.skipped.map { it.trackingNumber })
        assertTrue(dao.operations.value.isEmpty())
    }

    @Test
    fun `one courier's queue is not sent under another`() = runTest(dispatcher) {
        onScan = { noNetwork }
        repository().scan("1001")
        sent.clear()
        userId = "courier-2"
        onScan = { accepted(it) }

        assertTrue(repository().sendPending())

        assertTrue(sent.isEmpty())
        assertEquals(listOf("1001"), pendingCodes())
    }

    @Test
    fun `refresh replaces the active registries and keeps the cache when unreachable`() = runTest(dispatcher) {
        val repository = repository()
        repository.scan("1001")
        coEvery { client.courierPickup() } returns noNetwork
        repository.refresh()
        assertEquals("p1", repository.pickups.first().single().id)

        coEvery { client.courierPickup() } returns Result.success(DeviceDto.CourierCurrentResult(null))
        coEvery { client.courierPickups("CLOSED") } returns
            Result.success(DeviceDto.CourierPickupsResult(listOf(pickup("p2", "CLOSED", item("5")))))
        repository.refresh()
        assertEquals("p2", repository.pickups.first().single().id)
    }
}
