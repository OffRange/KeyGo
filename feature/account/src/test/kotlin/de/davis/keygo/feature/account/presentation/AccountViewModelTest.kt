package de.davis.keygo.feature.account.presentation

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import de.davis.keygo.core.sync.FakeServerLinkRepository
import de.davis.keygo.core.sync.FakeSyncRepository
import de.davis.keygo.core.sync.domain.model.Device
import de.davis.keygo.core.sync.domain.model.NetworkFailure
import de.davis.keygo.core.sync.domain.model.ServerLink
import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.core.util.Result
import de.davis.keygo.feature.account.presentation.models.AccountEvent
import de.davis.keygo.feature.account.presentation.models.AccountUiEvent
import de.davis.keygo.feature.account.presentation.models.DeleteAccountDialogState
import de.davis.keygo.feature.account.presentation.models.DevicesSummary
import de.davis.keygo.feature.account.presentation.models.LogoutDialogState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AccountViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val repository = FakeServerLinkRepository()
    private val syncRepository = FakeSyncRepository(repository)

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = AccountViewModel(syncRepository, repository)

    @Test
    fun `scan invite asks for the camera before opening the scanner`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnScanInviteClicked)
        assertTrue(vm.uiState.value.requestingCameraPermission)

        vm.onEvent(AccountUiEvent.OnCameraGranted)

        assertFalse(vm.uiState.value.requestingCameraPermission)
        assertEquals(AccountEvent.NavigateToConnectServer(scanInvite = true), vm.event.first())
    }

    @Test
    fun `a denied camera stays on the account screen`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnScanInviteClicked)
        vm.onEvent(AccountUiEvent.OnCameraDenied)
        // A grant without a pending request opens nothing.
        vm.onEvent(AccountUiEvent.OnCameraGranted)
        vm.onEvent(AccountUiEvent.OnBackClicked)

        assertFalse(vm.uiState.value.requestingCameraPermission)
        assertEquals(AccountEvent.NavigateBack, vm.event.first())
    }

    @Test
    fun `without a link the state is none`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        assertEquals(ServerLink.None, vm.uiState.value.link)
    }

    @Test
    fun `a new link is shown as connected`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        val link = ServerLink.Connected(UUID.randomUUID(), "https://vault.example.org/", "ada")
        repository.link.value = link

        assertEquals(link, vm.uiState.value.link)
    }

    @Test
    fun `a removed link switches back to none`() = runTest(dispatcher) {
        repository.link.value =
            ServerLink.Connected(UUID.randomUUID(), "https://vault.example.org/", "ada")
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)
        assertIs<ServerLink.Connected>(vm.uiState.value.link)

        repository.link.value = ServerLink.None

        assertEquals(ServerLink.None, vm.uiState.value.link)
    }

    @Test
    fun `logout asks for confirmation first`() = runTest(dispatcher) {
        repository.link.value = connected
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnLogoutClicked)

        assertEquals(LogoutDialogState.Confirming, vm.uiState.value.logoutDialog)
        assertEquals(0, syncRepository.logouts)
    }

    @Test
    fun `dismissing the confirmation keeps the link`() = runTest(dispatcher) {
        repository.link.value = connected
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnLogoutClicked)
        vm.onEvent(AccountUiEvent.OnLogoutDismissed)

        assertEquals(LogoutDialogState.Hidden, vm.uiState.value.logoutDialog)
        assertEquals(connected, repository.link.value)
    }

    @Test
    fun `confirming logs out and closes the dialog`() = runTest(dispatcher) {
        repository.link.value = connected
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnLogoutClicked)
        vm.onEvent(AccountUiEvent.OnLogoutConfirmed)

        assertEquals(LogoutDialogState.Hidden, vm.uiState.value.logoutDialog)
        assertEquals(ServerLink.None, repository.link.value)
    }

    @Test
    fun `an unreachable server still counts as logged out`() = runTest(dispatcher) {
        repository.link.value = connected
        syncRepository.logoutResult = Result.Failure(SyncError.Network(NetworkFailure.Timeout))
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnLogoutClicked)
        vm.onEvent(AccountUiEvent.OnLogoutConfirmed)

        assertEquals(LogoutDialogState.Hidden, vm.uiState.value.logoutDialog)
    }

    @Test
    fun `a session that could not be cleared shows the failure`() = runTest(dispatcher) {
        repository.link.value = connected
        syncRepository.logoutClearsLink = false
        syncRepository.logoutResult = Result.Failure(SyncError.Internal("store refused"))
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnLogoutClicked)
        vm.onEvent(AccountUiEvent.OnLogoutConfirmed)

        assertEquals(LogoutDialogState.Failed, vm.uiState.value.logoutDialog)
    }

    @Test
    fun `logging out cannot be dismissed or started twice`() = runTest(dispatcher) {
        repository.link.value = connected
        val gate = CompletableDeferred<Unit>()
        syncRepository.logoutGate = gate
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnLogoutClicked)
        vm.onEvent(AccountUiEvent.OnLogoutConfirmed)
        vm.onEvent(AccountUiEvent.OnLogoutConfirmed)
        vm.onEvent(AccountUiEvent.OnLogoutDismissed)

        assertEquals(LogoutDialogState.LoggingOut, vm.uiState.value.logoutDialog)
        gate.complete(Unit)
        assertEquals(1, syncRepository.logouts)
        assertEquals(LogoutDialogState.Hidden, vm.uiState.value.logoutDialog)
    }

    @Test
    fun `a connected account shows its device and sign-in count`() = runTest(dispatcher) {
        repository.link.value = connected
        syncRepository.devices = Result.Success(
            listOf(device(), device(), device(loggedIn = false)),
        )
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        assertEquals(
            DevicesSummary.Loaded(total = 3, signedIn = 2),
            vm.uiState.value.devices,
        )
    }

    @Test
    fun `a failed device fetch is reported as failed`() = runTest(dispatcher) {
        repository.link.value = connected
        syncRepository.devices = Result.Failure(SyncError.Network(NetworkFailure.Timeout))
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        assertEquals(DevicesSummary.Failed, vm.uiState.value.devices)
    }

    @Test
    fun `the link shows before the device count arrives`() = runTest(dispatcher) {
        repository.link.value = connected
        syncRepository.devices = Result.Success(listOf(device(), device()))
        val gate = CompletableDeferred<Unit>()
        syncRepository.gate = gate
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        assertEquals(connected, vm.uiState.value.link)
        assertEquals(DevicesSummary.Loading, vm.uiState.value.devices)

        gate.complete(Unit)
        assertEquals(
            DevicesSummary.Loaded(total = 2, signedIn = 2),
            vm.uiState.value.devices,
        )
    }

    @Test
    fun `delete account asks for the password first`() = runTest(dispatcher) {
        repository.link.value = connected
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnDeleteAccountClicked)

        assertEquals(DeleteAccountDialogState.Confirming(), vm.uiState.value.deleteAccountDialog)
        assertEquals(emptyList(), syncRepository.deleteAccountPasswords)
    }

    @Test
    fun `confirming deletes with the typed password and clears the field`() =
        runTest(dispatcher) {
            repository.link.value = connected
            val vm = viewModel()
            vm.uiState.launchIn(backgroundScope)

            vm.onEvent(AccountUiEvent.OnDeleteAccountClicked)
            vm.deleteAccountPassword.setTextAndPlaceCursorAtEnd("hunter2")
            vm.onEvent(AccountUiEvent.OnDeleteAccountConfirmed)

            assertEquals(listOf("hunter2"), syncRepository.deleteAccountPasswords)
            assertEquals("", vm.deleteAccountPassword.text.toString())
            assertEquals(DeleteAccountDialogState.Hidden, vm.uiState.value.deleteAccountDialog)
            assertEquals(ServerLink.None, vm.uiState.value.link)
        }

    @Test
    fun `confirming without a password does nothing`() = runTest(dispatcher) {
        repository.link.value = connected
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnDeleteAccountClicked)
        vm.onEvent(AccountUiEvent.OnDeleteAccountConfirmed)

        assertEquals(emptyList(), syncRepository.deleteAccountPasswords)
        assertEquals(DeleteAccountDialogState.Confirming(), vm.uiState.value.deleteAccountDialog)
    }

    @Test
    fun `a wrong password keeps the dialog open with the error`() = runTest(dispatcher) {
        repository.link.value = connected
        syncRepository.deleteAccountResults = listOf(Result.Failure(SyncError.InvalidCredentials))
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnDeleteAccountClicked)
        vm.deleteAccountPassword.setTextAndPlaceCursorAtEnd("wrong")
        vm.onEvent(AccountUiEvent.OnDeleteAccountConfirmed)

        assertEquals(
            DeleteAccountDialogState.Confirming(SyncError.InvalidCredentials),
            vm.uiState.value.deleteAccountDialog,
        )
        assertEquals("", vm.deleteAccountPassword.text.toString())
        assertEquals(connected, vm.uiState.value.link)
    }

    @Test
    fun `dismissing the delete dialog clears the password`() = runTest(dispatcher) {
        repository.link.value = connected
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnDeleteAccountClicked)
        vm.deleteAccountPassword.setTextAndPlaceCursorAtEnd("hunter2")
        vm.onEvent(AccountUiEvent.OnDeleteAccountDismissed)

        assertEquals(DeleteAccountDialogState.Hidden, vm.uiState.value.deleteAccountDialog)
        assertEquals("", vm.deleteAccountPassword.text.toString())
        assertEquals(emptyList(), syncRepository.deleteAccountPasswords)
    }

    @Test
    fun `deleting cannot be dismissed or started twice`() = runTest(dispatcher) {
        repository.link.value = connected
        val gate = CompletableDeferred<Unit>()
        syncRepository.deleteAccountGate = gate
        val vm = viewModel()
        vm.uiState.launchIn(backgroundScope)

        vm.onEvent(AccountUiEvent.OnDeleteAccountClicked)
        vm.deleteAccountPassword.setTextAndPlaceCursorAtEnd("hunter2")
        vm.onEvent(AccountUiEvent.OnDeleteAccountConfirmed)
        vm.deleteAccountPassword.setTextAndPlaceCursorAtEnd("hunter2")
        vm.onEvent(AccountUiEvent.OnDeleteAccountConfirmed)
        vm.onEvent(AccountUiEvent.OnDeleteAccountDismissed)

        assertEquals(DeleteAccountDialogState.Deleting, vm.uiState.value.deleteAccountDialog)
        gate.complete(Unit)
        assertEquals(listOf("hunter2"), syncRepository.deleteAccountPasswords)
        assertEquals(DeleteAccountDialogState.Hidden, vm.uiState.value.deleteAccountDialog)
    }

    private companion object {
        val connected =
            ServerLink.Connected(UUID.randomUUID(), "https://vault.example.org/", "ada")

        fun device(loggedIn: Boolean = true) = Device(
            id = UUID.randomUUID(),
            name = "Pixel",
            platform = "android",
            appVersion = "2.2.0",
            createdAt = Instant.fromEpochSeconds(1_700_000_000),
            lastSeenAt = Instant.fromEpochSeconds(1_800_000_000),
            authTime = null,
            loggedIn = loggedIn,
            current = false,
        )
    }
}
