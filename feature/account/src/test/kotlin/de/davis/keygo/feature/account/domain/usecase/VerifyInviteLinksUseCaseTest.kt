package de.davis.keygo.feature.account.domain.usecase

import de.davis.keygo.core.sync.FakeSyncRepository
import de.davis.keygo.core.sync.domain.model.NetworkFailure
import de.davis.keygo.core.sync.domain.model.ServerInfo
import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.core.util.Result
import de.davis.keygo.core.util.getOrNull
import de.davis.keygo.feature.account.domain.model.InviteError
import de.davis.keygo.feature.account.domain.model.ServerAddress
import de.davis.keygo.feature.account.domain.model.VerifiedInvite
import de.davis.keygo.rust.FakeInviteLinkParser
import de.davis.keygo.rust.invite.InviteLinkError
import de.davisalessandro.keygo.rust.InviteLink
import de.davisalessandro.keygo.rust.InviteLinkException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class VerifyInviteLinksUseCaseTest {

    private val invite = InviteLink(serverUrl = "https://vault.example.org", code = "7KQ2M9XD4HPA")
    private val parser = FakeInviteLinkParser().apply {
        links = mapOf(
            INVITE_LINK to invite,
            BAD_SERVER_LINK to InviteLink(
                serverUrl = "https://vault.example.org/path",
                code = "7KQ2M9XD4HPA"
            ),
        )
        errors = mapOf(BAD_CODE_LINK to InviteLinkException.InvalidCode())
    }
    private val server = ServerInfo(
        version = "0.4.0",
        publicUrl = "https://vault.example.org",
        allowSignups = false,
    )
    private val repository = FakeSyncRepository().apply {
        checkServerResult = Result.Success(server)
    }
    private val verified = VerifiedInvite(
        invite = invite,
        address = checkNotNull(ServerAddress.parse(invite.serverUrl).getOrNull()),
        server = server,
    )
    private val verifyInvite = VerifyInviteLinksUseCase(parser, repository)

    @Test
    fun an_invite_to_a_reachable_server_is_accepted() = runTest {
        assertEquals(Result.Success(verified), verifyInvite(listOf(INVITE_LINK)))
        assertEquals(listOf("https://vault.example.org"), repository.checkedServers)
    }

    @Test
    fun the_invite_is_picked_out_of_several_codes() = runTest {
        assertEquals(
            Result.Success(verified),
            verifyInvite(listOf("otpauth://totp/x?secret=A", INVITE_LINK)),
        )
    }

    @Test
    fun a_code_that_is_no_invite_is_rejected_unchecked() = runTest {
        assertEquals(
            Result.Failure(InviteError.Invalid(InviteLinkError.NotAnInvite)),
            verifyInvite(listOf("otpauth://totp/x?secret=A")),
        )
        assertEquals(emptyList(), repository.checkedServers)
    }

    @Test
    fun an_invite_with_a_bad_code_reports_the_code() = runTest {
        assertEquals(
            Result.Failure(InviteError.Invalid(InviteLinkError.InvalidCode)),
            verifyInvite(listOf(BAD_CODE_LINK)),
        )
        assertEquals(emptyList(), repository.checkedServers)
    }

    @Test
    fun an_invite_whose_server_is_not_an_origin_is_rejected_unchecked() = runTest {
        assertEquals(
            Result.Failure(InviteError.Invalid(InviteLinkError.InvalidServer)),
            verifyInvite(listOf(BAD_SERVER_LINK)),
        )
        assertEquals(emptyList(), repository.checkedServers)
    }

    @Test
    fun an_invite_to_an_unreachable_server_is_rejected() = runTest {
        val failure = SyncError.Network(NetworkFailure.Timeout)
        repository.checkServerResult = Result.Failure(failure)

        assertEquals(
            Result.Failure(InviteError.Unreachable(failure, invite)),
            verifyInvite(listOf(INVITE_LINK)),
        )
    }
}

private const val INVITE_LINK = "keygo://invite?s=https%3A%2F%2Fvault.example.org&c=7KQ2-M9XD-4HPA"
private const val BAD_CODE_LINK = "keygo://invite?s=https%3A%2F%2Fvault.example.org&c=SHORT"
private const val BAD_SERVER_LINK =
    "keygo://invite?s=https%3A%2F%2Fvault.example.org%2Fpath&c=7KQ2-M9XD-4HPA"
