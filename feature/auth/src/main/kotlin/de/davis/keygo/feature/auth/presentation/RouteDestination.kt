package de.davis.keygo.feature.auth.presentation

import androidx.navigation3.runtime.NavKey
import de.davis.keygo.core.ui.navigation.PendingLink
import kotlinx.serialization.Serializable

/** [pending] names a deep link waiting under this gate, so the gate can say what it unlocks. */
@Serializable
data class AuthRoute(
    val pending: PendingLink? = null,
    val showBiometricPromptIfPossible: Boolean = true,
) : NavKey
