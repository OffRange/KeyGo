package de.davis.keygo.feature.auth.presentation

import androidx.navigation3.runtime.NavKey
import de.davis.keygo.core.ui.navigation.PendingLink
import kotlinx.serialization.Serializable

/** [pending] names a deep link waiting under this gate, so the gate can say what it unlocks. */
@Serializable
data class AuthRoute(
    val pending: PendingLink? = null,
    val showBiometricPromptIfPossible: Boolean = true,
) : NavKey {

    // A link arriving while the gate is up rewords it by replacing this key. Leaving [pending] out
    // of the content key keeps the same screen and ViewModel, so the biometric prompt is not
    // shown a second time.
    fun contentKey(): String = "AuthRoute:$showBiometricPromptIfPossible"
}
