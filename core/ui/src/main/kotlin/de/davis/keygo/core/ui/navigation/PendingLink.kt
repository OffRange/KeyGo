package de.davis.keygo.core.ui.navigation

import kotlinx.serialization.Serializable

/**
 * Why a gate is up: a deep link is waiting under it. The gate only words itself after this; the
 * link's own destination sits on the back stack beneath it and is revealed once the gate goes.
 */
@Serializable
enum class PendingLink {
    TotpImport,
    ServerInvite,
}
