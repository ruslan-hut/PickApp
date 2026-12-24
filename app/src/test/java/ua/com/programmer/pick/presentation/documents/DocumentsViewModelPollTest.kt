package ua.com.programmer.pick.presentation.documents

import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import ua.com.programmer.pick.data.sync.SyncOrchestrator
import ua.com.programmer.pick.data.sync.SyncState
import ua.com.programmer.pick.domain.model.AvailableDocumentType
import ua.com.programmer.pick.domain.repository.DocumentRepository

/**
 * T76b54084: with no lock held nothing polled, so a document another worker
 * took stayed on the list as free. The list's poll tick asks for a delta sync
 * at the active-poll cadence; the stale guard keeps it from stacking.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DocumentsViewModelPollTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(mainDispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `a poll tick asks for a delta sync unless one just completed`() = runTest {
        val orchestrator = mockk<SyncOrchestrator>(relaxed = true) {
            every { syncState } returns MutableStateFlow(SyncState(isUserAuthenticated = true))
        }
        val vm = DocumentsViewModel(
            documentRepository = mockk(relaxed = true),
            syncOrchestrator = orchestrator,
            appPreferences = mockk(relaxed = true) { every { selectedDocumentType } returns flowOf(null) },
            documentTypeConfigProvider = mockk(relaxed = true) { every { configs } returns flowOf(emptyMap()) },
            networkMonitor = mockk { every { isOnline } returns flowOf(true) },
        )

        vm.pollDocuments()

        coVerify(exactly = 1) { orchestrator.requestDeltaSyncIfStale(DocumentsViewModel.LIST_POLL_SKIP_IF_FRESH_MS) }
    }

    private fun viewModel(types: Map<String, AvailableDocumentType>, repository: DocumentRepository) =
        DocumentsViewModel(
            documentRepository = repository,
            syncOrchestrator = mockk(relaxed = true) {
                every { syncState } returns MutableStateFlow(SyncState(isUserAuthenticated = true))
            },
            appPreferences = mockk(relaxed = true) { every { selectedDocumentType } returns flowOf(null) },
            documentTypeConfigProvider = mockk(relaxed = true) { every { configs } returns flowOf(types) },
            networkMonitor = mockk { every { isOnline } returns flowOf(true) },
        )

    @Test
    fun `a worker without document types sees the whole list and is not sent to pick one`() = runTest {
        val repository = mockk<DocumentRepository>(relaxed = true)

        val vm = viewModel(emptyMap(), repository)

        verify(exactly = 1) { repository.getAllDocuments() }
        assertNull(withTimeoutOrNull(100) { vm.selectDocumentType.first() })
    }

    @Test
    fun `a worker with types and none selected is sent to pick one`() = runTest {
        val vm = viewModel(mapOf("T" to mockk(relaxed = true)), mockk(relaxed = true))

        assertNotNull(withTimeoutOrNull(100) { vm.selectDocumentType.first() })
    }
}
