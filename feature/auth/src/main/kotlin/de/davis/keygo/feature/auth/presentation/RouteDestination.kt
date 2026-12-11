package de.davis.keygo.feature.auth.presentation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
data class AuthRoute(val showBiometricPromptIfPossible: Boolean = true) : NavKey
