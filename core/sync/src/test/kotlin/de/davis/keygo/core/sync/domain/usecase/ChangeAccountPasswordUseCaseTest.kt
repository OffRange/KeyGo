package de.davis.keygo.core.sync.domain.usecase

import de.davis.keygo.core.biometrics.FakeBiometricCrypto
import de.davis.keygo.core.identity.FakeAccountRepository
import de.davis.keygo.core.identity.domain.model.Account
import de.davis.keygo.core.identity.domain.model.ChangePasswordError
import de.davis.keygo.core.identity.domain.model.PasswordWrappedArk
import de.davis.keygo.core.identity.domain.model.Reauthentication
import de.davis.keygo.core.identity.domain.usecase.ChangePasswordUseCase
import de.davis.keygo.core.identity.domain.usecase.VerifyPasswordUseCase
import de.davis.keygo.core.security.FakeSession
import de.davis.keygo.core.sync.FakeServerLinkRepository
import de.davis.keygo.core.sync.FakeStepUpGate
import de.davis.keygo.core.sync.FakeSyncRepository
import de.davis.keygo.core.sync.domain.model.ChangeAccountPasswordError
import de.davis.keygo.core.sync.domain.model.NetworkFailure
import de.davis.keygo.core.sync.domain.model.ServerLink
import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.core.util.Result
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class ChangeAccountPasswordUseCaseTest {

    private val session = FakeSession()
    private val accountRepository = FakeAccountRepository()
    private val links = FakeServerLinkRepository()
    private val syncRepository = FakeSyncRepository(links)
    private val stepUpGate = FakeStepUpGate()

    private val useCase = ChangeAccountPasswordUseCase(
        changePassword = ChangePasswordUseCase(
            biometricCrypto = FakeBiometricCrypto(),
            accountRepository = accountRepository,
            session = session,
            verifyPassword = VerifyPasswordUseCase(session, accountRepository),
        ),
        serverLinkRepository = links,
        syncRepository = syncRepository,
        stepUpGate = stepUpGate,
    )

    private suspend fun seedAccount(password: String = OLD): PasswordWrappedArk {
        val created = (session.createAccount(password) as Result.Success).success
        val account = Account(
            id = created.userId,
            displayName = "Test",
            passwordWrappedArk = PasswordWrappedArk(
                key = created.passwordWrappedArk.ciphertext,
                keyIV = created.passwordWrappedArk.nonce,
                salt = created.salt,
            ),
            biometricWrappedArk = null,
        )
        accountRepository.seed(account)
        return account.passwordWrappedArk
    }

    private suspend fun storedArk() = accountRepository.getOrNull()!!.passwordWrappedArk

    private fun link() {
        links.link.value = ServerLink.Connected(
            userId = UUID.randomUUID(),
            serverUrl = "https://kg.example",
            username = "ada",
        )
    }

    @Test
    fun `an unlinked account changes only locally`() = runTest {
        val before = seedAccount()

        val result = useCase(Reauthentication.Password(OLD), NEW)

        assertEquals(Result.Success(Unit), result)
        assertNotSame(before, storedArk())
        assertEquals(emptyList(), syncRepository.changedPasswords)
    }

    @Test
    fun `a linked account changes on the server, then locally`() = runTest {
        val before = seedAccount()
        link()

        val result = useCase(Reauthentication.Password(OLD), NEW)

        assertEquals(Result.Success(Unit), result)
        assertEquals(listOf(NEW), syncRepository.changedPasswords)
        assertNotSame(before, storedArk())
        assertEquals(emptyList(), syncRepository.stepUpPasswords)
    }

    @Test
    fun `a wrong current password reaches no server`() = runTest {
        val before = seedAccount()
        link()

        val result = useCase(Reauthentication.Password("wrong"), NEW)

        assertEquals(
            Result.Failure(ChangeAccountPasswordError.Local(ChangePasswordError.IncorrectPassword)),
            result,
        )
        assertEquals(emptyList(), syncRepository.changedPasswords)
        assertSame(before, storedArk())
    }

    @Test
    fun `a failed server change keeps the local password`() = runTest {
        val before = seedAccount()
        link()
        val offline = SyncError.Network(NetworkFailure.Unreachable)
        syncRepository.changePasswordResults = listOf(Result.Failure(offline))

        val result = useCase(Reauthentication.Password(OLD), NEW)

        assertEquals(Result.Failure(ChangeAccountPasswordError.Server(offline)), result)
        assertSame(before, storedArk())
    }

    @Test
    fun `a stale session steps up with the typed password and retries`() = runTest {
        seedAccount()
        link()
        syncRepository.changePasswordResults = listOf(
            Result.Failure(SyncError.FreshAuthRequired),
            Result.Success(Unit),
        )

        val result = useCase(Reauthentication.Password(OLD), NEW)

        assertEquals(Result.Success(Unit), result)
        assertEquals(listOf(OLD), syncRepository.stepUpPasswords)
        assertEquals(listOf(NEW, NEW), syncRepository.changedPasswords)
        assertEquals(0, stepUpGate.runs)
    }

    @Test
    fun `a refused step-up keeps the local password`() = runTest {
        val before = seedAccount()
        link()
        syncRepository.changePasswordResults = listOf(Result.Failure(SyncError.FreshAuthRequired))
        syncRepository.stepUpResults = listOf(Result.Failure(SyncError.InvalidCredentials))

        val result = useCase(Reauthentication.Password(OLD), NEW)

        assertEquals(
            Result.Failure(ChangeAccountPasswordError.Server(SyncError.InvalidCredentials)),
            result,
        )
        assertEquals(listOf(NEW), syncRepository.changedPasswords)
        assertSame(before, storedArk())
    }

    @Test
    fun `a failed local rewrap after the server change is reported as such`() = runTest {
        seedAccount()
        link()
        accountRepository.setFails = true

        val result = useCase(Reauthentication.Password(OLD), NEW)

        assertEquals(
            Result.Failure(
                ChangeAccountPasswordError.OnlyServerChanged(ChangePasswordError.PersistenceFailed),
            ),
            result,
        )
        assertEquals(listOf(NEW), syncRepository.changedPasswords)
    }

    private companion object {
        const val OLD = "old"
        const val NEW = "new"
    }
}
