package de.davis.keygo.feature.account.domain.model

import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.rust.invite.InviteLinkError
import de.davisalessandro.keygo.rust.InviteLink

internal sealed interface InviteError {
    data class Invalid(val error: InviteLinkError) : InviteError
    data class Unreachable(val error: SyncError, val invite: InviteLink) : InviteError
}
