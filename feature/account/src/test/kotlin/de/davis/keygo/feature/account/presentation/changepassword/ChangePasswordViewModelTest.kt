@file:OptIn(ExportArk::class)

package de.davis.keygo.feature.account.presentation.changepassword

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.snapshots.Snapshot
import de.davis.keygo.core.biometrics.FakeBiometricAvailabilityRepository
import de.davis.keygo.core.biometrics.FakeBiometricCrypto
import de.davis.keygo.core.biometrics.domain.model.BiometricAuthError
import de.davis.keygo.core.biometrics.domain.model.BiometricString
import de.davis.keygo.core.identity.FakeAccountRepository
import de.davis.keygo.core.identity.domain.mapper.toBiometricWrappedArk
import de.davis.keygo.core.identity.domain.model.Account
import de.davis.keygo.core.identity.domain.model.PasswordWrappedArk
import de.davis.keygo.core.identity.domain.usecase.ChangePasswordUseCase
import de.davis.keygo.core.identity.domain.usecase.UnlockableByBiometricsUseCase
import de.davis.keygo.core.identity.domain.usecase.VerifyPasswordUseCase
import de.davis.keygo.core.item.domain.estimator.PasswordStrengthEstimator
import de.davis.keygo.core.item.domain.model.PasswordScore
import de.davis.keygo.core.security.FakeSession
import de.davis.keygo.core.security.domain.ExportArk
import de.davis.keygo.core.security.domain.model.CipherKeyId
import de.davis.keygo.core.sync.FakeServerLinkRepository
import de.davis.keygo.core.sync.FakeStepUpGate
import de.davis.keygo.core.sync.FakeSyncRepository
import de.davis.keygo.core.sync.domain.model.NetworkFailure
import de.davis.keygo.core.sync.domain.model.ServerLink
import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.core.sync.domain.usecase.ChangeAccountPasswordUseCase
import de.davis.keygo.core.util.Result
import de.davis.keygo.core.ui.model.UiFieldError
import de.davis.keygo.core.util.assertSuccess
import de.davis.keygo.core.util.getOrNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ChangePasswordViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val accountRepository = FakeAccountRepository()
    private val biometricAvailability = FakeBiometricAvailabilityRepository()
    private val biometricCrypto = FakeBiometricCrypto()
    private val session = FakeSession()

    // The screen starts out on an unlocked session, so the account has to exist up front.
    private val created = checkNotNull(runBlocking { session.createAccount("old") }.getOrNull())

    private val estimator = object : PasswordStrengthEstimator {
        override suspend fun estimate(password: String): PasswordScore = PasswordScore.None
    }
    private val links = FakeServerLinkRepository()
    private val syncRepository = FakeSyncRepository(links)
    private val stepUpGate = FakeStepUpGate()
    private val changePassword = ChangeAccountPasswordUseCase(
        changePassword = ChangePasswordUseCase(
            biometricCrypto = biometricCrypto,
            accountRepository = accountRepository,
            session = session,
            verifyPassword = VerifyPasswordUseCase(session, accountRepository),
        ),
        serverLinkRepository = links,
        syncRepository = syncRepository,
        stepUpGate = stepUpGate,
    )
    private val unlockableByBiometrics =
        UnlockableByBiometricsUseCase(accountRepository, biometricAvailability)

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        accountRepository.seed(
            Account(
                id = created.userId,
                displayName = "Test",
                passwordWrappedArk = PasswordWrappedArk(
                    key = created.passwordWrappedArk.ciphertext,
                    keyIV = created.passwordWrappedArk.nonce,
                    salt = created.salt,
                ),
                biometricWrappedArk = null,
            )
        )
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    /** Re-seed the account with a biometric-wrapped ARK and mark hardware available. */
    private suspend fun enableBiometric() {
        biometricAvailability.isAvailable = true
        val ark = checkNotNull(session.exportArk().getOrNull())
        val current = accountRepository.getOrNull()!!
        accountRepository.seed(
            current.copy(
                biometricWrappedArk = biometricCrypto
                    .requestWrap(CipherKeyId.BiometricVaultKek) { seal -> seal(ark) }
                    .assertSuccess()
                    .toBiometricWrappedArk()
            )
        )
        biometricCrypto.prompts.clear()
    }

    /**
     * `state` is `WhileSubscribed`, so it only tracks `_state` while something collects it. Every
     * test reads `vm.state.value`, so the subscription belongs here rather than in each test.
     */
    private fun TestScope.viewModel() = ChangePasswordViewModel(
        unlockableByBiometrics = unlockableByBiometrics,
        passwordStrengthEstimator = estimator,
        changePassword = changePassword,
        session = session,
        serverLinkRepository = links,
    ).also { it.state.launchIn(backgroundScope) }

    private fun TestScope.eventsOf(vm: ChangePasswordViewModel): List<ChangePasswordEvent> =
        mutableListOf<ChangePasswordEvent>().also { events ->
            vm.event.onEach { events += it }.launchIn(backgroundScope)
        }

    private fun ChangePasswordViewModel.fillNewPassword(new: String = "brand-new") {
        state.value.newPassword.edit { append(new) }
        state.value.confirmPassword.edit { append(new) }
    }

    @Test
    fun `blank new password sets Empty error and does not change password`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.state.value.currentPassword.edit { append("old") }

        vm.onSubmit(forcePasswordPath = true)
        advanceUntilIdle()

        assertEquals(UiFieldError.Empty, vm.state.value.newPasswordError)
    }

    @Test
    fun `mismatched confirmation sets Mismatch error`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.state.value.currentPassword.edit { append("old") }
        vm.state.value.newPassword.edit { append("brand-new") }
        vm.state.value.confirmPassword.edit { append("different") }

        vm.onSubmit(forcePasswordPath = true)
        advanceUntilIdle()

        assertEquals(UiFieldError.Mismatch, vm.state.value.confirmPasswordError)
    }

    @Test
    fun `blank current password on the password path sets Empty error`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.fillNewPassword()

        vm.onSubmit(forcePasswordPath = true)
        advanceUntilIdle()

        assertEquals(UiFieldError.Empty, vm.state.value.currentPasswordError)
    }

    @Test
    fun `wrong current password sets Incorrect error`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.state.value.currentPassword.edit { append("wrong") }
        vm.fillNewPassword()

        vm.onSubmit(forcePasswordPath = true)

        // Await rather than advanceUntilIdle: key derivation hops to Dispatchers.Default,
        // which the test scheduler cannot see.
        vm.state.first { it.currentPasswordError != null }
        assertEquals(UiFieldError.Incorrect, vm.state.value.currentPasswordError)
    }

    @Test
    fun `valid password change emits Success`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.state.value.currentPassword.edit { append("old") }
        vm.fillNewPassword()

        vm.onSubmit(forcePasswordPath = true)
        advanceUntilIdle()

        assertEquals(ChangePasswordEvent.Success, vm.event.first())
    }

    private fun link() {
        links.link.value = ServerLink.Connected(
            userId = UUID.randomUUID(),
            serverUrl = "https://kg.example",
            username = "ada",
        )
    }

    @Test
    fun `a linked account says which server signs its other devices out`() = runTest(dispatcher) {
        val vm = viewModel()
        advanceUntilIdle()
        assertNull(vm.state.value.linkedServer)

        link()
        advanceUntilIdle()

        assertEquals("kg.example", vm.state.value.linkedServer)
    }

    @Test
    fun `an unreachable server shows its error inline and stays on the form`() =
        runTest(dispatcher) {
            link()
            val offline = SyncError.Network(NetworkFailure.Unreachable)
            syncRepository.changePasswordResults = listOf(Result.Failure(offline))
            val vm = viewModel()
            val events = eventsOf(vm)
            vm.state.value.currentPassword.edit { append("old") }
            vm.fillNewPassword()

            vm.onSubmit(forcePasswordPath = true)
            vm.state.first { it.serverError != null }

            assertEquals(offline, vm.state.value.serverError)
            assertEquals(emptyList(), events)
        }

    @Test
    fun `a dismissed step-up says nothing`() = runTest(dispatcher) {
        link()
        stepUpGate.cancels = true
        enableBiometric()
        val vm = viewModel()
        val events = eventsOf(vm)
        advanceUntilIdle()
        vm.fillNewPassword()

        vm.onSubmit()
        vm.state.first { !it.loading && stepUpGate.runs == 1 }

        assertNull(vm.state.value.serverError)
        assertEquals(emptyList(), events)
    }

    @Test
    fun `a device that could not save after the server changed says so`() = runTest(dispatcher) {
        link()
        accountRepository.setFails = true
        val vm = viewModel()
        vm.state.value.currentPassword.edit { append("old") }
        vm.fillNewPassword()

        vm.onSubmit(forcePasswordPath = true)
        vm.state.first { it.onlyServerChanged }

        assertEquals(listOf("brand-new"), syncRepository.changedPasswords)
    }

    @Test
    fun `biometric verification is offered only to an enrolled account on a usable sensor`() =
        runTest(dispatcher) {
            biometricAvailability.isAvailable = true
            val unenrolled = viewModel()
            advanceUntilIdle()
            assertFalse(unenrolled.state.value.biometricAvailable)

            enableBiometric()
            val enrolled = viewModel()
            advanceUntilIdle()
            assertTrue(enrolled.state.value.biometricAvailable)

            biometricAvailability.isAvailable = false
            val noSensor = viewModel()
            advanceUntilIdle()
            assertFalse(noSensor.state.value.biometricAvailable)
        }

    @Test
    fun `onSubmit with biometric available verifies through the prompt and emits Success`() =
        runTest(dispatcher) {
            enableBiometric()
            val vm = viewModel()
            advanceUntilIdle() // let resolveBiometricAvailability() populate biometricCiphertext
            vm.fillNewPassword()

            vm.onSubmit()
            advanceUntilIdle()

            assertEquals(ChangePasswordEvent.Success, vm.event.first())
            assertEquals(
                BiometricString.NegativeButton.Password,
                biometricCrypto.prompts.single().policy.negativeButton,
            )
        }

    @Test
    fun `onSubmit with biometric available and blank new password sets Empty and does not prompt`() =
        runTest(dispatcher) {
            enableBiometric()
            val vm = viewModel()
            advanceUntilIdle()

            vm.onSubmit()
            advanceUntilIdle()

            assertEquals(UiFieldError.Empty, vm.state.value.newPasswordError)
            assertTrue(biometricCrypto.prompts.isEmpty())
        }

    @Test
    fun `onSubmit without biometric and valid passwords emits Success`() = runTest(dispatcher) {
        // setUp seeds an account with no biometric ARK; availability defaults false
        val vm = viewModel()
        vm.state.value.currentPassword.edit { append("old") }
        vm.fillNewPassword()

        vm.onSubmit()
        advanceUntilIdle()

        assertEquals(ChangePasswordEvent.Success, vm.event.first())
        assertTrue(biometricCrypto.prompts.isEmpty())
    }

    @Test
    fun `onSubmit with biometric available and mismatched passwords sets Mismatch and does not prompt`() =
        runTest(dispatcher) {
            enableBiometric()
            val vm = viewModel()
            advanceUntilIdle()
            vm.state.value.newPassword.edit { append("aaa") }
            vm.state.value.confirmPassword.edit { append("bbb") }

            vm.onSubmit()
            advanceUntilIdle()

            assertEquals(UiFieldError.Mismatch, vm.state.value.confirmPasswordError)
            assertTrue(biometricCrypto.prompts.isEmpty())
        }

    @Test
    fun `dismissReauthDialog hides dialog and clears current password error`() =
        runTest(dispatcher) {
            enableBiometric()
            biometricCrypto.promptFailure = BiometricAuthError.Declined
            val vm = viewModel()
            advanceUntilIdle()
            vm.fillNewPassword()
            vm.onSubmit() // opens the dialog
            advanceUntilIdle()
            vm.state.value.currentPassword.edit { append("wrong") }
            vm.onSubmit(forcePasswordPath = true)
            // Await rather than advanceUntilIdle: key derivation hops to Dispatchers.Default,
            // which the test scheduler cannot see. The Incorrect error below is load-bearing.
            vm.state.first { it.currentPasswordError == UiFieldError.Incorrect }

            vm.dismissReauthDialog()
            advanceUntilIdle()

            assertEquals(false, vm.state.value.showReauthDialog)
            assertEquals(null, vm.state.value.currentPasswordError)
        }

    @Test
    fun `dialog confirm with wrong current password keeps dialog open with Incorrect error`() =
        runTest(dispatcher) {
            enableBiometric()
            biometricCrypto.promptFailure = BiometricAuthError.Declined
            val vm = viewModel()
            advanceUntilIdle()
            vm.fillNewPassword()
            vm.onSubmit() // opens the dialog
            advanceUntilIdle()
            vm.state.value.currentPassword.edit { append("wrong") }

            vm.onSubmit(forcePasswordPath = true) // dialog Confirm action

            // Await rather than advanceUntilIdle: key derivation hops to Dispatchers.Default,
            // which the test scheduler cannot see.
            vm.state.first { it.currentPasswordError != null }
            assertEquals(UiFieldError.Incorrect, vm.state.value.currentPasswordError)
            assertEquals(true, vm.state.value.showReauthDialog)
        }

    @Test
    fun `dialog confirm with correct current password emits Success`() = runTest(dispatcher) {
        enableBiometric()
        biometricCrypto.promptFailure = BiometricAuthError.Declined
        val vm = viewModel()
        advanceUntilIdle()
        vm.fillNewPassword()
        vm.onSubmit() // opens the dialog
        advanceUntilIdle()
        vm.state.value.currentPassword.edit { append("old") }

        vm.onSubmit(forcePasswordPath = true) // dialog Confirm action
        advanceUntilIdle()

        assertEquals(ChangePasswordEvent.Success, vm.event.first())
        assertEquals(1, biometricCrypto.prompts.size)
    }

    @Test
    fun `a failed prompt opens the reauth dialog`() = runTest(dispatcher) {
        enableBiometric()
        biometricCrypto.promptFailure = BiometricAuthError.NoCipher
        val vm = viewModel()
        advanceUntilIdle()
        vm.fillNewPassword()

        vm.onSubmit()
        advanceUntilIdle()

        assertEquals(true, vm.state.value.showReauthDialog)
    }

    @Test
    fun `a CryptoFailed prompt opens the reauth dialog`() = runTest(dispatcher) {
        enableBiometric()
        biometricCrypto.promptFailure = BiometricAuthError.CryptoFailed
        val vm = viewModel()
        advanceUntilIdle()
        vm.fillNewPassword()

        vm.onSubmit()
        advanceUntilIdle()

        assertEquals(true, vm.state.value.showReauthDialog)
    }

    @Test
    fun `a declined prompt opens the reauth dialog without reporting an error`() =
        runTest(dispatcher) {
            enableBiometric()
            biometricCrypto.promptFailure = BiometricAuthError.Declined
            val vm = viewModel()
            val events = eventsOf(vm)
            advanceUntilIdle()
            vm.fillNewPassword()

            vm.onSubmit()
            advanceUntilIdle()

            assertEquals(true, vm.state.value.showReauthDialog)
            assertEquals(false, vm.state.value.loading)
            assertTrue(events.isEmpty())
        }

    @Test
    fun `a canceled prompt leaves the form untouched`() = runTest(dispatcher) {
        enableBiometric()
        biometricCrypto.promptFailure = BiometricAuthError.Canceled
        val vm = viewModel()
        val events = eventsOf(vm)
        advanceUntilIdle()
        vm.fillNewPassword()

        vm.onSubmit()
        advanceUntilIdle()

        assertEquals(false, vm.state.value.showReauthDialog)
        assertEquals(false, vm.state.value.loading)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `the form reads as loading while the prompt is open`() = runTest(dispatcher) {
        enableBiometric()
        val prompt = CompletableDeferred<Unit>()
        biometricCrypto.pendingPrompt = prompt
        val vm = viewModel()
        advanceUntilIdle()
        vm.fillNewPassword()

        vm.onSubmit()
        advanceUntilIdle()
        assertEquals(true, vm.state.value.loading)

        prompt.complete(Unit)
        advanceUntilIdle()

        assertEquals(false, vm.state.value.loading)
        assertEquals(ChangePasswordEvent.Success, vm.event.first())
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun `the session ending clears all three password fields`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.state.value.currentPassword.edit { append("old-pw") }
        vm.state.value.newPassword.edit { append("new-pw") }
        vm.state.value.confirmPassword.edit { append("new-pw") }
        advanceUntilIdle()

        session.endSession()
        advanceUntilIdle()

        assertEquals("", vm.state.value.currentPassword.text.toString())
        assertEquals("", vm.state.value.newPassword.text.toString())
        assertEquals("", vm.state.value.confirmPassword.text.toString())
        assertFalse(vm.state.value.currentPassword.undoState.canUndo)
        assertFalse(vm.state.value.newPassword.undoState.canUndo)
        assertFalse(vm.state.value.confirmPassword.undoState.canUndo)
    }

    @Test
    fun `the session ending puts the rest of the screen back to rest too`() = runTest(dispatcher) {
        // The errors and the dialog all describe input the clear just removed. Left standing, the
        // user comes back from the unlock to a re-auth dialog over three emptied fields, or to
        // "this field is empty" on a form they did fill in.
        enableBiometric()
        biometricCrypto.promptFailure = BiometricAuthError.Declined
        val vm = viewModel()
        advanceUntilIdle()
        vm.fillNewPassword()
        vm.onSubmit()
        advanceUntilIdle()
        vm.onSubmit(forcePasswordPath = true)
        advanceUntilIdle()

        assertEquals(true, vm.state.value.showReauthDialog)
        assertEquals(UiFieldError.Empty, vm.state.value.currentPasswordError)

        session.endSession()
        advanceUntilIdle()

        assertEquals(false, vm.state.value.showReauthDialog)
        assertNull(vm.state.value.newPasswordError)
        assertNull(vm.state.value.currentPasswordError)
        assertNull(vm.state.value.confirmPasswordError)
    }

    @Test
    fun `ordinary use does not clear the fields while the session stays active`() =
        runTest(dispatcher) {
            val vm = viewModel()
            vm.state.value.currentPassword.edit { append("old-pw") }
            advanceUntilIdle()

            assertEquals("old-pw", vm.state.value.currentPassword.text.toString())
        }

    @Test
    fun `the strength meter still tracks the new password after a clear`() = runTest(dispatcher) {
        // The meter's snapshotFlow tracks the TextFieldState instance it last read, so clearing by
        // swapping in fresh instances would leave it watching an abandoned one that is never
        // mutated again - freezing the score for the rest of the ViewModel's life.
        val vm = ChangePasswordViewModel(
            unlockableByBiometrics = unlockableByBiometrics,
            passwordStrengthEstimator = object : PasswordStrengthEstimator {
                override suspend fun estimate(password: String) =
                    PasswordScore(password.length.coerceAtMost(5))
            },
            changePassword = changePassword,
            session = session,
            serverLinkRepository = links,
        ).also { it.state.launchIn(backgroundScope) }

        // No Recomposer drives the frame clock here, so snapshotFlow is told about writes by hand.
        // The first advance is what lets the session-ended collector do its write in the first
        // place; the notification has to come after it, and the debounce after that.
        suspend fun settle() {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            advanceUntilIdle()
        }

        vm.state.value.newPassword.edit { append("aaaa") }
        settle()
        assertEquals(PasswordScore.Strong, vm.state.value.passwordScore)

        session.endSession()
        settle()
        assertEquals(PasswordScore.None, vm.state.value.passwordScore)

        vm.state.value.newPassword.edit { append("aa") }
        settle()

        assertEquals(PasswordScore.Weak, vm.state.value.passwordScore)
    }
}
