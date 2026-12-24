package ua.com.programmer.pick.presentation.auth

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import ua.com.programmer.pick.core.util.Result
import ua.com.programmer.pick.domain.model.LoginRefusedException
import ua.com.programmer.pick.domain.repository.UserRepository
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelErrorTest {

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun errorFor(exception: Throwable): String? {
        val repository = mockk<UserRepository>(relaxed = true) {
            coEvery { login(any(), any()) } returns Result.Error(exception, exception.message)
        }
        val viewModel = LoginViewModel(
            userRepository = repository,
            networkMonitor = mockk { every { isOnline } returns flowOf(true) },
            appPreferences = mockk(relaxed = true) {
                every { deviceId } returns flowOf("device-1")
                every { lastLogin } returns flowOf(null)
            },
            barcodeService = mockk(relaxed = true) { every { scannedBarcodes } returns MutableSharedFlow() },
        )
        viewModel.login("user", "secret")
        return viewModel.uiState.value.errorMessage
    }

    @Test
    fun `a failure without a server code never shows the exception text`() {
        assertEquals(
            LoginViewModel.ERROR_SERVER_UNREACHABLE,
            errorFor(IOException("Failed to connect to /10.0.0.1:443")),
        )
    }

    @Test
    fun `an unknown refusal keeps the server's wording`() {
        assertEquals("Робочий день закрито", errorFor(LoginRefusedException("DAY_CLOSED", "Робочий день закрито")))
    }

    @Test
    fun `a known refusal becomes a key`() {
        assertEquals(
            LoginViewModel.ERROR_INVALID_CREDENTIALS,
            errorFor(LoginRefusedException(LoginRefusedException.INVALID_CREDENTIALS, "invalid login")),
        )
    }
}
