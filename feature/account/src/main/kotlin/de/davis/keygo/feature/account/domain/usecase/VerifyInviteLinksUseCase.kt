package de.davis.keygo.feature.account.domain.usecase

import de.davis.keygo.core.sync.domain.repository.SyncRepository
import de.davis.keygo.core.util.Result
import de.davis.keygo.core.util.fold
import de.davis.keygo.core.util.getOrNull
import de.davis.keygo.feature.account.domain.model.InviteError
import de.davis.keygo.feature.account.domain.model.ServerAddress
import de.davis.keygo.feature.account.domain.model.VerifiedInvite
import de.davis.keygo.rust.invite.InviteLinkError
import de.davis.keygo.rust.invite.InviteLinkParser
import de.davis.keygo.rust.invite.parseWithResult
import org.koin.core.annotation.Single

@Single
internal class VerifyInviteLinksUseCase(
    private val inviteLinkParser: InviteLinkParser,
    private val syncRepository: SyncRepository,
) {

    suspend operator fun invoke(links: List<String>): Result<VerifiedInvite, InviteError> {
        val results = links.map(inviteLinkParser::parseWithResult)
        val invite = results.firstNotNullOfOrNull { it.getOrNull() } ?: return Result.Failure(
            InviteError.Invalid(
                (results.firstOrNull() as? Result.Failure)?.error ?: InviteLinkError.NotAnInvite,
            ),
        )

        val address = ServerAddress.parse(invite.serverUrl).getOrNull()
            ?: return Result.Failure(InviteError.Invalid(InviteLinkError.InvalidServer))

        return syncRepository.checkServer(address.origin).fold(
            onSuccess = { Result.Success(VerifiedInvite(invite, address, server = it)) },
            onFailure = { Result.Failure(InviteError.Unreachable(it, invite)) },
        )
    }
}
