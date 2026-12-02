package de.davis.keygo.feature.account.domain.model

import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.rust.invite.InviteLinkError

internal sealed interface InviteError {
    data class Invalid(val error: InviteLinkError) : InviteError
    data class Unreachable(val error: SyncError) : InviteError
}
