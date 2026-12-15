package de.davis.keygo.core.sync.domain.model

import de.davis.keygo.core.identity.domain.model.ChangePasswordError

sealed interface ChangeAccountPasswordError {

    /** Nothing changed. */
    data class Local(val error: ChangePasswordError) : ChangeAccountPasswordError

    /** Nothing changed. */
    data class Server(val error: SyncError) : ChangeAccountPasswordError

    /** The server took the new password, this device kept the old one. */
    data class OnlyServerChanged(val error: ChangePasswordError) : ChangeAccountPasswordError
}
