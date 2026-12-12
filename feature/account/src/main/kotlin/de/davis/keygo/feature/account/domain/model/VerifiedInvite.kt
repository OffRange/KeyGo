package de.davis.keygo.feature.account.domain.model

import de.davis.keygo.core.sync.domain.model.ServerInfo
import de.davisalessandro.keygo.rust.InviteLink

internal data class VerifiedInvite(
    val invite: InviteLink,
    val address: ServerAddress,
    val server: ServerInfo,
)
