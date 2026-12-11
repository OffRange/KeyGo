package de.davis.keygo.feature.onboarding.presentation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import de.davis.keygo.core.ui.navigation.PendingLink
import kotlinx.serialization.Serializable

fun EntryProviderScope<NavKey>.onboardingEntries(
    metadata: Map<String, Any> = emptyMap(),
    pendingLink: () -> PendingLink?,
    onSuccess: () -> Unit,
) {
    entry<OnboardingRoute>(metadata = metadata) {
        OnboardingScreen(pendingLink = pendingLink(), onSuccess = onSuccess)
    }
}

@Serializable
data object OnboardingRoute : NavKey
