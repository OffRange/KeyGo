package de.davis.keygo.feature.onboarding.presentation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import de.davis.keygo.core.ui.navigation.PendingLink
import kotlinx.serialization.Serializable

fun EntryProviderScope<NavKey>.onboardingEntries(
    metadata: Map<String, Any> = emptyMap(),
    onSuccess: () -> Unit,
) {
    entry<OnboardingRoute>(metadata = metadata) { route ->
        OnboardingScreen(route = route, onSuccess = onSuccess)
    }
}

/** [pending] names a deep link waiting under first run, so the welcome can mention it. */
@Serializable
data class OnboardingRoute(val pending: PendingLink? = null) : NavKey
