package de.davis.keygo.feature.account.presentation.setup.model

import de.davis.keygo.feature.account.domain.model.InviteError

internal sealed interface InviteScan {
    data object Closed : InviteScan

    /** The camera is up, and stays up while a scanned code is checked. */
    data object Scanning : InviteScan

    /** A link handed in by the route: checked like a scan, but the camera never opens. */
    data object Applying : InviteScan
    data class AlreadyConnected(val authority: String) : InviteScan
    data class Failed(val error: InviteError) : InviteScan
}
