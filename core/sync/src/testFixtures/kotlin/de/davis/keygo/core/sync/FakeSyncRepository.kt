package de.davis.keygo.core.sync

import de.davis.keygo.core.sync.domain.model.Device
import de.davis.keygo.core.sync.domain.model.ServerInfo
import de.davis.keygo.core.sync.domain.model.ServerLink
import de.davis.keygo.core.sync.domain.model.SyncAccount
import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.core.sync.domain.repository.SyncRepository
import de.davis.keygo.core.util.Result
import kotlinx.coroutines.CompletableDeferred
import java.util.UUID

class FakeSyncRepository(
    private val links: FakeServerLinkRepository? = null,
) : SyncRepository {

    var devices: Result<List<Device>, SyncError> = Result.Success(emptyList())

    var gate: CompletableDeferred<Unit>? = null
    var loads = 0
        private set

    var deleteDeviceResults: List<Result<Unit, SyncError>> = listOf(Result.Success(Unit))
    val deleteDeviceCalls = mutableListOf<UUID>()

    var deleteDeviceGate: CompletableDeferred<Unit>? = null

    val deletedDevices = mutableListOf<UUID>()

    var stepUpResults: List<Result<Unit, SyncError>> = listOf(Result.Success(Unit))
    val stepUpPasswords = mutableListOf<String>()

    var stepUpGate: CompletableDeferred<Unit>? = null

    var logoutResult: Result<Unit, SyncError> = Result.Success(Unit)
    var logoutClearsLink = true
    var logoutGate: CompletableDeferred<Unit>? = null
    var logouts = 0
        private set

    var deleteAccountResults: List<Result<Unit, SyncError>> = listOf(Result.Success(Unit))
    val deleteAccountPasswords = mutableListOf<String>()

    var deleteAccountGate: CompletableDeferred<Unit>? = null

    var changePasswordResults: List<Result<Unit, SyncError>> = listOf(Result.Success(Unit))
    val changedPasswords = mutableListOf<String>()

    /** When unset, checkServer fails the test: most callers never reach a server. */
    var checkServerResult: Result<ServerInfo, SyncError>? = null
    val checkedServers = mutableListOf<String>()

    override suspend fun checkServer(serverUrl: String): Result<ServerInfo, SyncError> {
        val result = checkNotNull(checkServerResult) { "checkServer is not faked" }
        checkedServers += serverUrl
        return result
    }

    override suspend fun register(
        serverUrl: String,
        userId: UUID,
        username: String,
        password: String,
        invite: String?,
    ): Result<SyncAccount, SyncError> = error("register is not faked")

    override suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
    ): Result<SyncAccount, SyncError> = error("login is not faked")

    override suspend fun logout(): Result<Unit, SyncError> {
        logouts++
        logoutGate?.await()
        if (logoutClearsLink) links?.link?.value = ServerLink.None
        return logoutResult
    }

    override suspend fun devices(): Result<List<Device>, SyncError> {
        loads++
        val answer = devices
        gate?.await()
        return answer
    }

    override suspend fun deleteDevice(deviceId: UUID): Result<Unit, SyncError> {
        val result = deleteDeviceResults.answerFor(deleteDeviceCalls.size)
        deleteDeviceCalls += deviceId
        deleteDeviceGate?.await()
        if (result is Result.Success) deletedDevices += deviceId
        return result
    }

    override suspend fun stepUp(password: String): Result<Unit, SyncError> {
        val result = stepUpResults.answerFor(stepUpPasswords.size)
        stepUpPasswords += password
        stepUpGate?.await()
        return result
    }

    override suspend fun deleteAccount(password: String): Result<Unit, SyncError> {
        val result = deleteAccountResults.answerFor(deleteAccountPasswords.size)
        deleteAccountPasswords += password
        deleteAccountGate?.await()
        if (result is Result.Success) links?.link?.value = ServerLink.None
        return result
    }

    override suspend fun changePassword(newPassword: String): Result<Unit, SyncError> {
        val result = changePasswordResults.answerFor(changedPasswords.size)
        changedPasswords += newPassword
        return result
    }

    private fun <T> List<T>.answerFor(call: Int): T = getOrElse(call) { last() }
}
