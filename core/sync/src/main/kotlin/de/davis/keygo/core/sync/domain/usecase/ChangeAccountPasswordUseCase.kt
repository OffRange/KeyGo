package de.davis.keygo.core.sync.domain.usecase

import de.davis.keygo.core.identity.domain.model.Reauthentication
import de.davis.keygo.core.identity.domain.usecase.ChangePasswordUseCase
import de.davis.keygo.core.sync.domain.model.ChangeAccountPasswordError
import de.davis.keygo.core.sync.domain.model.ServerLink
import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.core.sync.domain.repository.ServerLinkRepository
import de.davis.keygo.core.sync.domain.repository.SyncRepository
import de.davis.keygo.core.sync.domain.stepup.StepUpGate
import de.davis.keygo.core.util.Result
import de.davis.keygo.core.util.mapFailure
import de.davis.keygo.core.util.resultBinding
import kotlinx.coroutines.flow.first
import org.koin.core.annotation.Factory

/** Changes the password locally, and first on the server for a linked account. */
@Factory
class ChangeAccountPasswordUseCase(
    private val changePassword: ChangePasswordUseCase,
    private val serverLinkRepository: ServerLinkRepository,
    private val syncRepository: SyncRepository,
    private val stepUpGate: StepUpGate,
) {

    suspend operator fun invoke(
        reauthentication: Reauthentication,
        newPassword: String,
    ): Result<Unit, ChangeAccountPasswordError> {
        if (serverLinkRepository.observeLink().first() !is ServerLink.Connected)
            return changePassword(reauthentication, newPassword)
                .mapFailure(ChangeAccountPasswordError::Local)

        return resultBinding {
            changePassword.reauthenticate(reauthentication)
                .bind(ChangeAccountPasswordError::Local)
            changeOnServer(reauthentication, newPassword)
                .bind(ChangeAccountPasswordError::Server)
            changePassword.rewrap(newPassword)
                .bind(ChangeAccountPasswordError::OnlyServerChanged)
        }
    }

    private suspend fun changeOnServer(
        reauthentication: Reauthentication,
        newPassword: String,
    ): Result<Unit, SyncError> = when (reauthentication) {
        // The user just typed the current password, so it steps up without a second prompt.
        is Reauthentication.Password -> {
            val changed = syncRepository.changePassword(newPassword)
            if (changed is Result.Failure && changed.error == SyncError.FreshAuthRequired)
                when (val steppedUp = syncRepository.stepUp(reauthentication.currentPassword)) {
                    is Result.Success -> syncRepository.changePassword(newPassword)
                    is Result.Failure -> steppedUp
                }
            else changed
        }

        Reauthentication.Biometric -> stepUpGate.run { syncRepository.changePassword(newPassword) }
    }
}
